package jp.nico2525.sukashimap.data

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import jp.nico2525.sukashimap.model.Coord
import jp.nico2525.sukashimap.model.GeoCoordinate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.cos
import kotlin.math.hypot

data class PlaceCandidate(val name: String, val subtitle: String, val coord: Coord, val countryCode: String)

data class GeoLabel(val label: String, val countryCode: String)

private data class Prefecture(val nameEn: String, val nameJa: String, val coord: Coord)

/** Place search (curated + Photon), OSRM driving routes and reverse geocoding with offline fallbacks. */
class PlaceService(private val context: Context, private val maps: MapVectorRepository) {
    private val curated by lazy {
        context.tsv("places.tsv").map { PlaceCandidate(it[0], it[1], Coord(it[3].toDouble(), it[2].toDouble()), it[4]) }
    }
    private val prefectures by lazy {
        context.tsv("prefectures.tsv").map { Prefecture(it[0], it[1], Coord(it[3].toDouble(), it[2].toDouble())) }
    }

    suspend fun search(query: String, bias: Coord?): List<PlaceCandidate> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext curated.take(15)
        val local = curated.filter { it.name.contains(q, ignoreCase = true) || it.subtitle.contains(q, ignoreCase = true) }
        val biasParams = bias?.let { "&lat=${it.lat}&lon=${it.lon}" }.orEmpty()
        val features = httpJson("https://photon.komoot.io/api/?q=${URLEncoder.encode(q, "UTF-8")}&limit=12$biasParams", 4000)
            ?.optJSONArray("features") ?: JSONArray()
        val remote = (0 until features.length()).mapNotNull { photonCandidate(features.optJSONObject(it)) }
        (local + remote).distinctBy { "${it.name}:${(it.coord.lat * 100).toInt()}:${(it.coord.lon * 100).toInt()}" }.take(18)
    }

    private fun photonCandidate(feature: JSONObject?): PlaceCandidate? {
        val coords = feature?.optJSONObject("geometry")?.optJSONArray("coordinates") ?: return null
        val props = feature.optJSONObject("properties") ?: JSONObject()
        val name = props.optString("name").ifBlank { props.optString("city") }.ifBlank { return null }
        val subtitle = listOf("city", "state", "country").map { props.optString(it) }
            .filter { it.isNotBlank() && !it.equals(name, ignoreCase = true) }.distinct().joinToString(", ")
        return PlaceCandidate(name, subtitle, Coord(coords.optDouble(0), coords.optDouble(1)), props.optString("countrycode").uppercase())
    }

    /** OSRM driving route through the photo location when it is on the way; empty on failure. */
    suspend fun drivingRoute(from: Coord, to: Coord, photo: Coord?): List<List<Coord>> = withContext(Dispatchers.IO) {
        val stops = listOfNotNull(from, photo?.takeIf { shouldUsePhotoAsVia(from, to, it) }, to)
        val url = "https://router.project-osrm.org/route/v1/driving/${stops.joinToString(";") { "${it.lon},${it.lat}" }}" +
            "?overview=full&geometries=geojson"
        val coords = httpJson(url, 6000)?.optJSONArray("routes")?.optJSONObject(0)
            ?.optJSONObject("geometry")?.optJSONArray("coordinates") ?: return@withContext emptyList()
        val raw = (0 until coords.length()).map { coords.getJSONArray(it).let { c -> Coord(c.getDouble(0), c.getDouble(1)) } }
        listOfNotNull(simplifyRdpMeters(raw, 150.0).takeIf { it.size >= 2 })
    }

    suspend fun reverseGeocode(c: Coord): GeoLabel = withContext(Dispatchers.IO) {
        systemGeocode(c)?.let { return@withContext it }
        if (maps.isInJapan(c)) {
            // Offline: the prefecture whose polygon encloses the point, else the nearest prefectural capital.
            val ring = maps.prefectureAt(c)
            val pref = prefectures.filter { ring?.containsPoint(it.coord) == true }.minByOrNull { hypot(it.coord.lat - c.lat, it.coord.lon - c.lon) }
                ?: prefectures.minBy { hypot(it.coord.lat - c.lat, (it.coord.lon - c.lon) * cos(Math.toRadians(c.lat))) }
            val ja = Locale.getDefault().language == "ja"
            return@withContext GeoLabel(if (ja) "${pref.nameJa}, 日本" else "${pref.nameEn}, Japan", "JP")
        }
        maps.countryAt(c)?.let { GeoLabel(it.name, it.id) } ?: GeoLabel(GeoCoordinate.format(c.lat, c.lon), "")
    }

    private suspend fun systemGeocode(c: Coord): GeoLabel? = runCatching {
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(context, Locale.getDefault())
        val address: Address? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            withTimeoutOrNull(4_000) {
                suspendCancellableCoroutine { cont -> geocoder.getFromLocation(c.lat, c.lon, 1) { cont.resume(it.firstOrNull()) } }
            }
        } else {
            @Suppress("DEPRECATION")
            geocoder.getFromLocation(c.lat, c.lon, 1)?.firstOrNull()
        }
        val region = address?.adminArea ?: address?.locality ?: address?.subAdminArea
        val label = listOfNotNull(region, address?.countryName).filter { it.isNotBlank() }.joinToString(", ")
        label.takeIf { it.isNotBlank() }?.let { GeoLabel(it, address?.countryCode.orEmpty()) }
    }.getOrNull()

    private fun httpJson(url: String, timeoutMs: Int): JSONObject? = runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("User-Agent", "SukashiMapAndroid/1.0")
            JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        } finally {
            conn.disconnect()
        }
    }.getOrNull()
}

/** Keep in sync with Web fetchDrivingRoute in web/src/lib/data.ts. */
fun shouldUsePhotoAsVia(from: Coord, to: Coord, via: Coord): Boolean {
    val toDep = hypot(via.lat - from.lat, via.lon - from.lon)
    val toDest = hypot(via.lat - to.lat, via.lon - to.lon)
    val chord = hypot(to.lat - from.lat, to.lon - from.lon)
    return toDep > 0.01 && toDest > 0.01 && toDep + toDest <= chord * 1.45
}

/** Iterative Ramer-Douglas-Peucker in metres (no recursion, so 200k+ points cannot overflow the stack). */
fun simplifyRdpMeters(points: List<Coord>, epsilonMeters: Double): List<Coord> {
    if (points.size <= 3) return points
    val mPerLat = 111_132.0
    val mPerLon = 111_320.0 * cos(Math.toRadians(points[points.size / 2].lat)).coerceAtLeast(0.1)
    fun distance(p: Coord, a: Coord, b: Coord): Double {
        val (px, py) = (p.lon - a.lon) * mPerLon to (p.lat - a.lat) * mPerLat
        val (bx, by) = (b.lon - a.lon) * mPerLon to (b.lat - a.lat) * mPerLat
        val len2 = bx * bx + by * by
        if (len2 < 1e-6) return hypot(px, py)
        val t = ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
        return hypot(px - t * bx, py - t * by)
    }
    val keep = BooleanArray(points.size).apply { this[0] = true; this[lastIndex] = true }
    val stack = ArrayDeque(listOf(0 to points.lastIndex))
    while (stack.isNotEmpty()) {
        val (from, to) = stack.removeLast()
        if (to <= from + 1) continue
        val (index, maxD) = (from + 1 until to).map { it to distance(points[it], points[from], points[to]) }.maxBy { it.second }
        if (maxD > epsilonMeters) {
            keep[index] = true
            stack.addLast(from to index)
            stack.addLast(index to to)
        }
    }
    return points.filterIndexed { i, _ -> keep[i] }
}
