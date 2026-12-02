package life.cerebro.android.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors

private enum class ScanState { STARTING, RUNNING, DENIED, UNAVAILABLE }

/**
 * The camera viewfinder plus its permission / no-camera states. CameraX + ML Kit's bundled barcode model
 * (no Play Services needed to scan). [active] pauses delivery while a confirm sheet is up.
 */
@Composable
fun ScannerCard(active: Boolean, onCode: (String) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val hasCamera = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var asked by remember { mutableStateOf(false) }
    var state by remember { mutableStateOf(if (!hasCamera) ScanState.UNAVAILABLE else ScanState.STARTING) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        asked = true
        if (!ok) state = ScanState.DENIED
    }
    LaunchedEffect(hasCamera) {
        if (hasCamera && !granted && !asked) launcher.launch(Manifest.permission.CAMERA)
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(Tokens.shapeLarge)
            .background(Color.Black)
            .border(1.dp, Tokens.border, Tokens.shapeLarge)
            .testTag("pair.scanner"),
    ) {
        if (hasCamera && granted) {
            CameraPreview(active = active, onCode = onCode, onState = { state = it })
        }
        when {
            !hasCamera -> Placeholder("No camera available", "Enter the server address manually instead.")
            !granted && asked -> Placeholder("Camera access is off", "Allow camera access to scan the pairing code.") {
                TextButton(onClick = {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                }) { Text("Open Settings", style = Type.footnote.copy(fontWeight = FontWeight.SemiBold), color = Tokens.accent) }
            }
            state == ScanState.UNAVAILABLE -> Placeholder("Camera unavailable", "Another app may be using it. Enter the address manually instead.")
            state == ScanState.RUNNING -> ViewfinderFrame(Modifier.fillMaxSize().padding(48.dp))
            else -> CircularProgressIndicator(Modifier.size(24.dp), color = Tokens.textSecondary, strokeWidth = 2.dp)
        }
    }
}

@Composable
private fun Placeholder(title: String, message: String, action: @Composable () -> Unit = {}) {
    Column(
        Modifier.fillMaxSize().background(Tokens.surface).padding(Tokens.s6),
        verticalArrangement = Arrangement.spacedBy(Tokens.s2, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = Type.footnote.copy(fontWeight = FontWeight.SemiBold), color = Tokens.text)
        Text(message, style = Type.footnote, color = Tokens.textSecondary, textAlign = TextAlign.Center)
        action()
    }
}

/** Four corner brackets marking where the QR code should sit. */
@Composable
private fun ViewfinderFrame(modifier: Modifier) {
    Canvas(modifier) {
        val s = minOf(size.width, size.height)
        val arm = s * 0.16f
        val ox = (size.width - s) / 2
        val oy = (size.height - s) / 2
        val path = Path()
        listOf(Triple(0f, 0f, 1f to 1f), Triple(s, 0f, -1f to 1f), Triple(0f, s, 1f to -1f), Triple(s, s, -1f to -1f)).forEach { (x, y, d) ->
            path.moveTo(ox + x, oy + y + d.second * arm)
            path.lineTo(ox + x, oy + y)
            path.lineTo(ox + x + d.first * arm, oy + y)
        }
        drawPath(path, Color.White.copy(alpha = 0.9f), style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@OptIn(ExperimentalGetImage::class)
@Composable
private fun CameraPreview(active: Boolean, onCode: (String) -> Unit, onState: (ScanState) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentActive by rememberUpdatedState(active)
    val currentOnCode by rememberUpdatedState(onCode)
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val scanner: BarcodeScanner = remember {
        BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build())
    }
    val executor = remember { Executors.newSingleThreadExecutor() }
    // The same code is reported once until the camera sees something else, so a rejected code doesn't loop.
    var lastValue by remember { mutableStateOf<String?>(null) }

    DisposableEffect(lifecycleOwner) {
        val future = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        future.addListener({
            try {
                provider = future.get()
                val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
                val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                analysis.setAnalyzer(executor) { proxy ->
                    val media = proxy.image
                    if (media == null || !currentActive) {
                        proxy.close()
                        return@setAnalyzer
                    }
                    scanner.process(InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees))
                        .addOnSuccessListener { codes ->
                            val value = codes.firstNotNullOfOrNull { it.rawValue }
                            if (value != null && value != lastValue && currentActive) {
                                lastValue = value
                                currentOnCode(value)
                            } else if (value == null) {
                                lastValue = null
                            }
                        }
                        .addOnCompleteListener { proxy.close() }
                }
                provider?.unbindAll()
                // Tablets without a back camera scan with the front one.
                val selector = if (provider?.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) == true) CameraSelector.DEFAULT_BACK_CAMERA
                else CameraSelector.DEFAULT_FRONT_CAMERA
                provider?.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
                onState(ScanState.RUNNING)
            } catch (e: Exception) {
                onState(ScanState.UNAVAILABLE)
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            provider?.unbindAll()
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            scanner.close()
            executor.shutdown()
        }
    }
    AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
}
