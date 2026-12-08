package jp.nico2525.sukashimap.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.graphics.ColorUtils
import jp.nico2525.sukashimap.model.Flight
import jp.nico2525.sukashimap.model.Leg
import jp.nico2525.sukashimap.model.MAX_SCALE
import jp.nico2525.sukashimap.model.MIN_SCALE
import jp.nico2525.sukashimap.model.NormOffset
import jp.nico2525.sukashimap.model.OverlayStyle
import jp.nico2525.sukashimap.model.Placement
import jp.nico2525.sukashimap.model.Road
import jp.nico2525.sukashimap.model.Spot
import jp.nico2525.sukashimap.model.Target
import jp.nico2525.sukashimap.model.TextRole
import jp.nico2525.sukashimap.model.Train
import jp.nico2525.sukashimap.model.TransportInfo
import jp.nico2525.sukashimap.model.code
import kotlin.math.ceil
import kotlin.math.max

/** Canvas-level metrics shared by the text block and the map box. */
class Frame(val width: Float, val height: Float) {
    val landscape = width > height
    val shrink = if (landscape) 0.85f else 1f
    val unit = width / 1000f * shrink
    val textMargin = 0.05f * width * shrink
    val mapMargin = 0.03f * width * shrink

    /** One placement rule for every draggable overlay: free centre clamped to the canvas, else a corner. */
    fun place(p: Placement, w: Float, h: Float, margin: Float, minBound: Float): RectF {
        val free = p.free
        val left = if (free != null) {
            (free.x * width - w / 2).coerceIn(minBound, (width - w - minBound).coerceAtLeast(minBound))
        } else if (p.corner.isRight) (width - margin - w).coerceAtLeast(minBound) else margin
        val top = if (free != null) {
            (free.y * height - h / 2).coerceIn(minBound, (height - h - minBound).coerceAtLeast(minBound))
        } else if (p.corner.isBottom) (height - margin - h).coerceAtLeast(minBound) else margin
        return RectF(left, top, left + w, top + h)
    }
}

data class OverlayLayout(val text: RectF, val map: RectF?) {
    fun bounds(target: Target): RectF? = when (target) {
        Target.TEXT -> text
        Target.MAP -> map
    }
}

/** Everything the map raster depends on except its on-canvas placement, zoom and pan. */
private data class MapContent(val w: Float, val h: Float, val info: TransportInfo, val slice: MapSlice, val route: Int, val border: Int)

private data class MapViewKey(val placement: Placement, val zoom: Float, val pan: NormOffset)

private val OverlayStyle.mapViewKey get() = MapViewKey(map, zoom, pan)

/**
 * Preview-only raster of the map layer. While a drag is in flight ([settleToken] unchanged) the cached raster
 * is transformed instead of re-projecting thousands of coastline vertices; a new token re-renders exactly.
 */
class MapCache {
    private var bitmap: Bitmap? = null
    private var bounds: RectF? = null
    private var content: MapContent? = null
    private var built: OverlayStyle? = null
    private var token = -1

    internal fun draw(canvas: Canvas, frame: Frame, info: TransportInfo, style: OverlayStyle, slice: MapSlice, settleToken: Int): RectF? {
        val key = MapContent(frame.width, frame.height, info, slice, style.routeColor, style.borderColor)
        val old = built
        val oldBounds = bounds
        val raster = bitmap
        return when {
            raster == null || content != key || old == null -> rebuild(canvas, frame, info, style, slice, key, settleToken)
            old.mapViewKey == style.mapViewKey -> oldBounds.also { canvas.drawBitmap(raster, 0f, 0f, null) }
            token == settleToken && oldBounds != null -> transformed(canvas, frame, raster, oldBounds, old, style)
            else -> rebuild(canvas, frame, info, style, slice, key, settleToken)
        }
    }

    private fun rebuild(canvas: Canvas, frame: Frame, info: TransportInfo, style: OverlayStyle, slice: MapSlice, key: MapContent, settleToken: Int): RectF? {
        val w = ceil(frame.width).toInt().coerceAtLeast(1)
        val h = ceil(frame.height).toInt().coerceAtLeast(1)
        if (w.toLong() * h > 16_000_000L) return drawMap(canvas, frame, info, style, slice)
        val raster = bitmap?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        raster.eraseColor(Color.TRANSPARENT)
        val drawn = drawMap(Canvas(raster), frame, info, style, slice)
        bitmap = raster
        bounds = drawn
        content = key
        built = style
        token = settleToken
        canvas.drawBitmap(raster, 0f, 0f, null)
        return drawn
    }

    private fun transformed(canvas: Canvas, frame: Frame, raster: Bitmap, old: RectF, oldStyle: OverlayStyle, style: OverlayStyle): RectF {
        val ratio = if (oldStyle.map.scale > 0f) style.map.scale / oldStyle.map.scale else 1f
        val minBound = frame.mapMargin * 0.4f
        val w = (old.width() * ratio).coerceIn(1f, (frame.width - minBound * 2f).coerceAtLeast(1f))
        val h = (old.height() * ratio).coerceIn(1f, (frame.height - minBound * 2f).coerceAtLeast(1f))
        val target = frame.place(style.map, w, h, frame.mapMargin, minBound)
        val zoom = if (oldStyle.zoom > 0f) style.zoom / oldStyle.zoom else 1f
        canvas.save()
        canvas.clipRect(target)
        canvas.translate(target.left, target.top)
        canvas.scale(target.width() / old.width(), target.height() / old.height())
        canvas.translate(-old.left, -old.top)
        canvas.translate(
            old.centerX() + (style.pan.x - oldStyle.pan.x) * old.width(),
            old.centerY() + (style.pan.y - oldStyle.pan.y) * old.height(),
        )
        canvas.scale(zoom, zoom)
        canvas.translate(-old.centerX(), -old.centerY())
        canvas.drawBitmap(raster, 0f, 0f, null)
        canvas.restore()
        return target
    }
}

object OverlayRenderer {
    fun render(
        context: Context,
        canvas: Canvas,
        width: Float,
        height: Float,
        info: TransportInfo,
        style: OverlayStyle,
        slice: MapSlice?,
        cache: MapCache? = null,
        settleToken: Int = 0,
    ): OverlayLayout {
        val frame = Frame(width, height)
        val map = if (style.showMap && slice != null) {
            cache?.draw(canvas, frame, info, style, slice, settleToken) ?: drawMap(canvas, frame, info, style, slice)
        } else {
            null
        }
        return OverlayLayout(drawText(context, canvas, frame, info, style), map)
    }
}

// --- Text block: rows of spans -------------------------------------------------------------------

private sealed interface Span {
    val width: Float

    data class Text(val text: String, val paint: Paint) : Span {
        override val width = paint.measureText(text)
    }

    data class Gap(override val width: Float) : Span

    /** Inline airliner glyph of [size], centred at the left of a [width] slot. */
    data class Plane(val size: Float, override val width: Float, val color: Int) : Span

    data class Arrow(override val width: Float) : Span

    data class Pin(val size: Float) : Span {
        override val width get() = size
    }
}

private class Row(val spans: List<Span>, val height: Float) {
    val width = spans.sumOf { it.width.toDouble() }.toFloat()
}

/** Paint factory for one render: role sizes, glyph-safe typefaces and the contrast shadow. */
private class TextKit(context: Context, val style: OverlayStyle, unit: Float) {
    private val custom = style.font.typeface(context)
    val bold: Typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    val regular: Typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    val shadow = if (ColorUtils.calculateLuminance(style.textColor) < 0.25) Color.argb(120, 255, 255, 255) else Color.argb(180, 0, 0, 0)
    val base = unit * style.text.scale.coerceIn(MIN_SCALE, MAX_SCALE)

    fun u(role: TextRole) = base * style.size(role)

    /** Text span sized `k × u`, in the overlay font unless it lacks a glyph (then the system CJK bold). */
    fun text(s: String, k: Float, u: Float, alpha: Int = 255, shadowMul: Float = 1f, face: Typeface = safe(s)) =
        Span.Text(s, Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = face
            textSize = k * u
            color = ColorUtils.setAlphaComponent(style.textColor, alpha)
            setShadowLayer(8f * u * shadowMul, 0f, 1.2f * u, shadow)
        })

    /** Latin-only bundled fonts (e.g. Artemis Inter's 143 glyphs) must never render tofu. */
    fun safe(s: String): Typeface {
        val font = style.font
        if (s.isBlank()) return custom
        if (!font.coversCjk && s.any { it.code >= 0x3000 }) return bold
        val probe = Paint().apply { typeface = custom }
        val missing = s.codePoints().anyMatch { !Character.isWhitespace(it) && !probe.hasGlyph(String(Character.toChars(it))) }
        return if (missing) bold else custom
    }
}

private fun drawText(context: Context, canvas: Canvas, frame: Frame, info: TransportInfo, style: OverlayStyle): RectF {
    val kit = TextKit(context, style, frame.unit)
    val rows = legRows(kit, info.leg, frame.width) + listOfNotNull(
        info.locationText?.let { loc ->
            val u = kit.u(TextRole.LOCATION)
            Row(listOf(Span.Pin(26f * u), Span.Gap(8f * u), kit.text(loc, 28f, u, shadowMul = 0.75f, face = kit.bold)), 38f * u)
        },
        info.dateText?.let { date ->
            val u = kit.u(TextRole.DATE)
            Row(listOf(kit.text(date, 25f, u, alpha = 205, shadowMul = 0.75f, face = kit.bold)), 34f * u)
        },
    )
    val m = frame.textMargin
    if (rows.isEmpty()) return RectF(m, m, m + 100f * kit.base, m + 50f * kit.base)
    val block = frame.place(style.text, rows.maxOf { it.width }, rows.sumOf { it.height.toDouble() }.toFloat(), m, m * 0.3f)
    var top = block.top
    for (row in rows) {
        var x = if (style.text.corner.isRight) block.right - row.width else block.left
        val baseline = top + row.height * 0.78f
        row.spans.forEach { span ->
            drawSpan(canvas, span, x, baseline, kit)
            x += span.width
        }
        top += row.height
    }
    return block
}

private fun drawSpan(canvas: Canvas, span: Span, x: Float, baseline: Float, kit: TextKit) {
    when (span) {
        is Span.Text -> canvas.drawText(span.text, x, baseline, span.paint)
        is Span.Gap -> Unit
        is Span.Plane -> canvas.drawPath(
            jet(x + span.size * 0.5f, baseline - span.size * 0.4f, span.size / 21f, 90f),
            fillPaint(span.color).apply { setShadowLayer(span.size / 7f, 0f, span.size / 42f, kit.shadow) },
        )
        is Span.Arrow -> {
            val u = span.width / 34f
            val y = baseline - span.width * 0.45f
            val head = span.width * 0.34f
            val stroke = max(2.2f, 4.4f * u)
            val right = x + span.width
            val path = Path().apply {
                moveTo(x, y)
                lineTo(right - stroke * 0.4f, y)
                moveTo(right - head, y - head * 0.78f)
                lineTo(right, y)
                lineTo(right - head, y + head * 0.78f)
            }
            canvas.drawPath(path, strokePaint(stroke, kit.style.textColor).apply { setShadowLayer(6f * u, 0f, u, kit.shadow) })
        }
        is Span.Pin -> pushpin(canvas, x + span.size * 0.45f, baseline + span.size / 13f, span.size)
    }
}

private fun legRows(kit: TextKit, leg: Leg, canvasWidth: Float): List<Row> {
    val t = kit.u(TextRole.TITLE)
    val s = kit.u(TextRole.SUBTITLE)
    fun title(text: String) = text.trim().takeIf { it.isNotEmpty() }?.let { Row(listOf(kit.text(it, 46f, t)), 54f * t) }
    return when (leg) {
        is Flight -> flightRows(kit, leg, t, s)
        is Train -> listOfNotNull(title(leg.line), trainNameRow(kit, leg, s)) + arrowRows(kit, leg.from.name, leg.to.name, s, canvasWidth)
        is Road -> listOfNotNull(title(leg.title)) + arrowRows(kit, leg.from.name, leg.to.name, s, canvasWidth)
        is Spot -> leg.lines.map { it.trim() }.filter { it.isNotEmpty() }.mapIndexed { i, line ->
            val u = if (i == 0) t else s
            Row(listOf(kit.text(line, 48f, u)), 56f * u)
        }
    }
}

private fun flightRows(kit: TextKit, leg: Flight, t: Float, s: Float): List<Row> {
    val code = leg.code
    val reg = leg.registration.trim()
    val dep = leg.from.code.trim().uppercase()
    val arr = leg.to.code.trim().uppercase()
    val sub = { name: String -> kit.text(name.trim(), 24f, s, alpha = 225, shadowMul = 0.75f, face = kit.regular) }
    val ident = when {
        code.isNotEmpty() && reg.isNotEmpty() -> max(t, s).let { u ->
            Row(listOf(kit.text(code, 46f, t), Span.Gap(12f * u), kit.text(reg, 39f, s, alpha = 235)), 54f * u)
        }
        code.isNotEmpty() -> Row(listOf(kit.text(code, 46f, t)), 54f * t)
        reg.isNotEmpty() -> Row(listOf(kit.text(reg, 39f, s)), 52f * s)
        else -> null
    }
    val face = kit.safe(dep + arr)
    val codes = when {
        dep.isNotEmpty() && arr.isNotEmpty() -> Row(
            listOf(kit.text(dep, 52f, t, face = face), Span.Gap(15f * t), Span.Plane(42f * t, 42f * t, kit.style.textColor), Span.Gap(15f * t), kit.text(arr, 52f, t, face = face)),
            62f * t,
        )
        dep.isNotEmpty() || arr.isNotEmpty() -> Row(listOf(kit.text(dep.ifEmpty { arr }, 52f, t)), 62f * t)
        else -> null
    }
    return listOfNotNull(
        ident,
        codes,
        leg.from.name.takeIf { it.isNotBlank() }?.let { Row(listOf(sub(it)), 30f * s) },
        leg.to.name.takeIf { it.isNotBlank() }?.let {
            Row(listOf(Span.Plane(19f * s, 28f * s, ColorUtils.setAlphaComponent(kit.style.textColor, 230)), sub(it)), 32f * s)
        },
    )
}

private fun trainNameRow(kit: TextKit, leg: Train, s: Float): Row? {
    val name = leg.name.trim()
    val vehicle = leg.vehicle.trim()
    return when {
        name.isNotEmpty() && vehicle.isNotEmpty() ->
            Row(listOf(kit.text(name, 45f, s), Span.Gap(12f * s), kit.text(vehicle, 39f, s, alpha = 230)), 52f * s)
        name.isNotEmpty() || vehicle.isNotEmpty() -> Row(listOf(kit.text(name.ifEmpty { vehicle }, 45f, s)), 52f * s)
        else -> null
    }
}

/** `dep → arr` on one line, or two lines when it would cover more than half the canvas. */
private fun arrowRows(kit: TextKit, depRaw: String, arrRaw: String, s: Float, canvasWidth: Float): List<Row> {
    val dep = depRaw.trim()
    val arr = arrRaw.trim()
    val face = kit.safe(dep + arr)
    if (dep.isEmpty() || arr.isEmpty()) {
        return listOfNotNull(dep.ifEmpty { arr }.takeIf { it.isNotEmpty() }?.let { Row(listOf(kit.text(it, 46f, s, face = face)), 54f * s) })
    }
    val depSpan = kit.text(dep, 46f, s, face = face)
    val tail = listOf(Span.Arrow(34f * s), Span.Gap(12f * s), kit.text(arr, 46f, s, face = face))
    val oneLine = Row(listOf(depSpan, Span.Gap(12f * s)) + tail, 54f * s)
    return if (oneLine.width > 0.5f * canvasWidth) listOf(Row(listOf(depSpan), 52f * s), Row(tail, 54f * s)) else listOf(oneLine)
}
