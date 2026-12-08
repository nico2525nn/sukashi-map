package jp.nico2525.sukashimap.data

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.JsonReader
import jp.nico2525.sukashimap.model.Coord
import jp.nico2525.sukashimap.model.Place
import jp.nico2525.sukashimap.model.Train
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.StringReader
import java.util.PriorityQueue
import kotlin.math.hypot
import kotlin.math.roundToLong

data class StationRecord(
    val company: String,
    val line: String,
    val name: String,
    val groupCode: String,
    val coord: Coord,
) {
    val lineKey: String get() = "$company::$line"
    val place: Place get() = Place(name, groupCode, coord)
}

data class RailLine(val company: String, val line: String)

/** Resolved rail track plus the transfer lines the user may force, and the line detected for direct trips. */
data class RailRoute(
    val track: List<List<Coord>>,
    val candidates: List<String>,
    val detected: RailLine? = null,
)

private const val STATION_COLUMNS = "company_name, line_name, station_name, group_code, latitude, longitude"
private const val TOKYO_LAT = 35.681236
private const val TOKYO_LON = 139.767125

private fun Cursor.toStation() = StationRecord(
    getString(0).orEmpty(), getString(1).orEmpty(), getString(2).orEmpty(), getString(3).orEmpty(), Coord(getDouble(5), getDouble(4)),
)

/** Squared-degree distance ordering from [ref] (Tokyo when outside Japan); binds four arguments. */
private const val DIST_ORDER = "(latitude - ?) * (latitude - ?) + (longitude - ?) * (longitude - ?)"

private fun distArgs(ref: Coord?): List<Double> {
    val lat = ref?.lat?.takeIf { it in 20.0..46.5 } ?: TOKYO_LAT
    val lon = ref?.lon?.takeIf { it in 122.0..154.0 } ?: TOKYO_LON
    return listOf(lat, lat, lon, lon)
}

class RailwayRepository(private val context: Context) {
    private val db = lazy { context.openAssetDatabase("railways.db", "sukashi_railways_v1.db", 1_000_000L) }

    /** Station group ↔ line-key adjacency for transfer search. */
    private val graph = lazy {
        val groupToLines = HashMap<String, MutableSet<String>>(4096)
        val lineToGroups = HashMap<String, MutableSet<String>>(1024)
        db.value.rows("SELECT group_code, company_name, line_name FROM stations WHERE group_code != ''", emptyList()) {
            Triple(it.getString(0), it.getString(1), it.getString(2))
        }.forEach { (group, company, line) ->
            groupToLines.getOrPut(group) { linkedSetOf() }.add("$company::$line")
            lineToGroups.getOrPut("$company::$line") { linkedSetOf() }.add(group)
        }
        groupToLines to lineToGroups
    }

    private suspend fun <T> io(block: SQLiteDatabase.() -> T): T = withContext(Dispatchers.IO) { db.value.block() }

    suspend fun searchLines(query: String, ref: Coord?, limit: Int = 30): List<RailLine> = io {
        val q = query.trim()
        val (where, rank, args) = if (q.isEmpty()) {
            Triple("", "CASE WHEN line_name LIKE '%新幹線%' THEN 0 ELSE 1 END", emptyList())
        } else {
            Triple(
                "WHERE line_name LIKE ? OR company_name LIKE ?",
                "CASE WHEN line_name = ? THEN 0 WHEN line_name LIKE ? THEN 1 ELSE 2 END",
                listOf("%$q%", "%$q%", q, "$q%"),
            )
        }
        rows(
            "SELECT company_name, line_name, MIN($DIST_ORDER) AS dist2 FROM stations $where " +
                "GROUP BY company_name, line_name ORDER BY $rank, dist2 ASC LIMIT ?",
            distArgs(ref) + args + limit,
        ) { RailLine(it.getString(0), it.getString(1)) }
    }

    /** Stations by name; with an empty query, the chosen line's (corridor's) stations nearest to [ref]. */
    suspend fun searchStations(query: String, line: String, company: String, ref: Coord?, limit: Int = 30): List<StationRecord> = io {
        val q = query.trim().removeSuffix("駅")
        val corridor = expandedCorridorLines(line)
        val where = mutableListOf<String>()
        val args = mutableListOf<Any>()
        if (q.isNotEmpty()) {
            where += "station_name LIKE ?"
            args += "%$q%"
        } else if (line.isNotBlank()) {
            where += "line_name IN (${corridor.joinToString(",") { "?" }})"
            args.addAll(corridor)
        }
        if (company.isNotBlank()) {
            where += "company_name = ?"
            args += company.trim()
        }
        val rank = if (q.isNotEmpty()) "CASE WHEN station_name = ? THEN 0 WHEN station_name LIKE ? THEN 1 ELSE 2 END, " else ""
        val rankArgs = if (q.isNotEmpty()) listOf(q, "$q%") else emptyList()
        val clause = if (where.isEmpty()) "" else "WHERE " + where.joinToString(" AND ")
        val found = rows(
            "SELECT $STATION_COLUMNS FROM stations $clause ORDER BY $rank$DIST_ORDER ASC LIMIT ?",
            args + rankArgs + distArgs(ref) + (if (q.isNotEmpty()) limit * 2 else limit),
        ) { it.toStation() }
        if (q.isEmpty() || corridor.isEmpty()) {
            found.take(limit)
        } else {
            found.sortedWith(compareBy<StationRecord> { if (it.line in corridor) 0 else 1 }.thenBy { if (it.name == q) 0 else 1 }).take(limit)
        }
    }

    /** Shortest rail track between the train's stations; direct line or Shinkansen corridor first, else transfers. */
    suspend fun route(train: Train): RailRoute = io {
        val start = train.from.coord
        val end = train.to.coord
        if (start == null || end == null) return@io RailRoute(emptyList(), emptyList())
        val depStations = stationLines(train.from, start)
        val arrStations = stationLines(train.to, end)
        val direct = directRoute(train, depStations, arrStations, start, end)
        if (direct != null && direct.track.isNotEmpty()) return@io direct

        val transfer = transferLines(
            train.from.code.ifBlank { depStations.firstOrNull()?.groupCode.orEmpty() },
            train.to.code.ifBlank { arrStations.firstOrNull()?.groupCode.orEmpty() },
        )
        val active = train.via.ifEmpty { transfer.first }.toSet()
        val forced = track(active, corridorsOf(active), start, end)
        // Through-service lines (e.g. 湘南新宿ライン) omit the trunk tracks they run on; widen to all candidates.
        val widened = if (forced.isEmpty() && train.via.isEmpty() && transfer.second.isNotEmpty()) {
            transfer.second.toSet().let { track(it, corridorsOf(it), start, end) }
        } else {
            forced
        }
        RailRoute(widened, transfer.second, direct?.detected)
    }

    /** One shared line (keyed by company::line so other operators' "本線" never merge) or one Shinkansen corridor. */
    private fun SQLiteDatabase.directRoute(train: Train, dep: List<StationRecord>, arr: List<StationRecord>, start: Coord, end: Coord): RailRoute? {
        val shared = dep.map { it.lineKey }.toSet() intersect arr.map { it.lineKey }.toSet()
        if (shared.isNotEmpty()) {
            val preferred = shared.firstOrNull { it == "${train.company}::${train.line.trim()}" }
                ?: shared.firstOrNull { it.endsWith("::${train.line.trim()}") } ?: shared.first()
            val (company, line) = preferred.split("::", limit = 2)
            return RailRoute(track(setOf(preferred), emptySet(), start, end), emptyList(), RailLine(company, line))
        }
        val corridor = SHINKANSEN_CORRIDORS.firstOrNull { c -> dep.any { it.line in c } && arr.any { it.line in c } } ?: return null
        val first = dep.first { it.line in corridor }
        return RailRoute(track(emptySet(), corridor, start, end), emptyList(), RailLine(first.company, first.line))
    }

    private fun SQLiteDatabase.stationLines(place: Place, near: Coord): List<StationRecord> {
        if (place.code.isNotBlank()) {
            rows("SELECT $STATION_COLUMNS FROM stations WHERE group_code = ?", listOf(place.code)) { it.toStation() }
                .let { if (it.isNotEmpty()) return it }
        }
        val name = place.name.trim().removeSuffix("駅").ifEmpty { return emptyList() }
        return rows(
            "SELECT $STATION_COLUMNS FROM stations WHERE station_name = ? ORDER BY $DIST_ORDER ASC LIMIT 15",
            listOf(name, near.lat, near.lat, near.lon, near.lon),
        ) { it.toStation() }
    }

    /** Line changes from [startGroup]: (shortest path's line keys, every line key within one extra transfer). */
    private fun transferLines(startGroup: String, endGroup: String): Pair<List<String>, List<String>> {
        if (startGroup.isBlank() || endGroup.isBlank() || startGroup == endGroup) return emptyList<String>() to emptyList()
        val paths = transferPaths(startGroup, endGroup)
        val shortest = paths.minByOrNull { it.size } ?: return emptyList<String>() to emptyList()
        return shortest to paths.filter { it.size <= shortest.size + 1 }.flatten().distinct().take(12)
    }

    /** BFS over (station group, lines used); keeps every path at most one transfer longer than the best. */
    private fun transferPaths(startGroup: String, endGroup: String): List<List<String>> {
        val (groupToLines, lineToGroups) = graph.value
        val queue = ArrayDeque(listOf(startGroup to emptyList<String>()))
        val bestDepth = hashMapOf(startGroup to 0)
        var minHops = Int.MAX_VALUE
        val paths = mutableListOf<List<String>>()
        while (queue.isNotEmpty()) {
            val (group, used) = queue.removeFirst()
            if (used.size > minHops || used.size >= 5) continue
            for (next in (groupToLines[group].orEmpty() - used.toSet()).map { used + it }) {
                val groups = lineToGroups[next.last()].orEmpty()
                if (endGroup in groups) {
                    minHops = minOf(minHops, next.size)
                    if (next.size <= minHops + 1) paths += next
                } else if (next.size < minOf(4, minHops)) {
                    groups.filter { (bestDepth[it] ?: Int.MAX_VALUE) >= next.size }.forEach {
                        bestDepth[it] = next.size
                        queue.add(it to next)
                    }
                }
            }
        }
        return paths
    }

    /** Dijkstra over the line geometry, split at the stations and bridged across small gaps. */
    private fun SQLiteDatabase.track(lineKeys: Set<String>, corridorLines: Set<String>, start: Coord, end: Coord): List<List<Coord>> {
        val segments = lineKeys.map { it.split("::", limit = 2) }.filter { it.size == 2 }.flatMap { (company, line) ->
            rows("SELECT geometry_json FROM railroad_sections WHERE company_name = ? AND line_name = ?", listOf(company, line)) { parseCoords(it.getString(0)) }
        } + if (corridorLines.isEmpty()) emptyList() else rows(
            "SELECT geometry_json FROM railroad_sections WHERE line_name IN (${corridorLines.joinToString(",") { "?" }})",
            corridorLines.toList(),
        ) { parseCoords(it.getString(0)) }
        val graph = TrackGraph(segments.filter { it.size >= 2 }.flatMap { splitAt(it, start, end) })
        val path = graph.shortestPath(start, end) ?: return emptyList()
        // 40 m simplification: ~95% fewer vertices with no visible change.
        return listOf(simplifyRdpMeters(path, 40.0))
    }

    companion object {
        /** Physically connected Shinkansen corridors (the detached 西九州新幹線 is excluded). */
        private val SHINKANSEN_CORRIDORS: List<Set<String>> = listOf(
            setOf("東海道新幹線", "山陽新幹線", "九州新幹線"),
            setOf("北陸新幹線", "上越新幹線", "東北新幹線"),
            setOf("東北新幹線", "北海道新幹線", "山形新幹線", "秋田新幹線", "上越新幹線"),
        )

        private fun corridorsOf(lineKeys: Set<String>): Set<String> =
            lineKeys.flatMap { key -> SHINKANSEN_CORRIDORS.filter { key.substringAfter("::") in it }.flatten() }.toSet()

        fun expandedCorridorLines(lineName: String): Set<String> {
            val clean = lineName.substringAfter("::").trim()
            if (clean.isEmpty()) return emptySet()
            return SHINKANSEN_CORRIDORS.filter { clean in it }.flatten().toSet().ifEmpty { setOf(clean) }
        }

        fun formatViaChipLabel(lineKey: String): String =
            lineKey.split("::", limit = 2).let { if (it.size == 2) "${it[1]} (${it[0]})" else lineKey }
    }
}

private fun parseCoords(json: String): List<Coord> = JsonReader(StringReader(json)).use { reader ->
    buildList {
        reader.beginArray()
        while (reader.hasNext()) {
            reader.beginArray()
            val lon = reader.nextDouble()
            add(Coord(lon, reader.nextDouble()))
            while (reader.hasNext()) reader.skipValue()
            reader.endArray()
        }
        reader.endArray()
    }
}

/**
 * Splits [seg] where [start] and [end] project onto it (within ~1.5 km), in parameter order, so
 * reverse-ordered stations on the same 500-vertex section still cut correctly.
 */
private fun splitAt(seg: List<Coord>, start: Coord, end: Coord): List<List<Coord>> {
    data class Cut(val edge: Int, val t: Double, val at: Coord)
    val cuts = listOf(start, end).mapNotNull { target ->
        (0 until seg.lastIndex).map { i ->
            val (a, b) = seg[i] to seg[i + 1]
            val (dx, dy) = (b.lon - a.lon) to (b.lat - a.lat)
            val len2 = dx * dx + dy * dy
            val t = if (len2 < 1e-12) 0.0 else (((target.lon - a.lon) * dx + (target.lat - a.lat) * dy) / len2).coerceIn(0.0, 1.0)
            val p = Coord(a.lon + t * dx, a.lat + t * dy)
            Cut(i, t, p) to hypot(target.lon - p.lon, target.lat - p.lat)
        }.minByOrNull { it.second }?.takeIf { it.second < 0.015 }?.first
            ?.takeUnless { (it.edge == 0 && it.t < 0.02) || (it.edge == seg.lastIndex - 1 && it.t > 0.98) }
    }.sortedWith(compareBy<Cut> { it.edge }.thenBy { it.t })
    if (cuts.isEmpty()) return listOf(seg)
    val pieces = mutableListOf<List<Coord>>()
    var piece = mutableListOf<Coord>()
    for (i in 0 until seg.lastIndex) {
        piece.add(seg[i])
        for (cut in cuts.filter { it.edge == i }) {
            if (hypot(piece.last().lon - cut.at.lon, piece.last().lat - cut.at.lat) > 1e-6) piece.add(cut.at)
            if (piece.size >= 2) pieces.add(piece)
            piece = mutableListOf(cut.at)
        }
    }
    piece.add(seg.last())
    if (piece.size >= 2) pieces.add(piece)
    return pieces
}

/** Undirected graph whose nodes are segment endpoints snapped to a 1/400° grid. */
private class TrackGraph(segments: List<List<Coord>>) {
    private class Edge(val to: Long, val weight: Double, val coords: List<Coord>)

    private val nodes = HashMap<Long, Coord>()
    private val adj = HashMap<Long, MutableList<Edge>>()

    private fun key(qx: Long, qy: Long) = (qx shl 32) xor (qy and 0xFFFFFFFFL)
    private fun key(c: Coord) = key((c.lon * 400.0).roundToLong(), (c.lat * 400.0).roundToLong())

    private fun link(u: Long, v: Long, weight: Double, coords: List<Coord>) {
        adj.getOrPut(u) { mutableListOf() }.add(Edge(v, weight, coords))
        adj.getOrPut(v) { mutableListOf() }.add(Edge(u, weight, coords.asReversed()))
    }

    init {
        for (seg in segments) {
            val (u, v) = key(seg.first()) to key(seg.last())
            nodes.putIfAbsent(u, seg.first())
            nodes.putIfAbsent(v, seg.last())
            link(u, v, seg.zipWithNext { a, b -> hypot(b.lon - a.lon, b.lat - a.lat) }.sum(), seg)
        }
        // Bridge endpoints that nearly touch (≤ 0.008°) so separately digitised sections connect.
        for ((id, a) in nodes.entries.toList()) {
            val (qx, qy) = (a.lon * 400.0).roundToLong() to (a.lat * 400.0).roundToLong()
            for (dx in -2L..2L) for (dy in -2L..2L) {
                val other = key(qx + dx, qy + dy)
                val b = nodes[other] ?: continue
                val gap = hypot(a.lon - b.lon, a.lat - b.lat)
                if (id < other && gap <= 0.008) link(id, other, gap * 3.0, listOf(a, b))
            }
        }
    }

    private fun nearest(c: Coord): Long? = nodes.minByOrNull { (_, n) -> hypot(n.lon - c.lon, n.lat - c.lat) }?.key

    fun shortestPath(start: Coord, end: Coord): List<Coord>? {
        val from = nearest(start) ?: return null
        val to = nearest(end) ?: return null
        if (from == to) return listOf(start, end)
        val prev = dijkstra(from, to)
        val chain = generateSequence(prev[to]) { prev[it.first] }.toList()
        val stitched = ArrayList<Coord>(256)
        for (pt in chain.asReversed().flatMap { it.second }) {
            val last = stitched.lastOrNull()
            if (last == null || hypot(last.lon - pt.lon, last.lat - pt.lat) > 1e-5) stitched.add(pt)
        }
        return stitched.takeIf { it.size >= 2 }
    }

    /** Predecessor (node, edge geometry) of every node settled before [to]. */
    private fun dijkstra(from: Long, to: Long): Map<Long, Pair<Long, List<Coord>>> {
        val dist = hashMapOf(from to 0.0)
        val prev = HashMap<Long, Pair<Long, List<Coord>>>()
        val queue = PriorityQueue<Pair<Long, Double>>(compareBy { it.second }).apply { add(from to 0.0) }
        while (queue.isNotEmpty() && queue.peek()?.first != to) {
            val (u, d) = queue.remove()
            if (d > (dist[u] ?: Double.MAX_VALUE)) continue
            for (edge in adj[u].orEmpty()) {
                val nd = d + edge.weight
                if (nd >= (dist[edge.to] ?: Double.MAX_VALUE)) continue
                dist[edge.to] = nd
                prev[edge.to] = u to edge.coords
                queue.add(edge.to to nd)
            }
        }
        return prev
    }
}
