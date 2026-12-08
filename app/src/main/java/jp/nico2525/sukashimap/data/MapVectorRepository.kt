package jp.nico2525.sukashimap.data

import android.content.Context
import jp.nico2525.sukashimap.model.Coord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.abs

data class GeoBounds(val minLon: Double, val maxLon: Double, val minLat: Double, val maxLat: Double) {
    companion object {
        fun around(p: Coord, halfLon: Double, halfLat: Double) =
            GeoBounds(p.lon - halfLon, p.lon + halfLon, p.lat - halfLat, p.lat + halfLat)
    }
}

/** Packed `[lon0, lat0, lon1, lat1, ...]` ring with a precomputed bounding box for O(1) culling. */
class PackedRing(
    val lonLatPairs: FloatArray,
    val minLon: Float,
    val maxLon: Float,
    val minLat: Float,
    val maxLat: Float,
    val isClosedPolygon: Boolean,
) {
    val pointCount: Int get() = lonLatPairs.size ushr 1
    val bounds: GeoBounds get() = GeoBounds(minLon.toDouble(), maxLon.toDouble(), minLat.toDouble(), maxLat.toDouble())
    val area: Float get() = (maxLon - minLon) * (maxLat - minLat)

    private fun inBox(x: Float, y: Float, pad: Float) = x in (minLon - pad)..(maxLon + pad) && y in (minLat - pad)..(maxLat + pad)

    fun containsPoint(p: Coord): Boolean {
        val x = p.lon.toFloat()
        val y = p.lat.toFloat()
        if (!isClosedPolygon || pointCount < 3 || !inBox(x, y, 0f)) return false
        var inside = false
        var j = pointCount - 1
        for (i in 0 until pointCount) {
            val (xi, yi) = lonLatPairs[i * 2] to lonLatPairs[i * 2 + 1]
            val (xj, yj) = lonLatPairs[j * 2] to lonLatPairs[j * 2 + 1]
            val dy = (yj - yi).let { if (abs(it) < 1e-7f) 1e-7f else it }
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / dy + xi) inside = !inside
            j = i
        }
        return inside
    }

    fun isNearVertex(p: Coord, tolDeg: Float): Boolean {
        val x = p.lon.toFloat()
        val y = p.lat.toFloat()
        if (!inBox(x, y, tolDeg)) return false
        return (0 until pointCount).any { i ->
            val dx = lonLatPairs[i * 2] - x
            val dy = lonLatPairs[i * 2 + 1] - y
            dx * dx + dy * dy <= tolDeg * tolDeg
        }
    }

    fun covers(p: Coord, tolDeg: Float) = containsPoint(p) || isNearVertex(p, tolDeg)
}

@Serializable
data class CountryBound(
    val id: String,
    val name: String,
    val minLat: Double,
    val maxLat: Double,
    val minLon: Double,
    val maxLon: Double,
    val area: Double,
) {
    val bounds: GeoBounds get() = GeoBounds(minLon, maxLon, minLat, maxLat)
}

enum class MapAsset(val file: String) {
    JAPAN_COAST("japan_coastline_highres.bin"),
    JAPAN_PREFECTURES("japan_prefectures.bin"),
    JAPAN_WATER("japan_waterbodies.bin"),
    US_STATES("us_states.bin"),
    WORLD_FINE("world_map_fine.bin"),
    WORLD_COARSE("world_map_coarse.bin"),
}

/** Cached lookups stay on the caller's thread; only the first load hops to IO. */
private suspend fun <T> Lazy<T>.load(): T = if (isInitialized()) value else withContext(Dispatchers.IO) { value }

class MapVectorRepository(private val context: Context) {
    private fun bytes(name: String) = context.assets.open(name).use { it.readBytes() }

    private val rings = MapAsset.entries.associateWith { asset ->
        lazy { decodeMapAsset(bytes(asset.file)).mapNotNull { it.second } }
    }
    private val countryBounds = lazy {
        Json { ignoreUnknownKeys = true }.decodeFromString<List<CountryBound>>(bytes("country_bounds.json").decodeToString())
    }
    private val countryPolygons = lazy {
        decodeMapAsset(bytes("country_polygons.bin")).mapNotNull { (id, ring) ->
            if (id.isNullOrEmpty() || ring == null) null else id to ring
        }
    }

    /** Non-Japan coastlines near Japan (Korea, Jeju, Taiwan, Sakhalin) so wide Japan maps show neighbours. */
    private val japanNeighbours = lazy {
        val coast = rings.getValue(MapAsset.JAPAN_COAST).value
        rings.getValue(MapAsset.WORLD_FINE).value.filter { ring ->
            val inBox = ring.maxLon >= 115f && ring.minLon <= 158f && ring.maxLat >= 18f && ring.minLat <= 52f
            val mid = (ring.pointCount / 2) * 2
            val samples = listOf(0, mid).map { Coord(ring.lonLatPairs[it].toDouble(), ring.lonLatPairs[it + 1].toDouble()) }
            inBox && coast.none { jp -> samples.any { jp.covers(it, 0.08f) } }
        }
    }

    suspend fun rings(asset: MapAsset): List<PackedRing> = rings.getValue(asset).load()

    suspend fun japanNeighbours(): List<PackedRing> {
        rings(MapAsset.JAPAN_COAST)
        rings(MapAsset.WORLD_FINE)
        return withContext(Dispatchers.Default) { japanNeighbours.value }
    }

    suspend fun preload() {
        MapAsset.entries.forEach { rings(it) }
        countryBounds.load()
    }

    /** Polygon interior or a ~4 km coastal buffer, so reclaimed runways (OKA, KIX) count as Japan. */
    suspend fun isInJapan(p: Coord): Boolean =
        p.lon in 122.5..154.0 && p.lat in 20.0..45.8 && rings(MapAsset.JAPAN_COAST).any { it.covers(p, 0.045f) }

    suspend fun isInUs(p: Coord): Boolean =
        p.lon in -126.0..-66.5 && p.lat in 24.0..49.8 && rings(MapAsset.US_STATES).any { it.covers(p, 0.045f) }

    suspend fun prefectureAt(p: Coord): PackedRing? {
        val prefectures = rings(MapAsset.JAPAN_PREFECTURES)
        return prefectures.filter { it.containsPoint(p) }.maxByOrNull { it.area }
            ?: prefectures.filter { it.isNearVertex(p, 0.05f) }.maxByOrNull { it.area }
    }

    suspend fun countryAt(p: Coord, isoHint: String = ""): CountryBound? {
        val bounds = countryBounds.load()
        if (isoHint.length == 2) bounds.firstOrNull { it.id.equals(isoHint, ignoreCase = true) }?.let { return it }
        val ids = countryPolygons.load().filter { it.second.containsPoint(p) }.map { it.first }.toSet()
        val candidates = if (ids.isNotEmpty()) {
            bounds.filter { it.id in ids }
        } else {
            bounds.filter { p.lat in it.minLat..it.maxLat && p.lon in it.minLon..it.maxLon }
        }
        return candidates.minByOrNull { it.area }
    }

    companion object {
        /** Decodes the SKMP binary written by scripts/build-android-map-bin.py; rings under two points become null. */
        internal fun decodeMapAsset(bytes: ByteArray): List<Pair<String?, PackedRing?>> {
            require(bytes.size >= 6 && bytes.decodeToString(0, 4) == "SKMP") { "not an SKMP map asset" }
            require(bytes[4].toInt() == 1) { "unsupported SKMP version ${bytes[4]}" }
            val reader = VarintReader(bytes, 6)
            val withIds = (bytes[5].toInt() and 1) != 0
            val scale = reader.varint().toDouble()
            return List(reader.varint().toInt()) {
                val id = if (withIds) reader.string() else null
                id to readRing(reader, scale)
            }
        }

        private fun readRing(reader: VarintReader, scale: Double): PackedRing? {
            val count = reader.varint().toInt()
            val pairs = FloatArray(count * 2)
            val box = floatArrayOf(Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE)
            var x = 0L
            var y = 0L
            for (i in 0 until count) {
                x += reader.zigzag()
                y += reader.zigzag()
                // Same double -> float rounding as the former JSON reader.
                val lon = (x / scale).toFloat()
                val lat = (y / scale).toFloat()
                pairs[i * 2] = lon
                pairs[i * 2 + 1] = lat
                box[0] = minOf(box[0], lon)
                box[1] = maxOf(box[1], lon)
                box[2] = minOf(box[2], lat)
                box[3] = maxOf(box[3], lat)
            }
            if (count < 2) return null
            val closed = count >= 4 && abs(pairs[0] - pairs[pairs.size - 2]) < 0.05f &&
                abs(pairs[1] - pairs[pairs.size - 1]) < 0.05f
            return PackedRing(pairs, box[0], box[1], box[2], box[3], closed)
        }
    }
}

private class VarintReader(private val bytes: ByteArray, private var pos: Int) {
    fun varint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            val b = bytes[pos++].toInt()
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
        }
    }

    fun zigzag(): Long = varint().let { (it ushr 1) xor -(it and 1) }

    fun string(): String {
        val length = varint().toInt()
        return bytes.decodeToString(pos, pos + length).also { pos += length }
    }
}
