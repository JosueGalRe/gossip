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
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Password
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.josuegalre.mando.service.SyncForegroundService
import io.github.josuegalre.mando.transport.TransportManager
import io.github.josuegalre.mando.transport.TransportManager.CodePairingEvent
import io.github.josuegalre.mando.ui.SettingsGroup
import io.github.josuegalre.mando.ui.SettingsMenuRow
import io.github.josuegalre.mando.ui.SettingsPageScaffold
import io.github.josuegalre.mando.ui.theme.ConnectTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Pairing by a short code, for when a QR can't be scanned. The *new* device shows an 8-character code; the user types it
 * into a device that is **already paired**. The key exchange itself is in the Rust core (`desktop/core`,
 * `crypto/code_pake.rs`); this screen only shows the code or takes it, and reports how it went.
 */
class CodePairActivity : ComponentActivity() {
    private var serviceConnection: ServiceConnection? = null
    private val pairing: CodeSession by viewModels()

    sealed class CodeScreen {
        data object Choose : CodeScreen()
        data class Showing(val code: String, val attemptsLeft: Int?) : CodeScreen()
        data object Entering : CodeScreen()
        data object Searching : CodeScreen()
        data class Paired(val name: String) : CodeScreen()
        data class Failed(val reason: String) : CodeScreen()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { ConnectTheme { Content() } }
        bindService(
            Intent(this, SyncForegroundService::class.java),
            object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    val service = (binder as? SyncForegroundService.LocalBinder)?.service() ?: return
                    pairing.bind(service.transportManager())
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    pairing.bind(null)
                }
            }.also { serviceConnection = it },
            Context.BIND_AUTO_CREATE
        )
    }

    // Keep the active code and its event collector together across rotations.
    class CodeSession : ViewModel() {
        var screen by mutableStateOf<CodeScreen>(CodeScreen.Choose)
        var typed by mutableStateOf("")
        var transport by mutableStateOf<TransportManager?>(null)
            private set
        private var events: Job? = null

        fun bind(manager: TransportManager?) {
            if (manager === transport) return
            events?.cancel()
            transport = manager
            if (manager == null) {
                screen = CodeScreen.Choose
                return
            }
            events = viewModelScope.launch { manager.codePairingEvents.collect { event ->
                screen = when (event) {
                    is CodePairingEvent.Succeeded -> CodeScreen.Paired(event.peer.deviceName)
                    is CodePairingEvent.WrongCode -> (screen as? CodeScreen.Showing)?.copy(attemptsLeft = event.attemptsLeft) ?: screen
                    CodePairingEvent.TooManyAttempts -> CodeScreen.Failed("Too many wrong codes. Start again to get a new code.")
                    CodePairingEvent.Expired -> CodeScreen.Failed("The code expired. Start again to get a new one.")
                    CodePairingEvent.Rejected -> CodeScreen.Failed("That code didn't work. Check it against the other device and try again.")
                    CodePairingEvent.NoDeviceFound -> CodeScreen.Failed("No device on this network is showing a code. Open the code screen on the new device first.")
                }
            } }
        }

        fun choose() {
            if (screen is CodeScreen.Showing) transport?.stopCodePairing()
            screen = CodeScreen.Choose
        }

        override fun onCleared() {
            if (screen is CodeScreen.Showing) transport?.stopCodePairing()
        }
    }

    @Composable
    private fun Content() {
        val manager = pairing.transport
        val screen = pairing.screen
        val canChoose = screen is CodeScreen.Showing || screen is CodeScreen.Entering || screen is CodeScreen.Failed
        BackHandler(enabled = canChoose) { pairing.choose() }
        LaunchedEffect(screen) { if (screen is CodeScreen.Paired) setResult(RESULT_OK) }
        SettingsPageScaffold("Pair with a code", onBack = { if (canChoose) pairing.choose() else finish() }) {
            if (manager == null) {
                PairingProgress("Starting sync…")
                return@SettingsPageScaffold
            }
            Crossfade(screen, animationSpec = tween(160), label = "pairing") { s ->
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    when (s) {
                        CodeScreen.Choose -> {
                            Text("Connect both devices to the same network. The new device shows the code.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            SettingsGroup {
                                SettingsMenuRow("Show a code", "This is the new device", Icons.Default.Password) {
                                    pairing.screen = CodeScreen.Showing(manager.startCodePairing(), null)
                                }
                                SettingsMenuRow("Enter a code", "This device is already paired", Icons.Default.Keyboard) {
                                    pairing.screen = CodeScreen.Entering
                                }
                            }
                        }
                        is CodeScreen.Showing -> {
                            PairingCodeDisplay(s.code, "Enter this code on a device you own that’s already paired.")
                            s.attemptsLeft?.let { Text("Incorrect code. Attempts left: $it", color = MaterialTheme.colorScheme.error) }
                            TextButton(onClick = pairing::choose) { Text("Stop showing code") }
                        }
                        CodeScreen.Entering -> {
                            val typed = pairing.typed
                            val valid = remember(typed) { typed.length >= 8 && manager.isValidPairingCode(typed) }
                            fun submit() {
                                if (pairing.screen != CodeScreen.Entering || !valid) return
                                pairing.screen = CodeScreen.Searching
                                manager.enterCode(typed)
                            }
                            Text("Enter the code shown on the new device.")
                            PairingCodeField(typed, { pairing.typed = it }, numeric = false, valid = valid, onSubmit = ::submit)
                            Button(onClick = ::submit, enabled = valid, modifier = Modifier.fillMaxWidth()) { Text("Pair device") }
                        }
                        CodeScreen.Searching -> {
                            PairingProgress("Looking for the new device…")
                            TextButton(onClick = { finish() }) { Text("Close") }
                        }
                        is CodeScreen.Paired -> {
                            Text("Paired with ${s.name}", style = MaterialTheme.typography.titleLarge)
                            Button(onClick = { finish() }, modifier = Modifier.fillMaxWidth()) { Text("Done") }
                        }
                        is CodeScreen.Failed -> PairingFailure(s.reason) { pairing.choose() }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        serviceConnection?.let { runCatching { unbindService(it) } }
        super.onDestroy()
    }
}
