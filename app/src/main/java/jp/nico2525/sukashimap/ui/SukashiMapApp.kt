package jp.nico2525.sukashimap.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import jp.nico2525.sukashimap.model.ThemeMode
import jp.nico2525.sukashimap.ui.camera.CameraOverlayScreen
import jp.nico2525.sukashimap.ui.editor.EditorScreen

private enum class Screen { EDITOR, CAMERA }

@Composable
fun SukashiMapApp(vm: SukashiViewModel, sharedUri: Uri?, onSharedConsumed: () -> Unit) {
    var screen by rememberSaveable { mutableStateOf(Screen.EDITOR) }
    val snackbar = remember { SnackbarHostState() }
    val prefs by vm.prefsState.collectAsState()
    val context = LocalContext.current
    var pending by rememberSaveable { mutableStateOf<String?>(null) }

    fun open(uri: Uri) {
        vm.openMedia(uri) { screen = Screen.EDITOR }
        onSharedConsumed()
    }
    val mediaLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) vm.message("写真の位置情報が許可されていないため、撮影地は手動で設定できます")
        pending?.let { open(Uri.parse(it)) }
        pending = null
    }
    LaunchedEffect(sharedUri) {
        val uri = sharedUri ?: return@LaunchedEffect
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            open(uri)
        } else {
            pending = uri.toString()
            mediaLocation.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
        }
    }
    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }

    val dark = when (prefs.settings.themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    } || screen == Screen.CAMERA
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    BackHandler(enabled = screen == Screen.CAMERA) { screen = Screen.EDITOR }
    AnimatedContent(targetState = screen, label = "screen") { target ->
        when (target) {
            Screen.EDITOR -> EditorScreen(vm, snackbar, onOpenCamera = { screen = Screen.CAMERA })
            Screen.CAMERA -> CameraOverlayScreen(vm, onCaptured = { screen = Screen.EDITOR }, onBack = { screen = Screen.EDITOR })
        }
    }
}
