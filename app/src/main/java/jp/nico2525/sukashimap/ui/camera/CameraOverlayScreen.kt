package jp.nico2525.sukashimap.ui.camera

import android.Manifest
import android.content.pm.PackageManager
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import jp.nico2525.sukashimap.render.OverlayRenderer
import jp.nico2525.sukashimap.ui.SukashiViewModel
import jp.nico2525.sukashimap.ui.editor.OverlaySheets
import jp.nico2525.sukashimap.ui.editor.Sheet
import kotlinx.coroutines.delay
import java.io.File

@Composable
fun CameraOverlayScreen(vm: SukashiViewModel, onCaptured: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val state by vm.state.collectAsState()
    val prefs by vm.prefsState.collectAsState()
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted = it[Manifest.permission.CAMERA] == true }
    var backLens by remember { mutableStateOf(true) }
    var flash by remember { mutableStateOf(false) }
    var focus by remember { mutableStateOf<Offset?>(null) }
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var capturing by remember { mutableStateOf(false) }
    val latestCamera by rememberUpdatedState(camera)
    val capture = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build() }
    val preview = remember {
        PreviewView(context).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    LaunchedEffect(Unit) {
        if (!granted) permissions.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }
    // Binding goes through ProcessCameraProvider; unbinding on dispose stops a late bind from leaking the camera.
    DisposableEffect(granted, backLens, flash) {
        var active = true
        capture.flashMode = if (flash) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
        val future = ProcessCameraProvider.getInstance(context)
        if (granted) {
            future.addListener({
                if (!active) return@addListener
                runCatching {
                    val provider = future.get()
                    provider.unbindAll()
                    val selector = if (backLens) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                    camera = provider.bindToLifecycle(lifecycle, selector, Preview.Builder().build().also { it.surfaceProvider = preview.surfaceProvider }, capture)
                }.onFailure { vm.message("カメラ起動エラー: ${it.localizedMessage.orEmpty()}") }
            }, ContextCompat.getMainExecutor(context))
        }
        onDispose {
            active = false
            future.addListener({ runCatching { future.get().unbindAll() } }, ContextCompat.getMainExecutor(context))
        }
    }
    LaunchedEffect(focus) {
        if (focus != null) {
            delay(900)
            focus = null
        }
    }
    val takePhoto = {
        if (granted && !capturing) {
            capturing = true
            val file = File(File(context.cacheDir, "captures").apply { mkdirs() }, "camera_${System.currentTimeMillis()}.jpg")
            capture.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(), ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    capturing = false
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                    vm.openMedia(uri, fromCamera = true, onReady = onCaptured)
                }

                override fun onError(exception: ImageCaptureException) {
                    capturing = false
                    vm.message("撮影エラー: ${exception.localizedMessage}")
                }
            })
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (granted) {
            AndroidView(
                factory = { preview },
                modifier = Modifier.fillMaxSize()
                    .pointerInput(Unit) {
                        detectTransformGestures { _, _, zoom, _ ->
                            val cam = latestCamera ?: return@detectTransformGestures
                            val z = cam.cameraInfo.zoomState.value ?: return@detectTransformGestures
                            cam.cameraControl.setZoomRatio((z.zoomRatio * zoom).coerceIn(z.minZoomRatio, z.maxZoomRatio))
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures { offset ->
                            focus = offset
                            latestCamera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(preview.meteringPointFactory.createPoint(offset.x, offset.y)).build())
                        }
                    },
            )
            Canvas(Modifier.fillMaxSize()) {
                drawIntoCanvas { OverlayRenderer.render(context, it.nativeCanvas, size.width, size.height, state.info, state.style, state.slice) }
                focus?.let { drawCircle(Color.White, 30.dp.toPx(), it, style = Stroke(2.dp.toPx())) }
            }
        } else {
            Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Icon(Icons.Rounded.PhotoCamera, null, tint = Color.White, modifier = Modifier.size(48.dp))
                Text("カメラの権限が必要です", style = MaterialTheme.typography.titleMediumEmphasized, color = Color.White)
                Button(onClick = { permissions.launch(arrayOf(Manifest.permission.CAMERA)) }, shapes = ButtonDefaults.shapes()) { Text("権限を許可") }
            }
        }
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            TonalButton(Icons.AutoMirrored.Rounded.ArrowBack, "戻る", onBack)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TonalButton(if (flash) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff, "フラッシュ切替") { flash = !flash }
                TonalButton(Icons.Rounded.Cameraswitch, "カメラ切替") { backLens = !backLens }
            }
        }
        Box(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 24.dp)) {
            HorizontalFloatingToolbar(
                expanded = true,
                colors = FloatingToolbarDefaults.standardFloatingToolbarColors(),
                floatingActionButton = { FloatingToolbarDefaults.VibrantFloatingActionButton(onClick = takePhoto) { Icon(Icons.Rounded.PhotoCamera, "撮影") } },
            ) {
                IconButton(onClick = { sheet = Sheet.INFO }, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.Route, "ルート情報") }
                IconButton(onClick = { sheet = Sheet.STYLE }, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.Palette, "スタイル") }
            }
        }
    }
    OverlaySheets(vm, state, prefs, sheet, onClose = { sheet = null })
}

@Composable
private fun TonalButton(icon: ImageVector, description: String, onClick: () -> Unit) =
    FilledTonalIconButton(onClick = onClick, shapes = IconButtonDefaults.shapes()) { Icon(icon, description) }
