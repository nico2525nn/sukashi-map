package jp.nico2525.sukashimap.ui.editor

import android.graphics.Bitmap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import jp.nico2525.sukashimap.model.Corner
import jp.nico2525.sukashimap.model.MAX_SCALE
import jp.nico2525.sukashimap.model.MAX_ZOOM
import jp.nico2525.sukashimap.model.MIN_SCALE
import jp.nico2525.sukashimap.model.MIN_ZOOM
import jp.nico2525.sukashimap.model.OverlayFont
import jp.nico2525.sukashimap.model.OverlayStyle
import jp.nico2525.sukashimap.model.Placement
import jp.nico2525.sukashimap.model.StylePreset
import jp.nico2525.sukashimap.model.Target
import jp.nico2525.sukashimap.model.TextRole
import jp.nico2525.sukashimap.ui.components.AppSheet
import jp.nico2525.sukashimap.ui.components.ColorSwatchRow
import jp.nico2525.sukashimap.ui.components.LabeledSlider
import jp.nico2525.sukashimap.ui.components.SectionCard
import jp.nico2525.sukashimap.ui.components.SwitchRow
import java.util.Locale

private enum class StyleTab(val label: String) { COLOR("カラー"), FONT("フォント"), SIZE("サイズ"), PRESET("プリセット") }

/** Corner pickers for both overlays (choosing a corner drops a free drag position) and the map toggle. */
@Composable
fun PlacementControls(style: OverlayStyle, onChange: (OverlayStyle) -> Unit) {
    Target.entries.forEach { target ->
        Text("${target.label}の基準位置", style = MaterialTheme.typography.bodyMediumEmphasized)
        jp.nico2525.sukashimap.ui.components.SegmentedRow(
            Corner.entries, style.placement(target).corner,
            { onChange(style.with(target, style.placement(target).copy(corner = it, free = null))) }, { it.label },
            description = "${target.label}の基準位置",
        )
    }
    SwitchRow("地図透かしを表示", style.showMap, { onChange(style.copy(showMap = it)) })
}

@Composable
fun StyleSheet(
    style: OverlayStyle,
    presets: List<StylePreset>,
    eyedropperSource: Bitmap?,
    showRouteColor: Boolean,
    onChange: (OverlayStyle) -> Unit,
    onReset: () -> Unit,
    onSavePreset: (String) -> Unit,
    onDeletePreset: (String) -> Unit,
    onDismiss: () -> Unit,
    maxHeight: Dp,
    onHeight: (Dp) -> Unit,
) {
    var tab by remember { mutableStateOf(StyleTab.COLOR) }
    var naming by remember { mutableStateOf<String?>(null) }
    val density = LocalDensity.current
    AppSheet(
        "スタイル", onDismiss, action = "閉じる" to onDismiss, scrim = Color.Transparent,
        modifier = Modifier.heightIn(max = maxHeight).onSizeChanged { onHeight(with(density) { it.height.toDp() }) },
    ) {
        SecondaryTabRow(selectedTabIndex = tab.ordinal, containerColor = Color.Transparent) {
            StyleTab.entries.forEach { Tab(selected = tab == it, onClick = { tab = it }, text = { Text(it.label) }) }
        }
        when (tab) {
            StyleTab.COLOR -> {
                SectionCard("テキスト") { ColorSwatchRow("文字色", style.textColor, { onChange(style.copy(textColor = it)) }, eyedropperSource) }
                SectionCard("地図") {
                    SwitchRow("地図を表示", style.showMap, { onChange(style.copy(showMap = it)) })
                    if (style.showMap && showRouteColor) ColorSwatchRow("ルート線", style.routeColor, { onChange(style.copy(routeColor = it)) }, eyedropperSource)
                    if (style.showMap) ColorSwatchRow("海岸線・境界線", style.borderColor, { onChange(style.copy(borderColor = it)) }, eyedropperSource)
                }
            }
            StyleTab.FONT -> SectionCard("フォント") {
                OverlayFont.entries.forEach { font ->
                    val sample = if (font == OverlayFont.JP_SANS || font == OverlayFont.JP_SERIF) "日本語の透かし · 京都駅 · 2026/05/25" else "NH 1731 · KIX → OKA · 2026/05/25"
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        leadingContent = { RadioButton(selected = style.font == font, onClick = { onChange(style.copy(font = font)) }) },
                        supportingContent = { Text(sample, fontFamily = font.composeFamily, style = MaterialTheme.typography.bodySmall) },
                        modifier = Modifier.clip(MaterialTheme.shapes.medium).clickable { onChange(style.copy(font = font)) },
                    ) { Text(font.displayName, fontFamily = font.composeFamily, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium) }
                }
            }
            StyleTab.SIZE -> SectionCard("サイズ（%）・配置") {
                PlacementControls(style, onChange)
                val scale = MIN_SCALE..MAX_SCALE
                fun Placement.scaled(v: Float) = copy(scale = v)
                LabeledSlider("文字全体", style.text.scale, scale, { onChange(style.copy(text = style.text.scaled(it))) })
                TextRole.entries.forEach { role ->
                    LabeledSlider(role.label, style.size(role), scale, { onChange(style.copy(sizes = style.sizes + (role to it))) })
                }
                LabeledSlider("地図", style.map.scale, scale, { onChange(style.copy(map = style.map.scaled(it))) })
                LabeledSlider("地図内部ズーム", style.zoom, MIN_ZOOM..MAX_ZOOM, { onChange(style.copy(zoom = it)) }, { String.format(Locale.US, "%.2f×", it) })
                OutlinedButton(onClick = onReset, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.RestartAlt, null)
                    Text("位置・拡大率をリセット")
                }
            }
            StyleTab.PRESET -> SectionCard(
                "保存済みプリセット",
                trailing = {
                    FilledTonalButton(onClick = { naming = "" }, shapes = ButtonDefaults.shapes()) {
                        Icon(Icons.Rounded.Add, null)
                        Text("現在のスタイルを保存")
                    }
                },
            ) {
                presets.forEach { preset ->
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        supportingContent = { Text(preset.style.font.displayName) },
                        trailingContent = if (preset.isCustom) {
                            { IconButton(onClick = { onDeletePreset(preset.id) }, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.DeleteOutline, "削除") } }
                        } else {
                            null
                        },
                        modifier = Modifier.clip(MaterialTheme.shapes.medium).clickable { onChange(preset.style) },
                    ) { Text(preset.name, style = MaterialTheme.typography.bodyLargeEmphasized) }
                }
            }
        }
    }
    naming?.let { name ->
        AlertDialog(
            onDismissRequest = { naming = null },
            title = { Text("プリセットを保存") },
            text = { OutlinedTextField(name, { naming = it }, Modifier.fillMaxWidth(), label = { Text("名前") }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    onSavePreset(name)
                    naming = null
                }, shapes = ButtonDefaults.shapes()) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { naming = null }, shapes = ButtonDefaults.shapes()) { Text("キャンセル") } },
        )
    }
}
