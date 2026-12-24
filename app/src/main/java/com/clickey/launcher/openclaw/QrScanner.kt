package com.clickey.launcher.openclaw

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.clickey.launcher.R
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

fun createSetupBarcodeScanner(): BarcodeScanner =
    BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
    )

fun decodeQrFromUri(context: android.content.Context, uri: Uri): String? = runCatching {
    val scanner = createSetupBarcodeScanner()
    try {
        val image = InputImage.fromFilePath(context, uri)
        val barcodes = Tasks.await(scanner.process(image), 15, TimeUnit.SECONDS)
        barcodes.firstNotNullOfOrNull { it.rawValue?.trim()?.takeIf { v -> v.isNotEmpty() } }
    } finally {
        runCatching { scanner.close() }
    }
}.getOrNull()

@OptIn(ExperimentalGetImage::class)
@Composable
fun QrScannerOverlay(
    onDismiss: () -> Unit,
    onScanned: (String) -> Unit,
    title: String = stringResource(R.string.core_qr_pair_title)
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val hintText = stringResource(R.string.core_qr_hint)
    val permissionDeniedText = stringResource(R.string.core_qr_permission_denied)
    val notFoundText = stringResource(R.string.core_qr_not_found)
    val noCameraText = stringResource(R.string.core_qr_no_camera)
    val cameraFailedTemplate = stringResource(R.string.core_qr_camera_failed)
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    var status by remember { mutableStateOf(hintText) }
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val scanner = remember { createSetupBarcodeScanner() }
    val scanActive = remember { AtomicBoolean(true) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasPermission = granted
        if (!granted) status = permissionDeniedText
    }
    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            val text = decodeQrFromUri(context, uri)
            if (text != null) onScanned(text) else status = notFoundText
        }
    }

    LaunchedEffect(Unit) {
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    DisposableEffect(context, lifecycleOwner, scanner, previewView, hasPermission) {
        if (!hasPermission) {
            onDispose { }
        } else {
            scanActive.set(true)
            val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
            var cameraProvider: ProcessCameraProvider? = null
            var analysis: ImageAnalysis? = null
            var disposed = false
            val listener = Runnable {
                if (disposed) return@Runnable
                runCatching {
                    val provider = cameraProviderFuture.get()
                    cameraProvider = provider
                    val selector = when {
                        provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
                        provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> CameraSelector.DEFAULT_FRONT_CAMERA
                        else -> null
                    } ?: run {
                        status = noCameraText
                        return@Runnable
                    }
                    val preview = Preview.Builder().build().also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }
                    val analysisUseCase = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    analysis = analysisUseCase
                    analysisUseCase.setAnalyzer(analysisExecutor) { imageProxy: ImageProxy ->
                        if (!scanActive.get()) {
                            imageProxy.close()
                            return@setAnalyzer
                        }
                        val mediaImage = imageProxy.image
                        if (mediaImage == null) {
                            imageProxy.close()
                            return@setAnalyzer
                        }
                        val inputImage = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
                        scanner.process(inputImage)
                            .addOnSuccessListener { barcodes ->
                                if (scanActive.get()) {
                                    val value = barcodes.firstNotNullOfOrNull { it.rawValue?.trim()?.takeIf { v -> v.isNotEmpty() } }
                                    if (value != null) {
                                        scanActive.set(false)
                                        onScanned(value)
                                    }
                                }
                            }
                            .addOnFailureListener {
                                // 忽略单帧失败，继续分析下一帧
                            }
                            .addOnCompleteListener { imageProxy.close() }
                    }
                    provider.unbindAll()
                    provider.bindToLifecycle(lifecycleOwner, selector, preview, analysisUseCase)
                }.onFailure {
                    status = cameraFailedTemplate.format(it.message)
                }
            }
            cameraProviderFuture.addListener(listener, ContextCompat.getMainExecutor(context))
            onDispose {
                disposed = true
                scanActive.set(false)
                runCatching { cameraProvider?.unbindAll() }
                runCatching { analysis?.clearAnalyzer() }
                runCatching { scanner.close() }
                analysisExecutor.shutdownNow()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .systemBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                stringResource(R.string.core_back),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 14.sp,
                modifier = Modifier.clickable(onClick = onDismiss).padding(vertical = 4.dp)
            )
            Spacer(Modifier.padding(horizontal = 8.dp))
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1
            )
        }
        Spacer(Modifier.height(6.dp))
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            val side = minOf(maxWidth, maxHeight)
            Box(
                modifier = Modifier
                    .size(side)
                    .background(MaterialTheme.colorScheme.surface),
                contentAlignment = Alignment.Center
            ) {
                if (hasPermission) {
                    AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(side * 0.14f)
                            .border(1.dp, Color.White)
                    )
                } else {
                    Text(
                        stringResource(R.string.core_qr_permission_required),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            status,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 2
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            com.clickey.launcher.ui.MinimalButton(
                stringResource(R.string.core_choose_from_gallery),
                { galleryLauncher.launch("image/*") },
                outlined = true,
                modifier = Modifier.weight(1f)
            )
            if (!hasPermission) {
                com.clickey.launcher.ui.MinimalButton(
                    stringResource(R.string.core_grant_camera),
                    { permissionLauncher.launch(Manifest.permission.CAMERA) },
                    modifier = Modifier.weight(1f)
                )
            } else {
                com.clickey.launcher.ui.MinimalButton(
                    stringResource(R.string.core_cancel),
                    onDismiss,
                    outlined = true,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}
