package jp.nico2525.sukashimap.ui.editor

import android.graphics.RectF
import android.view.ViewGroup
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import jp.nico2525.sukashimap.model.MAX_SCALE
import jp.nico2525.sukashimap.model.MAX_ZOOM
import jp.nico2525.sukashimap.model.MIN_SCALE
import jp.nico2525.sukashimap.model.MIN_ZOOM
import jp.nico2525.sukashimap.model.NormOffset
import jp.nico2525.sukashimap.model.OverlayStyle
import jp.nico2525.sukashimap.model.Target
import jp.nico2525.sukashimap.render.OverlayCache
import jp.nico2525.sukashimap.render.OverlayLayout
import jp.nico2525.sukashimap.render.OverlayRenderer
import jp.nico2525.sukashimap.ui.EditorState
import jp.nico2525.sukashimap.ui.Media
import jp.nico2525.sukashimap.ui.SukashiViewModel
import kotlinx.coroutines.delay
import kotlin.math.hypot

/** What the finger is doing to an overlay. */
private sealed interface Drag {
    val target: Target

    data class Move(override val target: Target, val startCenter: Offset) : Drag
    data class Resize(override val target: Target, val center: Offset, val startDistance: Float, val startScale: Float) : Drag
    /** Two fingers over the map zoom and pan its contents; the box size converts pan to map fractions. */
    data class Pinch(val width: Float, val height: Float) : Drag {
        override val target = Target.MAP
    }
}

private class LayoutHolder(var value: OverlayLayout? = null)

/** The photo/video with its live overlay, framed to the media aspect inside the available space. */
@Composable
fun OverlayStage(vm: SukashiViewModel, state: EditorState, modifier: Modifier = Modifier) {
    val media = state.media ?: return
    BoxWithConstraints(modifier.padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        val aspect = (media.width.toFloat() / media.height.coerceAtLeast(1)).coerceIn(0.3f, 3.2f)
        val (w, h) = if (maxWidth / maxHeight > aspect) maxHeight * aspect to maxHeight else maxWidth to maxWidth / aspect
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.size(w, h).border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), MaterialTheme.shapes.large),
        ) {
            Box(Modifier.fillMaxSize().clip(MaterialTheme.shapes.large)) {
                when (media) {
                    is Media.Photo -> {
                        val image = remember(media.staged) { media.staged.asImageBitmap() }
                        Image(image, "プレビュー画像", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                    }
                    // The view keeps the player it was created with, so another video needs a new layer.
                    is Media.Video -> key(media.uri) {
                        VideoLayer(media, onError = { vm.message("この動画は再生できません（$it）") }, paused = state.busy != null)
                    }
                }
                OverlayCanvas(vm, state)
            }
        }
    }
}

@Composable
private fun OverlayCanvas(vm: SukashiViewModel, state: EditorState) {
    val context = LocalContext.current
    val cache = remember { OverlayCache() }
    val layout = remember { LayoutHolder() }
    // Gesture state is read only inside the draw lambda, so dragging redraws without recomposing the editor.
    var live by remember { mutableStateOf<OverlayStyle?>(null) }
    var drag by remember { mutableStateOf<Drag?>(null) }
    var token by remember { mutableIntStateOf(0) }
    val latest by rememberUpdatedState(state)
    LaunchedEffect(state.style) {
        if (drag == null) live = null
        vm.preview = null
    }
    LaunchedEffect(state.style, state.info, state.slice) {
        delay(180)
        token++
    }
    val accent = MaterialTheme.colorScheme.primary
    Canvas(
        Modifier.fillMaxSize().pointerInput(Unit) {
            overlayGestures(
                layout = { layout.value },
                base = { live ?: latest.style },
                onDrag = { drag = it },
                onStyle = { live = it },
                onCommit = { style -> vm.updateStyle { style } },
            )
        },
    ) {
        val style = live ?: vm.preview ?: state.style
        if (state.media is Media.Video && state.crop.margin > 0f) drawMatte(state.crop.frameColorArgb, state.crop.margin)
        drawIntoCanvas { canvas ->
            val result = OverlayRenderer.render(
                context,
                canvas.nativeCanvas,
                size.width,
                size.height,
                state.info,
                style,
                state.slice,
                cache,
                token,
                drag != null || vm.preview != null,
            )
            layout.value = result
            drag?.let { active -> result.bounds(active.target)?.let { highlight(it.left, it.top, it.right, it.bottom, accent) } }
        }
    }
}

private fun DrawScope.drawMatte(argb: Int, margin: Float) {
    val color = Color(argb)
    val (padX, padY) = size.width * margin / 2 to size.height * margin / 2
    drawRect(color, Offset.Zero, Size(size.width, padY))
    drawRect(color, Offset(0f, size.height - padY), Size(size.width, padY))
    drawRect(color, Offset(0f, padY), Size(padX, size.height - 2 * padY))
    drawRect(color, Offset(size.width - padX, padY), Size(padX, size.height - 2 * padY))
}

private fun DrawScope.highlight(left: Float, top: Float, right: Float, bottom: Float, accent: Color) {
    drawRoundRect(
        Color.White.copy(alpha = 0.85f), Offset(left - 6f, top - 6f), Size(right - left + 12f, bottom - top + 12f), CornerRadius(12f),
        style = Stroke(2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))),
    )
    drawCircle(accent, 9.dp.toPx(), Offset(right, top))
    drawCircle(Color.White, 4.dp.toPx(), Offset(right, top))
}

/** Top-right handles resize, bodies move; two fingers over the map pinch-zoom and pan its contents. */
private suspend fun PointerInputScope.overlayGestures(
    layout: () -> OverlayLayout?,
    base: () -> OverlayStyle,
    onDrag: (Drag?) -> Unit,
    onStyle: (OverlayStyle) -> Unit,
    onCommit: (OverlayStyle) -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false).position
    val start = base()
    var gesture = layout()?.let { hit(it, down, start, 32.dp.toPx()) }
    onDrag(gesture)
    var style = start
    do {
        val event = awaitPointerEvent()
        val next = nextGesture(gesture, event, layout()?.map)
        if (next != gesture) onDrag(next.also { gesture = it })
        val updated = next?.let { style.apply(it, event, down, Size(size.width.toFloat(), size.height.toFloat())) } ?: style
        if (updated != style) {
            style = updated
            onStyle(style)
            event.changes.forEach { if (it.positionChanged()) it.consume() }
        }
    } while (event.changes.any { it.pressed })
    onDrag(null)
    if (style != start) onCommit(style)
}

/** A second finger over the map (or on a map gesture) turns the gesture into a pinch. */
private fun nextGesture(current: Drag?, event: PointerEvent, map: RectF?): Drag? {
    if (map == null || event.changes.count { it.pressed } < 2) return current
    val centroid = event.calculateCentroid()
    val overMap = current is Drag.Pinch || current?.target == Target.MAP || map.contains(centroid.x, centroid.y)
    return if (overMap) current as? Drag.Pinch ?: Drag.Pinch(map.width(), map.height()) else current
}

private fun OverlayStyle.apply(drag: Drag, event: PointerEvent, down: Offset, canvas: Size): OverlayStyle {
    val pressed = event.changes.count { it.pressed }
    val p = event.changes.first().position
    return when (drag) {
        is Drag.Pinch -> if (pressed < 2) this else event.calculatePan().let { pan ->
            copy(
                zoom = (zoom * event.calculateZoom()).coerceIn(MIN_ZOOM, MAX_ZOOM),
                pan = NormOffset((this.pan.x + pan.x / drag.width).coerceIn(-1.5f, 1.5f), (this.pan.y + pan.y / drag.height).coerceIn(-1.5f, 1.5f)),
            )
        }
        is Drag.Move -> if (pressed != 1) this else {
            val free = NormOffset(
                (drag.startCenter.x + (p.x - down.x) / canvas.width).coerceIn(0.06f, 0.94f),
                (drag.startCenter.y + (p.y - down.y) / canvas.height).coerceIn(0.06f, 0.94f),
            )
            with(drag.target, placement(drag.target).copy(free = free))
        }
        is Drag.Resize -> if (pressed != 1) this else {
            val ratio = (hypot(p.x - drag.center.x, p.y - drag.center.y) / drag.startDistance).coerceIn(0.4f, 2.8f)
            with(drag.target, placement(drag.target).copy(scale = (drag.startScale * ratio).coerceIn(MIN_SCALE, MAX_SCALE)))
        }
    }
}

private fun PointerInputScope.hit(layout: OverlayLayout, p: Offset, style: OverlayStyle, handle: Float): Drag? {
    val boxes = Target.entries.mapNotNull { t -> layout.bounds(t)?.let { t to it } }
    boxes.firstOrNull { (_, r) -> hypot(p.x - r.right, p.y - r.top) <= handle }?.let { (t, r) ->
        return Drag.Resize(t, Offset(r.centerX(), r.centerY()), hypot(p.x - r.centerX(), p.y - r.centerY()).coerceAtLeast(24f), style.placement(t).scale)
    }
    return boxes.firstOrNull { (_, r) -> r.contains(p.x, p.y) }?.let { (t, r) -> Drag.Move(t, Offset(r.centerX() / size.width, r.centerY() / size.height)) }
}

@Composable
private fun VideoLayer(media: Media.Video, onError: (String) -> Unit, paused: Boolean) {
    val latestOnError by rememberUpdatedState(onError)
    val context = LocalContext.current
    var playing by remember { mutableStateOf(true) }
    var muted by remember { mutableStateOf(true) }
    val player = remember {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(media.uri))
            repeatMode = Player.REPEAT_MODE_ONE
            volume = 0f
            prepare()
            playWhenReady = true
        }
    }
    LaunchedEffect(paused) {
        if (paused) {
            player.pause()
            playing = false
        }
    }
    DisposableEffect(player) {
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Log.w("SukashiMap", "Video preview failed", error)
                latestOnError(error.errorCodeName)
            }
        })
        onDispose { player.release() }
    }
    Box(Modifier.fillMaxSize()) {
        AndroidView(
            factory = {
                PlayerView(it).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    this.player = player
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        Row(Modifier.align(Alignment.TopEnd).padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RoundButton(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "一時停止" else "再生") {
                if (player.isPlaying) player.pause() else player.play()
                playing = !playing
            }
            RoundButton(if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, if (muted) "ミュート解除" else "ミュート") {
                muted = !muted
                player.volume = if (muted) 0f else 1f
            }
        }
    }
}

@Composable
private fun RoundButton(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, onClick: () -> Unit) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.85f)) {
        IconButton(onClick = onClick, shapes = IconButtonDefaults.shapes()) { Icon(icon, description) }
    }
}
