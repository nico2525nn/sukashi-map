package jp.nico2525.sukashimap.render

import jp.nico2525.sukashimap.model.Coord
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sign
import kotlin.math.tan

enum class ProjectionKind { SCALED_MERCATOR, ROBINSON }

/** Map projection into an abstract unit plane; Pacific-spanning views wrap longitudes into 0..360. */
class MapProjection(val kind: ProjectionKind, val wrapAntimeridian: Boolean) {
    fun normalizeLon(lon: Double): Double = if (wrapAntimeridian && lon < 0.0) lon + 360.0 else lon

    fun projectX(lon: Double, lat: Double): Float = when (kind) {
        ProjectionKind.SCALED_MERCATOR -> (0.015 * normalizeLon(lon)).toFloat()
        ProjectionKind.ROBINSON -> (0.014812 * normalizeLon(lon) * robinson(PLEN, lat)).toFloat()
    }

    fun projectY(lat: Double): Float = when (kind) {
        ProjectionKind.SCALED_MERCATOR ->
            (-ln(tan(Math.toRadians(lat.coerceIn(-85.0, 85.0)) / 2.0 + Math.PI / 4.0)) * 0.85).toFloat()
        ProjectionKind.ROBINSON -> (-sign(lat) * robinson(PDFE, lat) * 1.3523).toFloat()
    }

    companion object {
        // Robinson lookup tables at 5° intervals (0..90).
        private val PLEN = doubleArrayOf(
            1.0000, 0.9986, 0.9954, 0.9900, 0.9822, 0.9730, 0.9600, 0.9427, 0.9216, 0.8962,
            0.8679, 0.8350, 0.7986, 0.7597, 0.7186, 0.6732, 0.6213, 0.5722, 0.5322,
        )
        private val PDFE = doubleArrayOf(
            0.0000, 0.0620, 0.1240, 0.1860, 0.2480, 0.3100, 0.3720, 0.4340, 0.4958, 0.5571,
            0.6176, 0.6769, 0.7346, 0.7903, 0.8435, 0.8936, 0.9394, 0.9761, 1.0000,
        )

        private fun robinson(table: DoubleArray, lat: Double): Double {
            val pos = abs(lat).coerceIn(0.0, 90.0) / 5.0
            val idx = floor(pos).toInt().coerceIn(0, table.size - 2)
            return table[idx] + (table[idx + 1] - table[idx]) * (pos - idx)
        }

        /** Mercator for regional views, Robinson once either span reaches 40°. */
        fun select(points: List<Coord>): MapProjection {
            if (points.size < 2) return MapProjection(ProjectionKind.SCALED_MERCATOR, wrapAntimeridian = false)
            val direct = points.maxOf { it.lon } - points.minOf { it.lon }
            val wrapped = points.map { if (it.lon < 0.0) it.lon + 360.0 else it.lon }.let { it.max() - it.min() }
            val wrap = direct > 180.0 && wrapped < direct
            val latSpan = points.maxOf { it.lat } - points.minOf { it.lat }
            val wide = (if (wrap) wrapped else direct) >= 40.0 || latSpan >= 40.0
            return MapProjection(if (wide) ProjectionKind.ROBINSON else ProjectionKind.SCALED_MERCATOR, wrap)
        }
    }
}
