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
import jp.nico2525.sukashimap.model.Corner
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

    fun placeMap(p: Placement, w: Float, h: Float) = place(p, w, h, mapMargin, mapMargin * 0.4f)
}

data class OverlayLayout(val text: RectF, val map: RectF?) {
    fun bounds(target: Target): RectF? = when (target) {
        Target.TEXT -> text
        Target.MAP -> map
    }
}

/** Raster key: map inputs, datasets, colours and the box's own size/zoom/pan — never its position. */
private data class MapKey(
    val input: MapInputs,
    val slice: MapSlice,
    val route: Int,
    val border: Int,
    val unit: Float,
    val w: Float,
    val h: Float,
    val zoom: Float,
    val pan: NormOffset,
) {
    fun sameContent(other: MapKey) = copy(w = other.w, h = other.h, zoom = other.zoom, pan = other.pan) == other
}

/**
 * Preview-only raster of the map box in box-local coordinates. Moving the box only blits it elsewhere; while a
 * resize or pinch is in flight (gesture active, or [settleToken] unchanged) the raster is transformed instead of
 * re-projecting thousands of coastline vertices, and a new token re-rasterizes exactly.
 */
/** Preview raster caches for both overlays; exports draw directly. */
class OverlayCache {
    internal val map = MapCache()
    internal val text = TextCache()
}

internal class MapCache {
    private var bitmap: Bitmap? = null
    private var key: MapKey? = null
    private var token = -1

    internal fun draw(canvas: Canvas, frame: Frame, info: TransportInfo, style: OverlayStyle, slice: MapSlice, settleToken: Int, interactive: Boolean): RectF? {
        val input = info.mapInputs
        val box = mapBox(frame, input, style, slice) ?: return null
        val rect = frame.placeMap(style.map, box.width, box.height)
        val next = MapKey(input, slice, style.routeColor, style.borderColor, frame.unit, box.width, box.height, style.zoom, style.pan)
        val old = key
        val raster = bitmap
        when {
            raster != null && old == next -> canvas.drawBitmap(raster, rect.left, rect.top, null)
            raster != null && old != null && old.sameContent(next) && (interactive || token == settleToken) ->
                transformed(canvas, raster, old, next, rect)
            else -> canvas.drawBitmap(rebuild(box, style, slice, next, settleToken), rect.left, rect.top, null)
        }
        return rect
    }

    private fun rebuild(box: MapBox, style: OverlayStyle, slice: MapSlice, next: MapKey, settleToken: Int): Bitmap {
        val w = ceil(box.width).toInt().coerceAtLeast(1)
        val h = ceil(box.height).toInt().coerceAtLeast(1)
        val raster = bitmap?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        raster.eraseColor(Color.TRANSPARENT)
        box.draw(Canvas(raster), style, slice)
        bitmap = raster
        key = next
        token = settleToken
        return raster
    }

    private fun transformed(canvas: Canvas, raster: Bitmap, old: MapKey, next: MapKey, rect: RectF) {
        val zoom = if (old.zoom > 0f) next.zoom / old.zoom else 1f
        canvas.save()
        canvas.clipRect(rect)
        canvas.translate(rect.left, rect.top)
        canvas.scale(rect.width() / old.w, rect.height() / old.h)
        canvas.translate(old.w / 2 + (next.pan.x - old.pan.x) * old.w, old.h / 2 + (next.pan.y - old.pan.y) * old.h)
        canvas.scale(zoom, zoom)
        canvas.translate(-old.w / 2, -old.h / 2)
        canvas.drawBitmap(raster, 0f, 0f, null)
        canvas.restore()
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
        cache: OverlayCache? = null,
        settleToken: Int = 0,
        interactive: Boolean = false,
    ): OverlayLayout {
        val frame = Frame(width, height)
        val map = if (style.showMap && slice != null) {
            if (cache != null) cache.map.draw(canvas, frame, info, style, slice, settleToken, interactive) else drawMap(canvas, frame, info, style, slice)
        } else {
            null
        }
        val text = cache?.text?.draw(context, canvas, frame, info, style) ?: drawText(context, canvas, frame, info, style)
        return OverlayLayout(text, map)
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
private class TextKit(context: Context, val overlay: OverlayStyle, unit: Float) {
    private val custom = overlay.font.typeface(context)
    val bold: Typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    val regular: Typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    val shadow = if (ColorUtils.calculateLuminance(overlay.textColor) < 0.25) Color.argb(120, 255, 255, 255) else Color.argb(180, 0, 0, 0)
    val base = unit * overlay.text.scale.coerceIn(MIN_SCALE, MAX_SCALE)

    fun u(role: TextRole) = base * overlay.size(role)

    /** Text span sized `k × u`, in the overlay font unless it lacks a glyph (then the system CJK bold). */
    fun text(s: String, k: Float, u: Float, alpha: Int = 255, shadowMul: Float = 1f, face: Typeface = safe(s)) =
        Span.Text(s, Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = face
            textSize = k * u
            color = ColorUtils.setAlphaComponent(overlay.textColor, alpha)
            setShadowLayer(8f * u * shadowMul, 0f, 1.2f * u, shadow)
        })

    /** Latin-only bundled fonts (e.g. Artemis Inter's 143 glyphs) must never render tofu. */
    fun safe(s: String): Typeface {
        val font = overlay.font
        if (s.isBlank()) return custom
        if (!font.coversCjk && s.any { it.code >= 0x3000 }) return bold
        val probe = Paint().apply { typeface = custom }
        val missing = s.codePoints().anyMatch { !Character.isWhitespace(it) && !probe.hasGlyph(String(Character.toChars(it))) }
        return if (missing) bold else custom
    }
}

/** Laid-out text rows; [pad] leaves room for glyph shadows when rasterized on their own. */
private class TextBlock(val rows: List<Row>, val kit: TextKit) {
    val width = rows.maxOfOrNull { it.width } ?: 0f
    val height = rows.sumOf { it.height.toDouble() }.toFloat()
    val pad = 16f * kit.base * MAX_SCALE

    fun draw(canvas: Canvas, left: Float, top: Float, alignRight: Boolean) {
        var y = top
        for (row in rows) {
            var x = if (alignRight) left + width - row.width else left
            val baseline = y + row.height * 0.78f
            row.spans.forEach { span ->
                drawSpan(canvas, span, x, baseline, kit)
                x += span.width
            }
            y += row.height
        }
    }
}

private fun textBlock(context: Context, frame: Frame, info: TransportInfo, style: OverlayStyle): TextBlock {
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
    return TextBlock(rows, kit)
}

/** An empty block still reports a small hit area at the margin so it can be found and dragged. */
private fun placeText(frame: Frame, style: OverlayStyle, w: Float, h: Float, base: Float): RectF {
    val m = frame.textMargin
    if (w <= 0f) return RectF(m, m, m + 100f * base, m + 50f * base)
    return frame.place(style.text, w, h, m, m * 0.3f)
}

private fun drawText(context: Context, canvas: Canvas, frame: Frame, info: TransportInfo, style: OverlayStyle): RectF {
    val block = textBlock(context, frame, info, style)
    return placeText(frame, style, block.width, block.height, block.kit.base).also { block.draw(canvas, it.left, it.top, style.text.corner.isRight) }
}

/** What the text raster depends on: everything but the block's position. */
private data class TextKey(
    val w: Float,
    val h: Float,
    val leg: Leg,
    val location: String?,
    val date: String?,
    val style: OverlayStyle,
)

/**
 * Preview-only raster of the text block, drawn on the CPU once per content change. Moving the block only blits it,
 * and size changes re-rasterize on the CPU instead of re-blurring every glyph shadow on the GPU each frame.
 */
internal class TextCache {
    private var bitmap: Bitmap? = null
    private var key: TextKey? = null
    private var size = RectF()
    private var pad = 0f
    private var base = 0f

    internal fun draw(context: Context, canvas: Canvas, frame: Frame, info: TransportInfo, style: OverlayStyle): RectF {
        // Position-only fields are normalised out of the key.
        val alignment = if (style.text.corner.isRight) Corner.TOP_RIGHT else Corner.TOP_LEFT
        val keyStyle = style.copy(text = Placement(alignment, scale = style.text.scale), map = Placement(Corner.TOP_LEFT), zoom = 1f, pan = NormOffset(0f, 0f))
        val next = TextKey(frame.width, frame.height, info.leg, info.locationText, info.dateText, keyStyle)
        if (next != key) rebuild(textBlock(context, frame, info, style), next)
        val rect = placeText(frame, style, size.width(), size.height(), base)
        bitmap?.let { canvas.drawBitmap(it, rect.left - pad, rect.top - pad, null) }
        return rect
    }

    private fun rebuild(block: TextBlock, next: TextKey) {
        key = next
        size = RectF(0f, 0f, block.width, block.height)
        pad = block.pad
        base = block.kit.base
        if (block.rows.isEmpty()) {
            bitmap = null
            return
        }
        val raster = Bitmap.createBitmap(ceil(block.width + 2 * pad).toInt(), ceil(block.height + 2 * pad).toInt(), Bitmap.Config.ARGB_8888)
        block.draw(Canvas(raster), pad, pad, next.style.text.corner.isRight)
        bitmap = raster
    }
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
            canvas.drawPath(path, strokePaint(stroke, kit.overlay.textColor).apply { setShadowLayer(6f * u, 0f, u, kit.shadow) })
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
            listOf(
                kit.text(dep, 52f, t, face = face),
                Span.Gap(15f * t),
                Span.Plane(42f * t, 42f * t, kit.overlay.textColor),
                Span.Gap(15f * t),
                kit.text(arr, 52f, t, face = face),
            ),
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
            Row(listOf(Span.Plane(19f * s, 28f * s, ColorUtils.setAlphaComponent(kit.overlay.textColor, 230)), sub(it)), 32f * s)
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
