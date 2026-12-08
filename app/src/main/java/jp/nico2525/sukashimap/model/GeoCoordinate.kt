package jp.nico2525.sukashimap.model

import java.util.Locale
import kotlin.math.abs

/** Pure JVM helpers for formatting and entering latitude/longitude. */
object GeoCoordinate {
    private val SEXAGESIMAL_MARKS = Regex("[°dD′'’″\"”:]")

    /** WGS84 decimal degrees, e.g. `35.65850°N, 139.70220°E`. */
    fun format(lat: Double, lon: Double): String = String.format(
        Locale.US, "%.5f°%s, %.5f°%s", abs(lat), if (lat >= 0) "N" else "S", abs(lon), if (lon >= 0) "E" else "W",
    )

    fun parseLatitude(text: String): Double? = parse(text, isLatitude = true)

    fun parseLongitude(text: String): Double? = parse(text, isLatitude = false)

    /**
     * Accepts decimal degrees (`35.6585`, `-123.15`), hemisphere letters (`35.6585N`, `N35.6585`, `123.15W`)
     * and DMS (`35°39'30.6"N`). A hemisphere letter of the other axis is rejected, so `35.6W` is not a latitude.
     */
    fun parse(text: String, isLatitude: Boolean): Double? {
        var normalized = text.trim().uppercase(Locale.US)
            .replace('，', ',').replace('　', ' ').replace('−', '-').replace('–', '-')
        if (normalized.isEmpty()) return null
        // A lone comma is a decimal separator unless the input is sexagesimal (`48,8587 N`).
        if (normalized.none { it in "'\"′″:" } && normalized.count { it == ',' } == 1) {
            normalized = normalized.replace(',', '.')
        }
        val (positive, negative) = if (isLatitude) 'N' to 'S' else 'E' to 'W'
        if (normalized.any { it in "NSEW" && it != positive && it != negative }) return null
        val direction = listOf(positive, negative).firstOrNull { it in normalized }
        val body = normalized.replace(Regex("[NSEW]"), " ").replace(',', ' ').trim()
        val value = body.toDoubleOrNull()?.let { if (direction != null) abs(it) else it } ?: parseDms(body) ?: return null
        val signed = when (direction) {
            negative -> -abs(value)
            positive -> abs(value)
            else -> value
        }
        val limit = if (isLatitude) 90.0 else 180.0
        return signed.takeIf { it.isFinite() && it in -limit..limit }
    }

    private fun parseDms(text: String): Double? {
        val parts = text.replace(SEXAGESIMAL_MARKS, " ").trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (parts.size !in 1..3) return null
        val degrees = parts[0].toDoubleOrNull() ?: return null
        val minutes = parts.getOrNull(1)?.toDoubleOrNull() ?: 0.0
        val seconds = parts.getOrNull(2)?.toDoubleOrNull() ?: 0.0
        if (minutes !in 0.0..<60.0 || seconds !in 0.0..<60.0) return null
        val magnitude = abs(degrees) + minutes / 60.0 + seconds / 3600.0
        // Use the token, not `degrees < 0`: -0.0 equals 0.0 but still means south/west.
        return if (parts[0].startsWith("-")) -magnitude else magnitude
    }
}
