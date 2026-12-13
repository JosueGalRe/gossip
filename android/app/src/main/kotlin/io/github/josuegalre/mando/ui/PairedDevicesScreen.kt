// Modified for Mando from vmd1/gossip.
package io.github.josuegalre.mando.ui

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Laptop
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.TabletMac
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.josuegalre.mando.features.settings.Feature
import io.github.josuegalre.mando.features.settings.FeatureSettings
import io.github.josuegalre.mando.service.MandoControl
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import io.github.josuegalre.mando.crypto.HostValidator
import io.github.josuegalre.mando.crypto.TrustedDevice
import io.github.josuegalre.mando.features.battery.BatteryState
import io.github.josuegalre.mando.features.battery.BatterySyncManager
import io.github.josuegalre.mando.features.hotspot.HotspotState
import androidx.compose.material.icons.filled.Battery2Bar
import androidx.compose.material.icons.filled.Battery3Bar
import androidx.compose.material.icons.filled.Battery4Bar
import androidx.compose.material.icons.filled.Battery5Bar
import androidx.compose.material.icons.filled.Battery6Bar
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryFull
import io.github.josuegalre.mando.protocol.DeviceType

/** A device type's glyph: a laptop for a Mac, a phone or a tablet. */
internal val DeviceType.icon: ImageVector
    get() = when (this) {
        DeviceType.MAC -> Icons.Default.Laptop
        DeviceType.ANDROID_PHONE -> Icons.Default.PhoneAndroid
        DeviceType.ANDROID_TABLET -> Icons.Default.TabletMac
        DeviceType.WINDOWS, DeviceType.LINUX -> Icons.Default.Computer
    }

private const val HOTSPOT_OVERRIDE_MS = 30_000L

/** Battery glyph for a reported level: charging bolt, low-battery alert, else a level-matched bar icon. */
internal fun batteryIcon(b: BatteryState): ImageVector = when {
    b.isCharging -> Icons.Default.BatteryChargingFull
    b.level <= BatterySyncManager.LOW_THRESHOLD -> Icons.Default.BatteryAlert
    b.level >= 95 -> Icons.Default.BatteryFull
    b.level >= 80 -> Icons.Default.Battery6Bar
    b.level >= 65 -> Icons.Default.Battery5Bar
    b.level >= 50 -> Icons.Default.Battery4Bar
    b.level >= 35 -> Icons.Default.Battery3Bar
    else -> Icons.Default.Battery2Bar
}

/** A paired phone's Instant Hotspot as this device sees it, or `null` when nothing reports it. Prefers the BLE-observed
 *  on/off bit when nearby: it stays live with no mesh connection at all, unlike [hotspotStates] (mesh-only, stale the
 *  moment the mesh connection drops), and keeps the mesh report's SSID. Both lag a real toggle by several seconds, so
 *  what the phone itself just confirmed over GATT ([hotspotOverrides]) wins until they agree, or 30 s pass. */
internal fun mergedHotspotState(
    deviceId: String,
    nearbyDeviceIds: Set<String>,
    bleHotspotOnStates: Map<String, Boolean>,
    hotspotStates: Map<String, HotspotState>,
    hotspotOverrides: Map<String, Pair<Boolean, Long>>
): HotspotState? {
    val bleOn = if (deviceId in nearbyDeviceIds) bleHotspotOnStates[deviceId] else null
    val meshState = hotspotStates[deviceId]
    val underlying = when {
        bleOn != null && meshState != null -> meshState.copy(enabled = bleOn)
        bleOn != null -> HotspotState(enabled = bleOn)
        else -> meshState
    }
    val override = hotspotOverrides[deviceId]
    return if (override != null && System.currentTimeMillis() - override.second < HOTSPOT_OVERRIDE_MS &&
        underlying?.enabled != override.first
    ) HotspotState(override.first, if (override.first) underlying?.ssid else null) else underlying
}

/** One paired device's settings, in a bottom sheet. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun DeviceSettingsSheet(
    device: TrustedDevice,
    onSetFallbackHost: (deviceId: String, fallbackHost: String?) -> Unit,
    showLockOnLeaveToggle: Boolean,
    onSetLockOnLeave: (deviceId: String, enabled: Boolean) -> Unit,
    onForget: () -> Unit,
    onDismiss: () -> Unit
) {
    var showForgetConfirmation by remember { mutableStateOf(false) }
    var showAdvanced by rememberSaveable(device.deviceId) { mutableStateOf(false) }
    // Hoisted so dismissing the sheet also saves it, not just the keyboard's Done key.
    var fallbackText by rememberSaveable(device.deviceId) { mutableStateOf(device.fallbackHost.orEmpty()) }
    fun saveFallback() {
        if (fallbackText.trim() != device.fallbackHost.orEmpty()) onSetFallbackHost(device.deviceId, fallbackText)
    }
    fun commitAndDismiss() { saveFallback(); onDismiss() }

    androidx.compose.material3.ModalBottomSheet(onDismissRequest = ::commitAndDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SettingsIcon(device.deviceType.icon)
                Text(device.deviceName, style = MaterialTheme.typography.headlineSmallEmphasized)
            }

            // Per-pair, BLE-driven: lock this specific Mac/tablet when this (phone) device
            // leaves its BLE range (see docs/ble-proximity-protocol.md / schema/message-
            // types.md's lock_on_leave.config). Only meaningful when I'm a phone (only
            // phones are BLE-detectable — see BLEProximityMonitor's role split) and the
            // target isn't a phone (nothing locks a phone this way).
            if (showLockOnLeaveToggle) {
                SettingsGroup {
                    SettingSwitch("Lock when I leave", "Lock this Mac when the phone leaves Bluetooth range.",
                        device.lockOnLeaveEnabled, { onSetLockOnLeave(device.deviceId, it) })
                    LocationSharing(device)
                }
            }

            Column {
                TextButton(
                    onClick = {
                        if (showAdvanced) saveFallback()
                        showAdvanced = !showAdvanced
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Advanced", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Icon(if (showAdvanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        if (showAdvanced) "Collapse" else "Expand")
                }
                AnimatedVisibility(showAdvanced) {
                    FallbackHostField(text = fallbackText, onTextChange = { fallbackText = it }, onCommit = ::saveFallback)
                }
            }

            OutlinedButton(
                onClick = { showForgetConfirmation = true },
                modifier = Modifier.fillMaxWidth(),
                colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) {
                Text("Forget device")
            }
        }
    }

    if (showForgetConfirmation) {
        AlertDialog(
            onDismissRequest = { showForgetConfirmation = false },
            title = { Text("Forget ${device.deviceName}?") },
            text = { Text("This device will no longer trust ${device.deviceName}. You'll need to pair again to reconnect.") },
            confirmButton = {
                TextButton(onClick = onForget) { Text("Forget") }
            },
            dismissButton = {
                TextButton(onClick = { showForgetConfirmation = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun LocationSharing(device: TrustedDevice) {
    val context = LocalContext.current
    val control = MandoControl.getInstance(context)
    val share by control.locationShare.collectAsState()
    val status by control.status.collectAsState()
    val disabled by FeatureSettings.getInstance(context).disabled.collectAsState()
    val sharing = share?.mac == device.deviceId
    val permissions = arrayOf(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
    fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    var denied by rememberSaveable(device.deviceId) { mutableStateOf(false) }
    fun startSharing() {
        if (granted(ACCESS_COARSE_LOCATION) && !control.isPaused && Feature.FIND_DEVICE !in disabled) {
            control.locationShare.compareAndSet(null, MandoControl.LocationShare(device.deviceId, granted(ACCESS_FINE_LOCATION)))
        }
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        denied = !granted(ACCESS_COARSE_LOCATION)
        startSharing()
    }
    fun refreshAccuracy() {
        if (granted(ACCESS_FINE_LOCATION) || (!sharing && granted(ACCESS_COARSE_LOCATION))) denied = false
        val current = control.locationShare.value ?: return
        if (current.mac == device.deviceId) {
            val updated = if (granted(ACCESS_COARSE_LOCATION)) current.copy(precise = granted(ACCESS_FINE_LOCATION)) else null
            control.locationShare.compareAndSet(current, updated)
        }
    }
    val upgrade = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        denied = !granted(ACCESS_FINE_LOCATION)
        refreshAccuracy()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refreshAccuracy() }
    fun openPermissions() {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
    }
    val unavailable = when {
        status.paused -> "Resume sync to share your location."
        Feature.FIND_DEVICE in disabled -> "Turn on Find my device to share your location."
        share != null && !sharing -> "Turn off sharing with the other Mac first."
        else -> null
    }
    SettingSwitch(
        "Share last location",
        unavailable ?: when {
            sharing && share?.precise == true -> "Precise location is on. Only this Mac saves the latest reading."
            sharing -> "Approximate location can be off by several kilometers."
            denied && !granted(ACCESS_COARSE_LOCATION) -> "Allow location in Android settings, then turn on sharing."
            else -> "Only this Mac saves your latest location, even with the screen off. Pausing sync stops sharing."
        },
        checked = sharing,
        enabled = unavailable == null,
        onChecked = { enabled ->
            when {
                !enabled -> control.locationShare.compareAndSet(share, null)
                granted(ACCESS_COARSE_LOCATION) -> startSharing()
                denied -> openPermissions()
                else -> request.launch(permissions)
            }
        }
    )
    AnimatedVisibility(sharing && share?.precise == false) {
        SettingsMenuRow("Use precise location", if (denied) "Android settings → Permissions → Location" else "Request a new GPS reading") {
            if (denied) openPermissions() else upgrade.launch(permissions)
        }
    }
}

/** Editable field for [TrustedDevice.fallbackHost]. The owner holds the text and saves it; this calls
 *  [onCommit] on the keyboard's Done key and ~0.8s after the user stops typing (so a fallback dial
 *  never fires against a half-typed address on every keystroke, but a value is never lost just
 *  because the dialog was closed without pressing the keyboard's Done key). */
@Composable
private fun FallbackHostField(
    text: String,
    onTextChange: (String) -> Unit,
    onCommit: () -> Unit
) {
    val invalid = text.isNotBlank() && !HostValidator.isValid(text)
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    androidx.compose.runtime.LaunchedEffect(text) {
        kotlinx.coroutines.delay(800)
        if (!invalid) onCommit()
    }
    OutlinedTextField(
        value = text,
        onValueChange = onTextChange,
        label = { Text("Fallback address") },
        placeholder = { Text("IP address or hostname") },
        isError = invalid,
        supportingText = {
            Text(if (invalid) "Use an IP or hostname without a port or path."
                else "Leave blank to use Tailscale automatically. A manual address overrides it for this device.")
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (!invalid) { onCommit(); focus.clearFocus() } }),
        modifier = Modifier.fillMaxWidth()
    )
}
