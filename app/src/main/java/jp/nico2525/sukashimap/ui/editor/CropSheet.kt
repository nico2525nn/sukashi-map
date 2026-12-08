package jp.nico2525.sukashimap.ui.editor

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import jp.nico2525.sukashimap.export.MediaIo
import jp.nico2525.sukashimap.model.CropAspectPreset
import jp.nico2525.sukashimap.model.CropFrameSettings
import jp.nico2525.sukashimap.ui.components.AppSheet
import jp.nico2525.sukashimap.ui.components.LabeledSlider
import jp.nico2525.sukashimap.ui.components.SectionCard
import jp.nico2525.sukashimap.ui.components.SegmentedRow
import jp.nico2525.sukashimap.ui.components.Swatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

private val FRAME_COLORS = listOf(0xFFFFFFFF.toInt() to "白", 0xFFF6F2EA.toInt() to "生成り", 0xFF121418.toInt() to "黒")

/** Crop/aspect and matte frame. The live preview is rendered off the main thread from a small thumbnail. */
@Composable
fun CropSheet(thumb: Bitmap?, initial: CropFrameSettings, onDismiss: () -> Unit, onApply: (CropFrameSettings) -> Unit) {
    var draft by remember { mutableStateOf(initial) }
    val latest by rememberUpdatedState(draft)
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(thumb, draft) {
        preview = thumb?.let { withContext(Dispatchers.Default) { MediaIo.applyCropAndFrame(it, draft) } }
    }
    AppSheet("切り抜き・余白枠", onDismiss, action = "適用" to { onApply(draft) }) {
        preview?.let { bitmap ->
            Box(
                Modifier.fillMaxWidth().height(220.dp).clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val cur = latest
                            draft = cur.copy(
                                cropZoom = (cur.cropZoom * zoom).coerceIn(1f, 3.5f),
                                cropCenterX = (cur.cropCenterX - pan.x / size.width.coerceAtLeast(1) * 0.45f).coerceIn(0f, 1f),
                                cropCenterY = (cur.cropCenterY - pan.y / size.height.coerceAtLeast(1) * 0.45f).coerceIn(0f, 1f),
                            )
                        }
                    },
                contentAlignment = Alignment.Center,
            ) { Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize().padding(12.dp), contentScale = ContentScale.Fit) }
        }
        if (thumb != null) {
            SectionCard("比率", trailing = {
                FilledTonalIconButton(
                    onClick = { draft = draft.copy(isLandscapeOrientation = !draft.isLandscapeOrientation) },
                    shapes = IconButtonDefaults.shapes(),
                ) {
                    Icon(Icons.Rounded.ScreenRotation, "縦横切替")
                }
            }) {
                CropAspectPreset.entries.chunked(3).forEach { row ->
                    SegmentedRow(
                        row,
                        draft.aspectPreset,
                        { draft = draft.copy(aspectPreset = it) },
                        { if (draft.isLandscapeOrientation) it.landscapeLabel else it.label },
                    )
                }
                if (draft.aspectPreset == CropAspectPreset.FREE) {
                    LabeledSlider(
                        "自由比率 (横/縦)",
                        draft.freeAspectRatio,
                        0.4f..2.5f,
                        { draft = draft.copy(freeAspectRatio = it) },
                        { String.format(Locale.US, "%.2f", it) },
                    )
                }
            }
        }
        FrameSection(draft) { draft = it }
    }
}

@Composable
private fun FrameSection(draft: CropFrameSettings, onChange: (CropFrameSettings) -> Unit) {
    SectionCard("余白フレーム") {
        LabeledSlider("余白幅", draft.frameMarginRatio, 0f..CropFrameSettings.MAX_MARGIN, { onChange(draft.copy(frameMarginRatio = it)) })
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("背景色", style = MaterialTheme.typography.bodyMedium)
            FRAME_COLORS.forEach { (argb, name) -> Swatch(argb, draft.frameColorArgb == argb, { onChange(draft.copy(frameColorArgb = argb)) }, name) }
        }
    }
}
