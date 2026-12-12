// Modified for Mando from vmd1/gossip.
package io.github.josuegalre.mando.pairing

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import io.github.josuegalre.mando.crypto.IdentityKeyStore
import io.github.josuegalre.mando.protocol.PairingCode
import io.github.josuegalre.mando.protocol.detectDeviceType
import io.github.josuegalre.mando.service.SyncForegroundService
import io.github.josuegalre.mando.ui.PrimaryAction
import io.github.josuegalre.mando.ui.SettingsPageScaffold
import io.github.josuegalre.mando.ui.theme.ConnectTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Shows this device's own pairing QR (this device plays the Noise_IK *responder* role —
 * the same role only Mac could play before mesh support) and prompts the user to
 * confirm trust once another device scans it and dials in. See [ShowQrViewModel].
 */
class ShowQrActivity : ComponentActivity() {

    private var boundService: SyncForegroundService? = null
    private var serviceConnection: ServiceConnection? = null

    private val viewModel: ShowQrViewModel by viewModels {
        val service = boundService ?: error("Service not bound yet")
        ShowQrViewModelFactory(
            service.transportManager(),
            IdentityKeyStore.getInstance(applicationContext),
            android.os.Build.MODEL ?: "Android device",
            detectDeviceType(applicationContext)
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        IdentityKeyStore.ensureInitialized(applicationContext)
        bindTransportService()
    }

    private fun bindTransportService() {
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                val local = binder as? SyncForegroundService.LocalBinder ?: return
                boundService = local.service()
                if (viewModel.uiState.value == ShowQrUiState.Idle) viewModel.startShowingQr()
                setContent {
                    ConnectTheme {
                        ShowQrScreen(
                            viewModel = viewModel,
                            onDone = { setResult(RESULT_OK); finish() },
                            onCode = { viewModel.reset(); switchToCodePairing() },
                            onCancel = { finish() }
                        )
                    }
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                boundService = null
            }
        }
        serviceConnection = connection
        bindService(Intent(this, SyncForegroundService::class.java), connection, Context.BIND_AUTO_CREATE)
    }

    override fun onDestroy() {
        serviceConnection?.let { runCatching { unbindService(it) } }
        super.onDestroy()
    }
}

@Composable
private fun ShowQrScreen(viewModel: ShowQrViewModel, onDone: () -> Unit, onCode: () -> Unit, onCancel: () -> Unit) {
    val state by viewModel.uiState.collectAsState()
    val confirming = state is ShowQrUiState.ConfirmingTrust
    BackHandler(enabled = confirming) { viewModel.rejectTrust() }
    SettingsPageScaffold(if (confirming) "Verify device" else "My QR code",
        onBack = { if (confirming) viewModel.rejectTrust() else onCancel() }) {
        when (val current = state) {
            ShowQrUiState.Idle -> PairingProgress("Preparing QR code…")
            is ShowQrUiState.ShowingQr -> {
                var bitmap by remember(current.payload) { mutableStateOf<ImageBitmap?>(null) }
                LaunchedEffect(current.payload) {
                    bitmap = withContext(Dispatchers.Default) { QRCodeGenerator.bitmap(current.payload).asImageBitmap() }
                }
                Text("On your other device, open Mando and scan this code. Keep both devices on the same network.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Surface(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 360.dp).fillMaxWidth().aspectRatio(1f),
                    shape = RoundedCornerShape(24.dp), color = Color.White) {
                    Box(contentAlignment = Alignment.Center) {
                        val qr = bitmap
                        if (qr == null) CircularWavyProgressIndicator()
                        else Image(qr, "Pairing QR code", Modifier.fillMaxWidth())
                    }
                }
                Text(current.payload.responderDeviceName, Modifier.align(Alignment.CenterHorizontally),
                    style = MaterialTheme.typography.titleMedium)
                OutlinedButton(onClick = onCode, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
                    Text("Pair with a code instead")
                }
            }
            is ShowQrUiState.ConfirmingTrust -> {
                var entered by remember(current) { mutableStateOf("") }
                val matches = PairingCode.entryMatches(entered, current.code)
                Text("Trust ${current.deviceName}?", style = MaterialTheme.typography.headlineSmallEmphasized)
                Text("Enter the code you see on that device. Reject the request if you didn’t scan the QR code.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                PairingCodeField(entered, { entered = it }, numeric = true, valid = matches)
                PrimaryAction("Trust and pair", enabled = matches, onClick = viewModel::confirmTrust)
                TextButton(onClick = viewModel::rejectTrust, modifier = Modifier.fillMaxWidth()) { Text("Reject") }
            }
            ShowQrUiState.Connecting -> PairingProgress("Connecting…")
            is ShowQrUiState.Success -> {
                LaunchedEffect(Unit) { onDone() }
            }
            is ShowQrUiState.Failed -> PairingFailure(current.reason, viewModel::startShowingQr)
        }
    }
}
