package jp.nico2525.sukashimap.render

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import androidx.core.graphics.ColorUtils
import jp.nico2525.sukashimap.data.PackedRing
import jp.nico2525.sukashimap.model.Coord
import jp.nico2525.sukashimap.model.Flight
import jp.nico2525.sukashimap.model.MAX_SCALE
import jp.nico2525.sukashimap.model.MAX_ZOOM
import jp.nico2525.sukashimap.model.MIN_SCALE
import jp.nico2525.sukashimap.model.MIN_ZOOM
import jp.nico2525.sukashimap.model.OverlayStyle
import jp.nico2525.sukashimap.model.Road
import jp.nico2525.sukashimap.model.Spot
import jp.nico2525.sukashimap.model.Train
import jp.nico2525.sukashimap.model.TransportInfo
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

private const val SKY = 0xFF4FC3F7.toInt()
private const val CORAL = 0xFFFF7043.toInt()
private const val RED = 0xFFE53935.toInt()
private const val INK = 0xFF263238.toInt()

/** Airliner silhouette in a 20×20 box centred on the origin, nose up. */
internal val JET_PATH = Path().apply {
    moveTo(9f, 4f); lineTo(9f, 2f); lineTo(1f, -3f); lineTo(1f, -8.5f)
    cubicTo(1f, -9.33f, 0.33f, -10f, -0.5f, -10f); cubicTo(-1.33f, -10f, -2f, -9.33f, -2f, -8.5f)
    lineTo(-2f, -3f); lineTo(-10f, 2f); lineTo(-10f, 4f); lineTo(-2f, 1.5f); lineTo(-2f, 7f); lineTo(-4f, 8.5f)
    lineTo(-4f, 10f); lineTo(-0.5f, 9f); lineTo(3f, 10f); lineTo(3f, 8.5f); lineTo(1f, 7f); lineTo(1f, 1.5f)
    close()
}

internal fun jet(cx: Float, cy: Float, scale: Float, degrees: Float): Path =
    Path(JET_PATH).apply { transform(Matrix().apply { postScale(scale, scale); postRotate(degrees); postTranslate(cx, cy) }) }

internal fun strokePaint(width: Float, color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
    strokeWidth = width
    this.color = color
}

internal fun fillPaint(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }

/** Projection of geo coordinates into one map box on the canvas. */
internal class MapView(
    val rect: RectF,
    val proj: MapProjection,
    val scale: Float,
    val center: Pair<Float, Float>,
    val visibleLon: ClosedFloatingPointRange<Float>,
    val zoom: Float,
    /** Longitude span actually visible after zoom; small spans draw prefectures as primary outlines. */
    val lonSpan: Double,
) {
    fun x(lon: Double, lat: Double) = rect.centerX() + (proj.projectX(lon, lat) - center.first) * scale
    fun y(lat: Double) = rect.centerY() + (proj.projectY(lat) - center.second) * scale
    fun x(c: Coord) = x(c.lon, c.lat)
    fun screenSize(ring: PackedRing) = max(
        abs(x(ring.maxLon.toDouble(), ring.maxLat.toDouble()) - x(ring.minLon.toDouble(), ring.minLat.toDouble())),
        abs(y(ring.maxLat.toDouble()) - y(ring.minLat.toDouble())),
    )
    fun y(c: Coord) = y(c.lat)

    /** Antimeridian-aware frustum test; rings straddling 0° in wrapped space are split later instead. */
    fun isVisible(ring: PackedRing): Boolean {
        val shift = when {
            !proj.wrapAntimeridian || ring.minLon >= 0f -> 0f
            ring.maxLon < 0f -> 360f
            else -> return true
        }
        return ring.maxLon + shift >= visibleLon.start && ring.minLon + shift <= visibleLon.endInclusive
    }
}

/** GPS counts as "mid-route" only when it lies inside the start..end corridor, so stale GPS never warps a flight. */
private fun midRoute(input: MapInputs, proj: MapProjection): Coord? {
    val start = input.from ?: return null
    val end = input.to ?: return null
    val cur = input.photo ?: return null
    val (sx, ex, cx) = Triple(proj.normalizeLon(start.lon), proj.normalizeLon(end.lon), proj.normalizeLon(cur.lon))
    val dStart = hypot(cx - sx, cur.lat - start.lat)
    val dEnd = hypot(cx - ex, cur.lat - end.lat)
    val chord = hypot(ex - sx, end.lat - start.lat)
    return cur.takeIf { dStart > 0.12 && dEnd > 0.12 && dStart + dEnd <= max(chord * 1.45, 0.5) }
}

internal enum class RouteKind { FLIGHT, GROUND, SPOT }

/** Everything the map raster depends on from the info, so editing names or dates never re-rasterizes it. */
internal data class MapInputs(val kind: RouteKind, val from: Coord?, val to: Coord?, val track: List<List<Coord>>, val photo: Coord?)

internal val TransportInfo.mapInputs: MapInputs
    get() {
        val kind = when (leg) {
            is Flight -> RouteKind.FLIGHT
            is Train, is Road -> RouteKind.GROUND
            is Spot -> RouteKind.SPOT
        }
        val ground = if (kind == RouteKind.GROUND) track.filter { it.size >= 2 } else emptyList()
        return MapInputs(kind, journey?.from?.coord, journey?.to?.coord, ground, photo.coord)
    }

private fun focusPoints(input: MapInputs): List<Coord> {
    val ends = listOfNotNull(input.from, input.to)
    val baseProj = MapProjection.select(ends.ifEmpty { listOfNotNull(input.photo) })
    return buildList {
        input.track.forEach { addAll(it) }
        addAll(ends)
        if (input.kind == RouteKind.FLIGHT) midRoute(input, baseProj)?.let(::add)
        if (isEmpty()) input.photo?.let(::add)
    }
}

/** A map box laid out in its own coordinates (origin at its top-left); placement happens when drawing. */
internal class MapBox(private val view: MapView, private val input: MapInputs, private val focus: List<Coord>, private val unit: Float) {
    val width get() = view.rect.width()
    val height get() = view.rect.height()

    fun draw(canvas: Canvas, style: OverlayStyle, slice: MapSlice) {
        drawOutlines(canvas, view, slice, style)
        canvas.save()
        canvas.clipRect(view.rect)
        val mid = midRoute(input, view.proj)
        drawRoute(canvas, view, input, style, mid, unit)
        drawMarkers(canvas, view, input, mid, focus.first())
        canvas.restore()
    }
}

internal fun mapBox(frame: Frame, input: MapInputs, style: OverlayStyle, slice: MapSlice): MapBox? {
    val focus = focusPoints(input)
    if (focus.isEmpty()) return null
    return MapBox(mapView(frame, focus, MapProjection.select(focus), input, style, slice), input, focus, frame.unit)
}

/** Draws the map box directly (export, camera); returns its bounds, or null when there is nothing to frame. */
internal fun drawMap(canvas: Canvas, frame: Frame, info: TransportInfo, style: OverlayStyle, slice: MapSlice): RectF? {
    val box = mapBox(frame, info.mapInputs, style, slice) ?: return null
    val rect = frame.placeMap(style.map, box.width, box.height)
    canvas.save()
    canvas.translate(rect.left, rect.top)
    box.draw(canvas, style, slice)
    canvas.restore()
    return rect
}

private fun mapView(frame: Frame, focus: List<Coord>, proj: MapProjection, input: MapInputs, style: OverlayStyle, slice: MapSlice): MapView {
    val single = focus.size == 1
    val bounds = slice.singlePointBounds
    val framing = when {
        single && bounds != null -> listOf(
            Coord(bounds.minLon, bounds.minLat), Coord(bounds.maxLon, bounds.minLat),
            Coord(bounds.minLon, bounds.maxLat), Coord(bounds.maxLon, bounds.maxLat), focus.first(),
        )
        single -> focus.first().let { listOf(Coord(it.lon - 2.0, it.lat - 1.6), Coord(it.lon + 2.0, it.lat + 1.6)) }
        else -> focus
    }
    val lons = framing.map { proj.normalizeLon(it.lon) }
    val xs = span(framing.map { proj.projectX(it.lon, it.lat) })
    val ys = span(framing.map { proj.projectY(it.lat) })
    val padX = (xs.endInclusive - xs.start) * 0.24f
    val spanY = ys.endInclusive - ys.start
    val minX = xs.start - padX
    val maxX = xs.endInclusive + padX
    val minY = ys.start - spanY * (if (input.kind == RouteKind.FLIGHT) 0.30f else 0.24f)
    val maxY = ys.endInclusive + spanY * 0.24f
    val projW = maxX - minX
    val projH = maxY - minY

    val minBound = frame.mapMargin * 0.4f
    val userScale = style.map.scale.coerceIn(MIN_SCALE, MAX_SCALE)
    val maxW = ((if (frame.landscape) 0.33f else 0.45f) * frame.width * frame.shrink * userScale)
        .coerceAtMost((frame.width - minBound * 2f).coerceAtLeast(48f))
    val maxH = ((if (frame.landscape) 0.45f else 0.33f) * frame.height * frame.shrink * userScale)
        .coerceAtMost((frame.height - minBound * 2f).coerceAtLeast(48f))
    val aspect = max(projW / projH.coerceAtLeast(1e-6f), 0.85f)
    var boxW = maxW
    var boxH = boxW / aspect
    if (boxH > maxH) {
        boxH = maxH
        boxW = boxH * aspect
    }
    if (single) {
        boxH = max(boxH, 0.45f * maxH)
        boxW = max(boxW, boxH * 0.85f).coerceAtMost(maxW)
    }

    val zoom = style.zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
    val scale = min(boxW / projW, boxH / projH) * zoom
    val lonRange = lons.max() - lons.min()
    val midLon = ((lons.min() + lons.max()) * 0.5).toFloat() - style.pan.x * lonRange.toFloat().coerceAtLeast(2f) / zoom
    val halfLon = boxW / scale / 0.012f + 6f
    return MapView(
        rect = RectF(0f, 0f, boxW, boxH),
        proj = proj,
        scale = scale,
        center = ((minX + maxX) * 0.5f - style.pan.x * projW / zoom) to ((minY + maxY) * 0.5f - style.pan.y * projH / zoom),
        visibleLon = (midLon - halfLon)..(midLon + halfLon),
        zoom = zoom,
        lonSpan = lonRange / zoom,
    )
}

/** Min..max of projected values, widened to a minimum span so a point still frames. */
private fun span(values: List<Float>): ClosedFloatingPointRange<Float> {
    val lo = values.min()
    val hi = values.max()
    val half = max(hi - lo, 0.018f) * 0.5f
    val mid = (lo + hi) * 0.5f
    return (mid - half)..(mid + half)
}

private fun drawOutlines(canvas: Canvas, view: MapView, slice: MapSlice, style: OverlayStyle) {
    val boxW = view.rect.width()
    val zoomFactor = sqrt(view.zoom).coerceIn(0.75f, 2.5f)
    val border = max(1.2f, 0.005f * boxW * zoomFactor)
    val halo = if (ColorUtils.calculateLuminance(style.borderColor) < 0.5) Color.argb(140, 255, 255, 255) else Color.argb(140, 0, 0, 0)
    val layer = canvas.saveLayer(view.rect, null)
    canvas.clipRect(view.rect)
    val japan = slice.japan
    if (japan == null) {
        strokeRings(canvas, view, slice.coastline, strokePaint(border, style.borderColor), halo)
    } else {
        strokeRings(canvas, view, japan.neighbours, strokePaint(border, style.borderColor), halo)
        if (view.lonSpan >= 3.0) {
            val faint = strokePaint(max(0.7f, 0.0015f * boxW * zoomFactor), ColorUtils.setAlphaComponent(style.borderColor, 95))
            strokeRings(canvas, view, japan.prefectures, faint, halo = null)
            strokeRings(canvas, view, slice.coastline, strokePaint(border, style.borderColor), halo)
        } else {
            strokeRings(canvas, view, japan.prefectures, strokePaint(border, style.borderColor), halo)
        }
        drawLakes(canvas, view, japan.water, strokePaint(border * 1.5f, halo), strokePaint(border * 0.9f, ColorUtils.setAlphaComponent(style.borderColor, 200)))
    }
    canvas.restoreToCount(layer)
}

/** Strokes visible rings larger than ~1 px as one path, under an optional contrast halo 1.65× wider. */
private fun strokeRings(canvas: Canvas, view: MapView, rings: List<PackedRing>, paint: Paint, halo: Int?) {
    val combined = Path()
    val scratch = Path()
    rings.filter { view.isVisible(it) && view.screenSize(it) >= 1.2f }.forEach {
        projectRing(it, view, closePoly = false, out = scratch, minStep = 0.6f)
        combined.addPath(scratch)
    }
    if (combined.isEmpty) return
    halo?.let { canvas.drawPath(combined, strokePaint(paint.strokeWidth * 1.65f, it)) }
    canvas.drawPath(combined, paint)
}

/** Lakes are punched out of the land layer, then outlined. */
private fun drawLakes(canvas: Canvas, view: MapView, lakes: List<PackedRing>, halo: Paint, shore: Paint) {
    val lake = Path()
    lakes.filter(view::isVisible).forEach {
        projectRing(it, view, closePoly = true, out = lake)
        if (!lake.isEmpty) {
            canvas.drawPath(lake, clearPaint)
            canvas.drawPath(lake, halo)
            canvas.drawPath(lake, shore)
        }
    }
}

/**
 * Projects a ring, splitting it wherever consecutive longitudes jump by more than 170° in normalized space,
 * so both ±180° and (wrapped) 0° crossings break cleanly. Leaves [out] empty when nothing is near the box.
 */
private fun projectRing(ring: PackedRing, view: MapView, closePoly: Boolean, out: Path, minStep: Float = 0f) {
    out.reset()
    val pairs = ring.lonLatPairs
    if (ring.pointCount < 2) return
    val pad = 24f
    val cull = RectF(view.rect.left - pad, view.rect.top - pad, view.rect.right + pad, view.rect.bottom + pad)
    var prevLon = view.proj.normalizeLon(pairs[0].toDouble())
    var prevX = view.x(pairs[0].toDouble(), pairs[1].toDouble())
    var prevY = view.y(pairs[1].toDouble())
    var lastX = prevX
    var lastY = prevY
    var jumped = false
    var visible = false
    out.moveTo(prevX, prevY)
    for (i in 1 until ring.pointCount) {
        val lon = pairs[i * 2].toDouble()
        val lat = pairs[i * 2 + 1].toDouble()
        val adjLon = view.proj.normalizeLon(lon)
        val x = view.x(lon, lat)
        val y = view.y(lat)
        if (abs(adjLon - prevLon) > 170.0) {
            out.moveTo(x, y)
            lastX = x
            lastY = y
            jumped = true
        } else if (minStep <= 0f || hypot(x - lastX, y - lastY) >= minStep) {
            out.lineTo(x, y)
            lastX = x
            lastY = y
            visible = visible || cull.intersects(min(prevX, x), min(prevY, y), max(prevX, x), max(prevY, y))
        }
        prevLon = adjLon
        prevX = x
        prevY = y
    }
    when {
        !visible -> out.reset()
        closePoly && ring.isClosedPolygon && !jumped && ring.pointCount >= 3 -> out.close()
    }
}

private fun drawRoute(canvas: Canvas, view: MapView, input: MapInputs, style: OverlayStyle, mid: Coord?, unit: Float) {
    val stroke = max(2.2f, 0.01f * view.rect.width())
    val routeLum = ColorUtils.calculateLuminance(style.routeColor)
    val path = Path()
    val track = input.track
    if (track.isNotEmpty()) {
        for (poly in track) {
            var prevLon = view.proj.normalizeLon(poly[0].lon)
            path.moveTo(view.x(poly[0]), view.y(poly[0]))
            for (c in poly.drop(1)) {
                val adjLon = view.proj.normalizeLon(c.lon)
                if (abs(adjLon - prevLon) > 170.0) path.moveTo(view.x(c), view.y(c)) else path.lineTo(view.x(c), view.y(c))
                prevLon = adjLon
            }
        }
        val casing = if (routeLum > 0.85) Color.argb(160, 0, 0, 0) else Color.WHITE
        canvas.drawPath(path, strokePaint(1.65f * stroke, casing))
        canvas.drawPath(path, strokePaint(stroke, style.routeColor))
        return
    }
    val start = input.from ?: return
    val end = input.to ?: return
    val (sx, sy) = view.x(start) to view.y(start)
    val (ex, ey) = view.x(end) to view.y(end)
    path.moveTo(sx, sy)
    if (mid != null) {
        val (mx, my) = view.x(mid) to view.y(mid)
        path.quadTo((sx + mx) * 0.5f, min(sy, my) - 30f * unit, mx, my)
        path.quadTo((mx + ex) * 0.5f, min(my, ey) - 30f * unit, ex, ey)
    } else {
        path.quadTo((sx + ex) * 0.5f, min(sy, ey) - min(42f * unit, hypot(ex - sx, ey - sy) * 0.24f), ex, ey)
    }
    val dash = DashPathEffect(floatArrayOf(0.85f * stroke, 2.15f * stroke), 0f)
    val halo = if (routeLum > 0.45) Color.argb(130, 0, 0, 0) else Color.argb(155, 255, 255, 255)
    canvas.drawPath(path, strokePaint(1.6f * stroke, halo).apply { pathEffect = dash })
    canvas.drawPath(path, strokePaint(stroke, style.routeColor).apply { pathEffect = dash })
}

private fun drawMarkers(canvas: Canvas, view: MapView, input: MapInputs, mid: Coord?, fallback: Coord) {
    val r = max(6f, 0.04f * view.rect.width())
    val start = input.from
    val end = input.to
    if (input.kind == RouteKind.SPOT || (start == null && end == null)) {
        val p = input.photo ?: fallback
        bullseye(canvas, view.x(p), view.y(p), r, SKY)
        return
    }
    if (start == null || end == null) return
    val (sx, sy) = view.x(start) to view.y(start)
    val (ex, ey) = view.x(end) to view.y(end)
    bullseye(canvas, ex, ey, r, CORAL)
    val midXY = mid?.let { view.x(it) to view.y(it) }
    if (input.kind == RouteKind.FLIGHT) {
        val (px, py) = midXY ?: (sx to sy)
        if (midXY != null) bullseye(canvas, sx, sy, r, SKY)
        val heading = Math.toDegrees(atan2((ey - py).toDouble(), (ex - px).toDouble())).toFloat() + 90f
        planeDisc(canvas, px, py, r * 1.25f, heading)
    } else {
        bullseye(canvas, sx, sy, r, SKY)
        midXY?.let { (mx, my) -> teardrop(canvas, mx, my, r * 1.35f) }
    }
}

private fun bullseye(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
    canvas.drawCircle(cx, cy, 1.65f * r, fillPaint(ColorUtils.setAlphaComponent(color, 62)))
    canvas.drawCircle(cx, cy, 0.82f * r, fillPaint(color))
    canvas.drawCircle(cx, cy, 0.88f * r, strokePaint(0.24f * r, Color.WHITE))
    canvas.drawCircle(cx, cy, 0.26f * r, fillPaint(Color.WHITE))
}

private fun planeDisc(canvas: Canvas, cx: Float, cy: Float, r: Float, degrees: Float) {
    canvas.drawCircle(cx, cy, r * 1.28f, fillPaint(Color.argb(65, 79, 195, 247)))
    val disc = fillPaint(Color.WHITE).apply { setShadowLayer(r * 0.35f, 0f, r * 0.1f, Color.argb(110, 0, 0, 0)) }
    canvas.drawCircle(cx, cy, r * 0.95f, disc)
    canvas.drawPath(jet(cx, cy, r * 0.95f / 14.5f, degrees), fillPaint(INK))
}

private fun teardrop(canvas: Canvas, px: Float, py: Float, r: Float) {
    val pin = Path().apply {
        moveTo(px, py)
        cubicTo(px - r * 0.9f, py - r * 1.1f, px - r * 0.95f, py - r * 2.2f, px, py - r * 2.2f)
        cubicTo(px + r * 0.95f, py - r * 2.2f, px + r * 0.9f, py - r * 1.1f, px, py)
        close()
    }
    canvas.drawPath(pin, fillPaint(RED))
    canvas.drawPath(pin, strokePaint(max(1.8f, r * 0.18f), Color.WHITE).apply { strokeCap = Paint.Cap.BUTT })
    canvas.drawCircle(px, py - r * 1.45f, r * 0.34f, fillPaint(Color.WHITE))
}

internal fun pushpin(canvas: Canvas, cx: Float, bottomY: Float, size: Float) {
    canvas.drawLine(cx, bottomY - size * 0.55f, cx, bottomY, strokePaint(max(1.8f, size * 0.11f), 0xFFCFD8DC.toInt()))
    val headY = bottomY - size * 0.72f
    val headR = size * 0.28f
    val head = fillPaint(RED).apply { setShadowLayer(size * 0.18f, 0f, size * 0.05f, Color.argb(120, 0, 0, 0)) }
    canvas.drawCircle(cx, headY, headR, head)
    canvas.drawCircle(cx - headR * 0.28f, headY - headR * 0.28f, headR * 0.26f, fillPaint(Color.argb(150, 255, 255, 255)))
}
