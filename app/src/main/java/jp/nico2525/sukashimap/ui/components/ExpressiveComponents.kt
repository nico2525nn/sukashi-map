package jp.nico2525.sukashimap.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Colorize
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.FilledTonalToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import jp.nico2525.sukashimap.model.COLOR_SWATCHES
import java.util.Locale

/** Bottom sheet with the app's surface colour, a title row with an optional action, and scrolling content. */
@Composable
fun AppSheet(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    action: Pair<String, () -> Unit>? = null,
    scrim: Color? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = scrim == null),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        scrimColor = scrim ?: androidx.compose.material3.BottomSheetDefaults.ScrimColor,
    ) {
        Column(modifier.fillMaxWidth().navigationBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(title, style = MaterialTheme.typography.headlineSmallEmphasized)
                action?.let { (label, onClick) -> TextButton(onClick = onClick, shapes = ButtonDefaults.shapes()) { Text(label) } }
            }
            Column(
                Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                content()
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

/** Material 3 Expressive connected button group acting as a single-choice segmented control. */
@Composable
fun <T> SegmentedRow(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
    icon: ((T) -> ImageVector)? = null,
    description: String? = null,
) {
    val compact = options.size >= 4
    ButtonGroup(
        overflowIndicator = {},
        modifier = Modifier.fillMaxWidth().selectableGroup().semantics { description?.let { contentDescription = it } },
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        options.forEachIndexed { index, item ->
            customItem(
                buttonGroupContent = {
                    val interaction = remember(index) { MutableInteractionSource() }
                    FilledTonalToggleButton(
                        checked = item == selected,
                        onCheckedChange = { onSelect(item) },
                        shapes = when (index) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        },
                        interactionSource = interaction,
                        contentPadding = PaddingValues(horizontal = if (compact) 6.dp else 10.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f).animateWidth(interaction),
                    ) {
                        icon?.let {
                            Icon(it(item), contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                        }
                        val typography = MaterialTheme.typography
                        Text(
                            label(item),
                            style = if (compact) typography.labelMediumEmphasized else typography.labelLargeEmphasized,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                menuContent = {},
            )
        }
    }
}

@Composable
fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
    valueText: (Float) -> String = { String.format(Locale.US, "%.0f%%", it * 100f) },
    onCommit: (() -> Unit)? = null,
) {
    // The dragged value lives here, so a slide recomposes this row only, not the whole sheet.
    var local by remember(value) { mutableFloatStateOf(value) }
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(valueText(local), style = MaterialTheme.typography.labelLargeEmphasized)
        }
        Slider(
            value = local.coerceIn(range),
            onValueChange = {
                local = it
                onChange(it)
            },
            valueRange = range,
            onValueChangeFinished = onCommit,
        )
    }
}

@Composable
fun SectionCard(title: String, trailing: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(title, style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
            trailing?.invoke()
        }
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}

@Composable
fun SwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, subtitle: String? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMediumEmphasized)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
fun Swatch(argb: Int, selected: Boolean, onClick: () -> Unit, description: String? = null) {
    val ring by animateDpAsState(if (selected) 2.5.dp else 1.dp, label = "swatchRing")
    val ringColor by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        label = "swatchColor",
    )
    val fill = Color(argb)
    Box(
        Modifier.size(48.dp).clip(CircleShape).selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(36.dp).clip(CircleShape).background(fill).border(ring, ringColor, CircleShape), contentAlignment = Alignment.Center) {
            if (selected) {
                Icon(Icons.Rounded.Check, description, tint = if (fill.luminance() > 0.55f) Color.Black else Color.White, modifier = Modifier.size(18.dp))
            }
        }
    }
}

private fun hex(argb: Int) = String.format(Locale.US, "#%06X", 0xFFFFFF and argb)

@Composable
fun ColorSwatchRow(label: String, selected: Int, onSelect: (Int) -> Unit, eyedropperSource: Bitmap? = null) {
    var dialog by remember { mutableStateOf<ColorDialog?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMediumEmphasized)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (eyedropperSource != null) {
                    AssistChip(
                        onClick = { dialog = ColorDialog.EYEDROPPER },
                        label = { Text("スポイト") },
                        leadingIcon = { Icon(Icons.Rounded.Colorize, null, Modifier.size(16.dp)) },
                    )
                }
                AssistChip(
                    onClick = { dialog = ColorDialog.CUSTOM },
                    label = { Text("カスタム") },
                    leadingIcon = { Icon(Icons.Rounded.Palette, null, Modifier.size(16.dp)) },
                )
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val swatches = if (selected in COLOR_SWATCHES) COLOR_SWATCHES else COLOR_SWATCHES + selected
            swatches.forEach { argb -> Swatch(argb, argb == selected, onClick = { onSelect(argb) }, description = hex(argb)) }
        }
        val pick = { argb: Int ->
            onSelect(argb)
            dialog = null
        }
        when (dialog) {
            ColorDialog.CUSTOM -> CustomColorDialog(selected, onDismiss = { dialog = null }, onPick = pick)
            ColorDialog.EYEDROPPER -> eyedropperSource?.let { EyedropperDialog(it, onDismiss = { dialog = null }, onPick = pick) }
            null -> Unit
        }
    }
}

private enum class ColorDialog { CUSTOM, EYEDROPPER }

@Composable
private fun PickDialog(title: String, onDismiss: () -> Unit, onConfirm: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp), content = content) },
        confirmButton = { TextButton(onClick = onConfirm, shapes = ButtonDefaults.shapes()) { Text("適用") } },
        dismissButton = { TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text("キャンセル") } },
    )
}

@Composable
private fun CustomColorDialog(initial: Int, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    val hsv = remember(initial) { FloatArray(3).also { android.graphics.Color.colorToHSV(initial, it) } }
    var hue by remember { mutableFloatStateOf(hsv[0]) }
    var sat by remember { mutableFloatStateOf(hsv[1]) }
    var value by remember { mutableFloatStateOf(hsv[2]) }
    val argb = android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, value))
    var hexInput by remember(argb) { mutableStateOf(hex(argb)) }
    PickDialog("カスタムカラー", onDismiss, onConfirm = { onPick(argb) }) {
        Box(Modifier.fillMaxWidth().height(48.dp).clip(MaterialTheme.shapes.medium).background(Color(argb)))
        LabeledSlider("色相", hue, 0f..360f, { hue = it }, valueText = { "%.0f°".format(it) })
        LabeledSlider("彩度", sat, 0f..1f, { sat = it })
        LabeledSlider("明度", value, 0f..1f, { value = it })
        OutlinedTextField(
            value = hexInput,
            onValueChange = { text ->
                hexInput = text
                text.trim().removePrefix("#").takeIf { it.length == 6 }?.toIntOrNull(16)?.let { rgb ->
                    val f = FloatArray(3).also { android.graphics.Color.colorToHSV(0xFF000000.toInt() or rgb, it) }
                    hue = f[0]
                    sat = f[1]
                    value = f[2]
                }
            },
            label = { Text("HEX (#RRGGBB)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun EyedropperDialog(bitmap: Bitmap, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    var tap by remember { mutableStateOf(Offset(0.5f, 0.5f)) }
    val sampled = remember(bitmap, tap) {
        bitmap.getPixel((tap.x * (bitmap.width - 1)).toInt(), (tap.y * (bitmap.height - 1)).toInt()) or 0xFF000000.toInt()
    }
    PickDialog("写真から色を抽出", onDismiss, onConfirm = { onPick(sampled) }) {
        Box(
            Modifier.fillMaxWidth().height(220.dp).clip(MaterialTheme.shapes.medium).pointerInput(Unit) {
                detectTapGestures { tap = Offset((it.x / size.width).coerceIn(0f, 1f), (it.y / size.height).coerceIn(0f, 1f)) }
            },
        ) {
            Image(bitmap.asImageBitmap(), null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
            Canvas(Modifier.fillMaxSize()) {
                val center = Offset(tap.x * size.width, tap.y * size.height)
                drawCircle(Color.White, 14.dp.toPx(), center, style = Stroke(3.dp.toPx()))
                drawCircle(Color(sampled), 10.dp.toPx(), center)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(32.dp).clip(CircleShape).background(Color(sampled)))
            Text(hex(sampled), style = MaterialTheme.typography.bodyMediumEmphasized)
        }
    }
}
