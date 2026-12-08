package jp.nico2525.sukashimap.ui.editor

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import jp.nico2525.sukashimap.data.UserPrefs
import jp.nico2525.sukashimap.model.Spot
import jp.nico2525.sukashimap.ui.EditorState
import jp.nico2525.sukashimap.ui.Media
import jp.nico2525.sukashimap.ui.SukashiViewModel
import jp.nico2525.sukashimap.ui.settings.SettingsSheet

enum class Sheet { INFO, STYLE, CROP, SETTINGS }

/** Info and style sheets, shared by the editor and the camera. */
@Composable
fun OverlaySheets(
    vm: SukashiViewModel,
    state: EditorState,
    prefs: UserPrefs,
    sheet: Sheet?,
    onClose: () -> Unit,
    styleMaxHeight: Dp = 460.dp,
    onStyleHeight: (Dp) -> Unit = {},
) {
    when (sheet) {
        Sheet.INFO -> InfoSheet(vm, state, prefs.history, onClose)
        Sheet.STYLE -> StyleSheet(
            style = state.style,
            presets = prefs.presets,
            eyedropperSource = (state.media as? Media.Photo)?.thumb,
            showRouteColor = state.info.leg !is Spot,
            onChange = { style -> vm.updateStyle { style } },
            onPreview = { vm.preview = it },
            onCommit = { vm.preview?.let { preview -> vm.updateStyle { preview } } },
            onReset = vm::resetLayout,
            onSavePreset = vm::savePreset,
            onDeletePreset = vm::deletePreset,
            onDismiss = onClose,
            maxHeight = styleMaxHeight,
            onHeight = onStyleHeight,
        )
        Sheet.CROP -> CropSheet((state.media as? Media.Photo)?.thumb, state.crop, onClose) {
            vm.applyCrop(it)
            onClose()
        }
        Sheet.SETTINGS -> SettingsSheet(vm, prefs, onClose)
        null -> Unit
    }
}

