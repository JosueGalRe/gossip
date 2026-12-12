// Modified for Mando from vmd1/gossip.
package io.github.josuegalre.mando.pairing

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NoPhotography
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.NotFoundException
import com.google.zxing.ReaderException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import io.github.josuegalre.mando.crypto.IdentityKeyStore
import io.github.josuegalre.mando.crypto.TrustedDevicesStore
import io.github.josuegalre.mando.service.SyncForegroundService
import io.github.josuegalre.mando.ui.SettingsPageScaffold
import io.github.josuegalre.mando.ui.theme.ConnectTheme
import io.github.josuegalre.mando.util.Log
import kotlinx.coroutines.launch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "QRScanActivity"

private val decodeHints = mapOf(
    DecodeHintType.TRY_HARDER to true,
    DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
)

/**
 * Scans the other device's pairing QR. As soon as a code is read the screen changes to the pairing screen, which
 * only shows the safety code to type on the other device (and a Cancel button); when both sides have paired the
 * activity finishes with `RESULT_OK` so the caller can move on by itself.
 */
class QRScanActivity : ComponentActivity() {

    private var boundService: SyncForegroundService? = null
    private var serviceConnection: ServiceConnection? = null
    private val handledScan = AtomicBoolean(false)
    private lateinit var cameraExecutor: ExecutorService
    private var cameraProvider: ProcessCameraProvider? = null

    private var uiState by mutableStateOf<PairingUiState>(PairingUiState.Idle)
    private var cameraGranted by mutableStateOf(false)
    private var canRequestCamera by mutableStateOf(false)
    private var cameraFailed by mutableStateOf(false)
    private var viewModelReady by mutableStateOf(false)

    private val viewModel: PairingViewModel by viewModels {
        val service = boundService ?: error("Service not bound yet")
        PairingViewModelFactory(
            service.transportManager(),
            TrustedDevicesStore.getInstance(applicationContext),
            service.rosterGossipManager()
        )
    }

    private val requestCameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraGranted = granted
        canRequestCamera = shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        IdentityKeyStore.ensureInitialized(applicationContext)
        cameraExecutor = Executors.newSingleThreadExecutor()

        setContent {
            ConnectTheme { Content() }
        }

        bindTransportService()

        if (savedInstanceState == null && !hasCameraPermission()) {
            requestCameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun hasCameraPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED

    override fun onResume() {
        super.onResume()
        cameraGranted = hasCameraPermission()
        canRequestCamera = shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
    }

    @Composable
    private fun Content() {
        val state = uiState
        BackHandler(onBack = ::cancelAndClose)
        SettingsPageScaffold(if (state is PairingUiState.Idle) "Scan a QR code" else "Pair device", ::cancelAndClose) {
            when {
                !viewModelReady -> PairingProgress("Starting sync…")
                state is PairingUiState.Idle -> {
                    if (cameraGranted && !cameraFailed) {
                        Text("Keep both devices on the same network. Center the other device’s QR code in the frame.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        AndroidView(
                            modifier = Modifier.align(Alignment.CenterHorizontally).widthIn(max = 360.dp)
                                .fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(28.dp)).background(Color.Black),
                            factory = { ctx ->
                                PreviewView(ctx).also {
                                    it.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                                    startCamera(it)
                                }
                            }
                        )
                        DisposableEffect(Unit) { onDispose { cameraProvider?.unbindAll() } }
                    } else {
                        Icon(Icons.Default.NoPhotography, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
                        val retry = canRequestCamera
                        Text(when {
                            cameraFailed -> "Camera unavailable. Try again or pair without a camera."
                            retry -> "Allow camera access to scan the code on your other device."
                            else -> "In Android settings, choose Permissions → Camera to allow scanning."
                        })
                        Button(onClick = {
                            when {
                                cameraFailed -> cameraFailed = false
                                retry -> requestCameraPermission.launch(Manifest.permission.CAMERA)
                                else -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                            }
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text(when {
                                cameraFailed -> "Retry camera"
                                retry -> "Allow camera"
                                else -> "Open app settings"
                            })
                        }
                    }
                    OutlinedButton(onClick = { switchToCodePairing() }, modifier = Modifier.fillMaxWidth()) {
                        Text("Pair with a code instead")
                    }
                }
                state is PairingUiState.Discovering -> PairingProgress("Looking for the other device…")
                state is PairingUiState.Handshaking -> {
                    PairingCodeDisplay(state.code, "Enter these 6 digits on the device you just scanned.")
                    OutlinedButton(onClick = ::cancelAndClose) { Text("Cancel") }
                }
                state is PairingUiState.Failed -> PairingFailure(state.reason, viewModel::cancel)
            }
        }
    }

    private fun cancelAndClose() {
        if (viewModelReady) viewModel.cancel()
        setResult(RESULT_CANCELED)
        finish()
    }

    private fun bindTransportService() {
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                val local = binder as? SyncForegroundService.LocalBinder ?: return
                boundService = local.service()
                observeViewModel()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                boundService = null
            }
        }
        serviceConnection = connection
        bindService(Intent(this, SyncForegroundService::class.java), connection, Context.BIND_AUTO_CREATE)
    }

    private fun observeViewModel() {
        viewModelReady = true
        lifecycleScope.launch {
            viewModel.uiState.collect { state ->
                uiState = state
                // Back to ready after a failure cleared itself or was dismissed: allow scanning again.
                if (state is PairingUiState.Idle) handledScan.set(false)
                if (state is PairingUiState.Success) {
                    setResult(RESULT_OK)
                    finish()
                }
            }
        }
    }

    private fun startCamera(previewView: PreviewView) {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            if (isFinishing || isDestroyed || uiState != PairingUiState.Idle) return@addListener
            val provider = runCatching { cameraProviderFuture.get() }.getOrElse {
                Log.e(TAG, "CameraX initialization failed", it)
                cameraFailed = true
                return@addListener
            }
            cameraProvider = provider
            val preview = androidx.camera.core.Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

            val reader = QRCodeReader()

            // The pairing QR carries a few hundred bytes, so its modules are small: CameraX's 640x480 default analysis
            // size is too coarse for zxing to resolve them.
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(android.util.Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                        )
                        .build()
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                processImageProxy(reader, imageProxy)
            }

            try {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            } catch (e: Exception) {
                Log.e(TAG, "CameraX bind failed", e)
                cameraFailed = true
            }
        }, ContextCompat.getMainExecutor(this))
    }

    // zxing's finder-pattern detector tolerates the frame's actual rotation, so the Y plane is decoded as-is
    // rather than rotated to match the display — the same approach zxing's own Camera1-based callers used.
    private fun processImageProxy(reader: QRCodeReader, imageProxy: ImageProxy) {
        try {
            val plane = imageProxy.planes[0]
            val data = ByteArray(plane.buffer.remaining())
            plane.buffer.get(data)
            val source = PlanarYUVLuminanceSource(
                data, plane.rowStride, imageProxy.height,
                0, 0, imageProxy.width, imageProxy.height, false
            )
            val result = try {
                reader.decode(BinaryBitmap(HybridBinarizer(source)), decodeHints)
            } catch (e: NotFoundException) {
                // The global threshold copes better with a bright screen's glare than the local one on some frames.
                reader.decode(BinaryBitmap(GlobalHistogramBinarizer(source)), decodeHints)
            }
            if (handledScan.compareAndSet(false, true)) {
                runOnUiThread { if (!isFinishing && !isDestroyed) viewModel.onQrScanned(result.text) }
            }
        } catch (e: ReaderException) {
            // No readable QR code in this frame (not found, or found but too blurry to decode) — expected while the
            // camera searches and focuses.
        } catch (e: Exception) {
            Log.w(TAG, "Barcode scan failed", e)
        } finally {
            reader.reset()
            imageProxy.close()
        }
    }

    override fun onDestroy() {
        cameraExecutor.shutdown()
        serviceConnection?.let { runCatching { unbindService(it) } }
        super.onDestroy()
    }
}
