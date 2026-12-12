// Modified for Mando from vmd1/gossip.
package io.github.josuegalre.mando.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.josuegalre.mando.transport.RelayDirectoryService
import io.github.josuegalre.mando.transport.RelayEndpointPolicy
import io.github.josuegalre.mando.transport.RelaySettings
import kotlinx.coroutines.flow.StateFlow

/** The relay client's live state, as the transport publishes it. */
class RelayUiState(val status: StateFlow<String>, val idle: StateFlow<Boolean>, val errorCode: StateFlow<String?>)

/** What the Settings status line says about the relay, from the engine's `relay_status` string. */
object RelayStatusText {
    fun line(enabled: Boolean, hasOrigin: Boolean, status: String, idle: Boolean, errorCode: String?): String {
        if (!enabled) return "Off"
        if (!hasOrigin) return "The custom relay address is not valid"
        if (idle) return "On, waiting: all your devices are on this network"
        return when (status) {
            "joined" -> "Connected to the relay"
            "connecting" -> "Connecting…"
            "disconnected" -> errorCode?.let { hint(it) } ?: "Not connected, retrying"
            "no_topic" -> "Waiting for a paired device on the same network (the first connection sets the relay up)"
            else -> "Off"
        }
    }

    private fun hint(code: String): String? = when (code) {
        "upgrade_required" -> "The relay needs a newer version of Mando"
        "denied", "join_failed" -> "The relay refused this device, retrying"
        "disabled" -> "The relay is switched off by its operator"
        else -> null
    }
}

/** Where the relay in use came from, for the Settings line. */
object RelaySourceText {
    fun label(source: RelayEndpointPolicy.Source): String = when (source) {
        RelayEndpointPolicy.Source.CUSTOM -> "custom"
        RelayEndpointPolicy.Source.DIRECTORY -> "directory"
        RelayEndpointPolicy.Source.CACHED_OFFLINE -> "cached (offline)"
        RelayEndpointPolicy.Source.DEFAULT -> "default"
    }

    fun lastCheck(lastSuccessMs: Long?, nowMs: Long = System.currentTimeMillis()): String {
        if (lastSuccessMs == null) return "never"
        val minutes = ((nowMs - lastSuccessMs) / 60_000).coerceAtLeast(0)
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> "$minutes min ago"
            minutes < 48 * 60 -> "${minutes / 60} h ago"
            else -> "${minutes / (24 * 60)} days ago"
        }
    }
}

fun relayFailureMessage(failure: RelayEndpointPolicy.Failure): String = when (failure) {
    RelayEndpointPolicy.Failure.MALFORMED -> "That is not a valid address. Use the form wss://relay.example.com"
    RelayEndpointPolicy.Failure.INSECURE_SCHEME -> "The address must start with wss:// (an encrypted connection)."
    RelayEndpointPolicy.Failure.CREDENTIALS_NOT_ALLOWED -> "Do not put a user name or password in the address."
    RelayEndpointPolicy.Failure.UNEXPECTED_COMPONENTS -> "Use just the host, like wss://relay.example.com (no path or query)."
}

/** Settings > Relay: the opt-in for connecting to paired devices when they are not on the same network. Off by default. */
@Composable
fun ColumnScope.RelaySettingsContent(settings: RelaySettings, state: RelayUiState?) {
    val enabled by settings.enabled.collectAsState()
    val customUrl by settings.customUrl.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val focus = LocalFocusManager.current
    var draft by rememberSaveable { mutableStateOf<String?>(null) }
    val text = draft ?: customUrl
    val trimmed = text.trim()
    val result = remember(trimmed) { trimmed.takeIf { it.isNotEmpty() }?.let { RelayEndpointPolicy.normalizeOrigin(it) } }
    val error = (result as? RelayEndpointPolicy.Result.Error)?.let { relayFailureMessage(it.failure) }
    val changed = trimmed != customUrl
    val origin = (result as? RelayEndpointPolicy.Result.Ok)?.origin.orEmpty()

    fun commit() {
        if (error != null) return
        settings.setCustomUrl(origin)
        draft = null
        focus.clearFocus()
    }
    // Only save a local edit on exit. A peer can update the saved address while this page is open.
    val pending by androidx.compose.runtime.rememberUpdatedState(origin.takeIf { draft != null && changed && error == null })
    DisposableEffect(settings) {
        onDispose { pending?.let(settings::setCustomUrl) }
    }

    val directoryService = remember(context) { RelayDirectoryService.getInstance(context) }
    val directory by directoryService.state.collectAsState()
    val resolution = RelayEndpointPolicy.resolve(customUrl, directory.cachedOrigin, directory.isFresh)
    val status = state?.status.collectWhileBound()
    val idle = state?.idle.collectWhileBound() ?: false
    val errorCode = state?.errorCode.collectWhileBound()
    val colors = MaterialTheme.colorScheme
    SettingsGroup {
        SettingSwitch("Use relay", "Stay connected across networks. Mando prefers a local connection.",
            enabled, settings::setEnabled)
        Row(Modifier.fillMaxWidth().background(colors.surfaceContainer, MaterialTheme.shapes.small)
            .padding(horizontal = 16.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            SettingsIcon(Icons.Default.Dns)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    if (enabled && status == null) "Waiting for sync"
                    else RelayStatusText.line(enabled, resolution != null, status.orEmpty(), idle, errorCode),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleSmall
                )
                if (resolution != null) {
                    Text("${resolution.host} · ${RelaySourceText.label(resolution.source)}",
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                if (!RelayEndpointPolicy.isDirectoryPlaceholder()) {
                    Text("Directory checked: ${RelaySourceText.lastCheck(directory.lastSuccessMs)}",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
        }
    }
    Text("Server", style = MaterialTheme.typography.titleMedium, color = colors.primary)
    Column {
        OutlinedTextField(
            value = text, onValueChange = { draft = it.takeUnless { address -> address == customUrl } },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Custom address") }, placeholder = { Text("wss://relay.example.com") },
            shape = MaterialTheme.shapes.large,
            supportingText = { Text(error ?: "Leave blank to use the directory. Mando keeps the last address for offline use.") },
            singleLine = true, isError = error != null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { commit() })
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            if (changed) {
                TextButton(onClick = { draft = null; focus.clearFocus() }) { Text("Undo") }
                FilledTonalButton(onClick = ::commit, enabled = error == null) {
                    Text(if (trimmed.isEmpty()) "Use directory" else "Save address")
                }
            } else if (customUrl.isNotEmpty()) {
                TextButton(onClick = { draft = null; settings.setCustomUrl("") }) { Text("Use directory") }
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Default.Lock, null, tint = colors.onSurfaceVariant)
        Text("Your devices encrypt content end to end. The relay can see network addresses, timing and data volume.",
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
    Text("Screen mirroring and Universal Control still need the same network.",
        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
}
