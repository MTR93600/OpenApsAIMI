package app.aaps.plugins.source.compose

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as composeStringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.graphics.scale
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.stringResource
import app.aaps.plugins.source.SourceStrings
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.round
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_QR_IMAGE_DIMENSION = 1600

@Composable
fun AnytimeQrScannerView(
    onScanned: (String) -> Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentOnScanned by rememberUpdatedState(onScanned)
    val done = remember { AtomicBoolean(false) }
    var photoError by remember { mutableStateOf<String?>(null) }
    var decodingPhoto by remember { mutableStateOf(false) }

    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    var refused by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { allowed ->
        granted = allowed
        refused = !allowed
    }

    fun handlePhotoUri(uri: Uri?) {
        if (uri == null) return
        photoError = null
        decodingPhoto = true
        scope.launch {
            val decodedText = withContext(Dispatchers.Default) {
                decodeQrFromImageUri(context, uri)
            }
            decodingPhoto = false
            if (!decodedText.isNullOrBlank()) {
                if (!done.get() && currentOnScanned(decodedText)) {
                    done.set(true)
                }
            } else {
                photoError = "Não foi possível ler o QR code na foto selecionada."
            }
        }
    }

    val pickVisualMediaLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri -> handlePhotoUri(uri) }

    val getContentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri -> handlePhotoUri(uri) }

    fun launchGalleryPicker() {
        photoError = null
        runCatching {
            pickVisualMediaLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }.onFailure {
            getContentLauncher.launch("image/*")
        }
    }

    LaunchedEffect(Unit) {
        done.set(false)
        if (!granted) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (granted) {
            AnytimeCameraPreview(
                onScanned = { raw ->
                    if (!done.get() && currentOnScanned(raw)) {
                        done.set(true)
                        true
                    } else {
                        false
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(AapsSpacing.xxLarge),
                contentAlignment = Alignment.Center,
            ) {
                if (refused) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(AapsSpacing.large),
                    ) {
                        Text(
                            text = stringResource(SourceStrings.dexcom_oneplus_applicator_scan_camera_refused),
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                        )
                        Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                            Text(stringResource(SourceStrings.dexcom_oneplus_applicator_scan_retry))
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(AapsSpacing.large),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(AapsSpacing.medium),
        ) {
            if (decodingPhoto) {
                Text(
                    text = "Lendo foto...",
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else if (photoError != null) {
                Text(
                    text = photoError.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(AapsSpacing.medium)) {
                OutlinedButton(
                    onClick = ::launchGalleryPicker,
                    enabled = !decodingPhoto,
                ) {
                    Text("Foto / Galeria")
                }
                Button(
                    onClick = onClose,
                    enabled = !decodingPhoto,
                ) {
                    Text(composeStringResource(android.R.string.cancel))
                }
            }
        }
    }
}

@Composable
private fun AnytimeCameraPreview(
    onScanned: (String) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnScanned by rememberUpdatedState(onScanned)
    val analysisExecutor: ExecutorService = remember { Executors.newSingleThreadExecutor() }
    val done = remember { AtomicBoolean(false) }
    var cameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    LaunchedEffect(Unit) {
        done.set(false)
    }

    DisposableEffect(Unit) {
        onDispose {
            cameraProvider?.unbindAll()
            analysisExecutor.shutdown()
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { viewContext ->
            val previewView = PreviewView(viewContext).apply {
                scaleType = PreviewView.ScaleType.FILL_CENTER
            }
            val mainExecutor = ContextCompat.getMainExecutor(viewContext)
            val providerFuture = ProcessCameraProvider.getInstance(viewContext)
            providerFuture.addListener({
                                           val provider = providerFuture.get()
                                           cameraProvider = provider
                                           val preview = Preview.Builder().build().also {
                                               it.surfaceProvider = previewView.surfaceProvider
                                           }
                                           val analysis = ImageAnalysis.Builder()
                                               .setResolutionSelector(
                                                   ResolutionSelector.Builder()
                                                       .setResolutionStrategy(
                                                           ResolutionStrategy(
                                                               Size(1280, 720),
                                                               ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                                                           )
                                                       )
                                                       .build()
                                               )
                                               .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                               .build()
                                               .also { imageAnalysis ->
                                                   imageAnalysis.setAnalyzer(
                                                       analysisExecutor,
                                                       AnytimeQrCodeAnalyzer { rawText ->
                                                           mainExecutor.execute {
                                                               if (!done.get() && currentOnScanned(rawText)) {
                                                                   done.set(true)
                                                               }
                                                           }
                                                       }
                                                   )
                                               }

                                           provider.unbindAll()
                                           provider.bindToLifecycle(
                                               lifecycleOwner,
                                               CameraSelector.DEFAULT_BACK_CAMERA,
                                               preview,
                                               analysis,
                                           )
                                       }, mainExecutor)
            previewView
        }
    )
}

private fun decodeQrFromImageUri(
    context: Context,
    uri: Uri,
): String? {
    val rawBitmap = loadBitmapFromUri(context, uri) ?: return null
    val scaled = downscaleIfNeeded(rawBitmap)

    val candidates = buildList {
        add(scaled)
        if (scaled !== rawBitmap) add(rawBitmap)
        for (angle in listOf(90f, 180f, 270f)) {
            add(rotateBitmap(scaled, angle))
        }
    }

    for (candidate in candidates) {
        val text = decodeQrFromBitmap(candidate)
        if (!text.isNullOrBlank()) {
            return text
        }
    }
    return null
}

private fun loadBitmapFromUri(
    context: Context,
    uri: Uri,
): Bitmap? {
    return runCatching {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_LOW_RAM
        }
    }.getOrNull()
}

private fun rotateBitmap(bitmap: Bitmap, degrees: Float): Bitmap {
    val normalized = ((degrees % 360f) + 360f) % 360f
    if (normalized == 0f) return bitmap
    val matrix = Matrix().apply { postRotate(normalized) }
    return runCatching {
        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }.getOrDefault(bitmap)
}

private fun downscaleIfNeeded(bitmap: Bitmap): Bitmap {
    val maxSide = maxOf(bitmap.width, bitmap.height)
    if (maxSide <= MAX_QR_IMAGE_DIMENSION) return bitmap
    val scale = MAX_QR_IMAGE_DIMENSION.toFloat() / maxSide.toFloat()
    val targetW = round(bitmap.width * scale).toInt().coerceAtLeast(1)
    val targetH = round(bitmap.height * scale).toInt().coerceAtLeast(1)
    return runCatching {
        bitmap.scale(targetW, targetH)
    }.getOrDefault(bitmap)
}

private fun decodeQrFromBitmap(bitmap: Bitmap): String? {
    val width = bitmap.width
    val height = bitmap.height
    if (width <= 0 || height <= 0) return null
    val pixels = IntArray(width * height)
    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
    val source = RGBLuminanceSource(width, height, pixels)

    val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
            )
        )
    }

    return try {
        runCatching {
            reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
        }.getOrNull() ?: runCatching {
            reader.reset()
            reader.decodeWithState(BinaryBitmap(GlobalHistogramBinarizer(source))).text
        }.getOrNull()
    } catch (_: NotFoundException) {
        null
    } finally {
        reader.reset()
    }
}

private class AnytimeQrCodeAnalyzer(
    private val onDecoded: (String) -> Unit,
) : ImageAnalysis.Analyzer {

    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
            )
        )
    }

    override fun analyze(image: ImageProxy) {
        try {
            val plane = image.planes.firstOrNull() ?: return
            val buffer = plane.buffer.duplicate().apply { rewind() }
            val bytes = ByteArray(plane.rowStride * image.height)
            buffer.get(bytes, 0, minOf(buffer.remaining(), bytes.size))
            val source = PlanarYUVLuminanceSource(
                bytes,
                plane.rowStride,
                image.height,
                0,
                0,
                image.width,
                image.height,
                false,
            )
            val text = try {
                reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
            } catch (_: NotFoundException) {
                null
            } finally {
                reader.reset()
            }
            if (!text.isNullOrEmpty()) {
                onDecoded(text)
            }
        } catch (_: Exception) {
            // Frame ilegível: tenta o próximo frame.
        } finally {
            image.close()
        }
    }
}