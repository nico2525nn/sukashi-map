package jp.nico2525.sukashimap.ui.editor

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.photopicker.activity.PickVisualMedia
import androidx.photopicker.activity.PickVisualMediaRequest
import jp.nico2525.sukashimap.data.UserPrefs
import jp.nico2525.sukashimap.model.ExportFormat
import jp.nico2525.sukashimap.model.Spot
import jp.nico2525.sukashimap.model.summary
import jp.nico2525.sukashimap.ui.Busy
import jp.nico2525.sukashimap.ui.EditorState
import jp.nico2525.sukashimap.ui.Media
import jp.nico2525.sukashimap.ui.SukashiViewModel
import jp.nico2525.sukashimap.ui.settings.SettingsSheet

@Composable
fun EditorScreen(vm: SukashiViewModel, snackbar: SnackbarHostState, onOpenCamera: () -> Unit) {
    val state by vm.state.collectAsState()
    val prefs by vm.prefsState.collectAsState()
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    var styleHeight by remember { mutableStateOf(0.dp) }
    val screenHeight = LocalConfiguration.current.screenHeightDp
    val styleMax = (screenHeight * if (screenHeight < 480) 0.45f else 0.5f).dp
    val pickMedia = rememberMediaPicker(vm)
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        // Above the toolbar, so a message never covers the save button.
        snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = if (state.media == null) 0.dp else 104.dp)) },
        topBar = { EditorTopBar(vm, state, pickMedia, onOpenCamera, onSettings = { sheet = Sheet.SETTINGS }) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (state.media == null) {
                EmptyState(pickMedia, onOpenCamera, Modifier.align(Alignment.Center))
            } else {
                val inset by animateDpAsState(
                    if (sheet == Sheet.STYLE) (if (styleHeight > 0.dp) styleHeight else styleMax) + 56.dp else 96.dp,
                    label = "stageInset",
                )
                Column(Modifier.fillMaxSize().padding(bottom = inset), horizontalAlignment = Alignment.CenterHorizontally) {
                    RouteChip(state, onClick = { sheet = Sheet.INFO })
                    OverlayStage(vm, state, Modifier.weight(1f).fillMaxWidth())
                }
                Toolbar(vm, isVideo = state.media is Media.Video, onSheet = { sheet = it }, modifier = Modifier.align(Alignment.BottomCenter))
            }
            state.busy?.let { BusyOverlay(it, onCancel = vm::cancelExport) }
        }
    }
    OverlaySheets(vm, state, prefs, sheet, onClose = { sheet = null }, styleMax) { styleHeight = it }
}

/** Photo picker that keeps EXIF GPS: the SDK-ext picker flag, or ACCESS_MEDIA_LOCATION on API 29-32. */
@Composable
private fun rememberMediaPicker(vm: SukashiViewModel): () -> Unit {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri -> uri?.let { vm.openMedia(it) } }
    val launch = {
        picker.launch(PickVisualMediaRequest.Builder().setMediaType(PickVisualMedia.ImageAndVideo).setLocationMetadataAccessRequested(true).build())
    }
    var asked by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) vm.message("写真の位置情報が許可されていないため、撮影地は手動で設定できます")
        launch()
    }
    return {
        val legacy = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) != PackageManager.PERMISSION_GRANTED
        if (legacy && !asked) {
            asked = true
            permission.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
        } else {
            launch()
        }
    }
}

@Composable
private fun EditorTopBar(vm: SukashiViewModel, state: EditorState, onPick: () -> Unit, onCamera: () -> Unit, onSettings: () -> Unit) {
    CenterAlignedTopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
        navigationIcon = { if (state.media != null) BarButton(Icons.Rounded.PhotoLibrary, "別の写真・動画を選択", onPick) },
        title = { Text("Sukashi Map", style = MaterialTheme.typography.titleLargeEmphasized) },
        actions = {
            if (state.media != null) {
                BarButton(Icons.Rounded.PhotoCamera, "カメラ", onCamera)
                if (state.style.hasCustomLayout) BarButton(Icons.Rounded.RestartAlt, "位置・サイズをリセット", vm::resetLayout)
            }
            BarButton(Icons.Rounded.Settings, "設定", onSettings)
        },
    )
}

@Composable
private fun RouteChip(state: EditorState, onClick: () -> Unit) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        AssistChip(
            onClick = onClick,
            leadingIcon = { Icon(modeIcon(state.info.mode), null, Modifier.size(18.dp)) },
            label = { Text(state.info.leg.summary, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        )
        if (state.routing) {
            Spacer(Modifier.width(8.dp))
            LoadingIndicator(Modifier.size(22.dp))
        }
    }
}

@Composable
private fun BusyOverlay(busy: Busy, onCancel: () -> Unit) {
    // Once the screen turns off, Android freezes the app and a long export with it.
    Box(Modifier.keepScreenOn().fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(
                Modifier.padding(horizontal = 32.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                ContainedLoadingIndicator()
                val message = when (busy) {
                    Busy.Loading -> "読み込み中…"
                    Busy.SavingImage -> "画像を保存中…"
                    is Busy.SavingVideo -> "動画を書き出し中… ${busy.percent}%"
                }
                Text(message, style = MaterialTheme.typography.bodyMediumEmphasized)
                if (busy is Busy.SavingVideo && busy.percent < 100) TextButton(onCancel) { Text("キャンセル") }
            }
        }
    }
}

@Composable
private fun BarButton(icon: ImageVector, description: String, onClick: () -> Unit) =
    IconButton(onClick = onClick, shapes = IconButtonDefaults.shapes()) { Icon(icon, description) }

@Composable
private fun Toolbar(vm: SukashiViewModel, isVideo: Boolean, onSheet: (Sheet) -> Unit, modifier: Modifier = Modifier) {
    var menu by remember { mutableStateOf(false) }
    Box(modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
        HorizontalFloatingToolbar(
            expanded = true,
            colors = FloatingToolbarDefaults.standardFloatingToolbarColors(),
            floatingActionButton = { FloatingToolbarDefaults.VibrantFloatingActionButton(onClick = { vm.export() }) { Icon(Icons.Rounded.Download, "保存") } },
        ) {
            BarButton(Icons.Rounded.Route, "ルート・透かし情報") { onSheet(Sheet.INFO) }
            BarButton(Icons.Rounded.Palette, "スタイル") { onSheet(Sheet.STYLE) }
            BarButton(Icons.Rounded.Crop, "切り抜き・余白枠") { onSheet(Sheet.CROP) }
            Box {
                BarButton(Icons.Rounded.MoreVert, "保存メニュー") { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    val items = buildList {
                        if (isVideo) {
                            add("MP4（元解像度）で保存" to { vm.export() })
                        } else {
                            add("JPEGで保存" to { vm.export(ExportFormat.JPEG_95) })
                            add("PNG（無劣化）で保存" to { vm.export(ExportFormat.PNG_LOSSLESS) })
                        }
                        add("共有して保存" to { vm.export(share = true) })
                        add("透かしの位置・拡大率をリセット" to vm::resetLayout)
                    }
                    items.forEach { (label, action) ->
                        DropdownMenuItem(
                            text = { Text(label) },
                            leadingIcon = if (label.startsWith("共有")) ({ Icon(Icons.Rounded.Share, null) }) else null,
                            onClick = {
                                menu = false
                                action()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyState(onPick: () -> Unit, onCamera: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.padding(horizontal = 24.dp).widthIn(max = 380.dp).fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(horizontal = 28.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val badge = Modifier.size(64.dp).clip(MaterialShapes.SoftBurst.toShape()).background(MaterialTheme.colorScheme.primaryContainer)
            Box(badge, contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Map, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(30.dp))
            }
            Text("写真や動画を選択", style = MaterialTheme.typography.headlineSmallEmphasized)
            Text(
                "フライト・鉄道・移動ルートや撮影地の地図透かしを合成します",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Button(onClick = onPick, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Icon(Icons.Rounded.PhotoLibrary, null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("写真・動画を選ぶ", style = MaterialTheme.typography.labelLargeEmphasized)
            }
            FilledTonalButton(onClick = onCamera, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Icon(Icons.Rounded.PhotoCamera, null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("カメラで撮影する", style = MaterialTheme.typography.labelLargeEmphasized)
            }
        }
    }
}
