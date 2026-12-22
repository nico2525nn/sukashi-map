package jp.nico2525.sukashimap.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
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

/** Android 13+ ignores a request for the location alone; it has to come with the photo permissions it belongs to. */
private val LOCATION_PERMISSIONS = buildList {
    add(Manifest.permission.ACCESS_MEDIA_LOCATION)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(Manifest.permission.READ_MEDIA_IMAGES)
        add(Manifest.permission.READ_MEDIA_VIDEO)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
}.toTypedArray()

private val IMAGES_AND_VIDEOS = arrayOf("image/*", "video/*")

@Composable
fun SukashiMapApp(vm: SukashiViewModel, sharedUri: Uri?, onShareConsume: () -> Unit) {
    var screen by rememberSaveable { mutableStateOf(Screen.EDITOR) }
    val snackbar = remember { SnackbarHostState() }
    val prefs by vm.prefsState.collectAsState()

    fun open(uri: Uri) {
        vm.openMedia(uri) { screen = Screen.EDITOR }
        onShareConsume()
    }
    val access = rememberMediaAccess(vm, onOpen = ::open)
    LaunchedEffect(sharedUri) { sharedUri?.let(access.open) }
    LaunchedEffect(Unit) {
        vm.messages.collect { (text, action) ->
            val duration = if (action == null) SnackbarDuration.Short else SnackbarDuration.Long
            val result = snackbar.showSnackbar(text, action?.label, duration = duration)
            if (action == MessageAction.PICK_WITH_LOCATION && result == SnackbarResult.ActionPerformed) access.pick()
        }
    }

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
            Screen.CAMERA -> CameraOverlayScreen(vm, onCapture = { screen = Screen.EDITOR }, onBack = { screen = Screen.EDITOR })
        }
    }
}

/** Media from outside the photo picker, whose capture location needs a permission: [open] a given one or [pick] a file. */
private class MediaAccess(val open: (Uri) -> Unit, val pick: () -> Unit)

@Composable
private fun rememberMediaAccess(vm: SukashiViewModel, onOpen: (Uri) -> Unit): MediaAccess {
    val context = LocalContext.current
    // The media to open once the permission dialog is answered; null when a file is to be picked instead.
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(onOpen) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        val granted = answers[Manifest.permission.ACCESS_MEDIA_LOCATION] == true
        if (!granted) vm.message("写真の位置情報が許可されていないため、撮影地は手動で設定できます")
        val uri = pending
        pending = null
        if (uri != null) onOpen(Uri.parse(uri)) else if (granted) documents.launch(IMAGES_AND_VIDEOS)
    }
    fun withPermission(uri: Uri?, proceed: () -> Unit) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            proceed()
        } else {
            pending = uri?.toString()
            permission.launch(LOCATION_PERMISSIONS)
        }
    }
    return MediaAccess(
        open = { uri -> withPermission(uri) { onOpen(uri) } },
        pick = { withPermission(null) { documents.launch(IMAGES_AND_VIDEOS) } },
    )
}
