package io.github.josuegalre.mando.ui

import android.os.Build
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.josuegalre.mando.R
import io.github.josuegalre.mando.crypto.TrustedDevice
import io.github.josuegalre.mando.features.battery.BatteryState
import io.github.josuegalre.mando.features.hotspot.HotspotState
import io.github.josuegalre.mando.features.settings.Feature
import io.github.josuegalre.mando.features.settings.FeatureSettings
import io.github.josuegalre.mando.protocol.DeviceType
import io.github.josuegalre.mando.transport.ConnectionState
import io.github.josuegalre.mando.transport.Connectivity
import io.github.josuegalre.mando.transport.DeviceConnectivity
import io.github.josuegalre.mando.ui.theme.warningInk

@Composable
fun GossipHome(
    devices: List<TrustedDevice>,
    selectedId: String?,
    onSelect: (String) -> Unit,
    connectionState: ConnectionState,
    directDeviceIds: Set<String>,
    meshDeviceIds: Set<String>,
    relayedDeviceIds: Set<String>,
    nearbyDeviceIds: Set<String>,
    batteryStates: Map<String, BatteryState>,
    ringingPeers: Set<String>,
    hotspotFor: (deviceId: String) -> HotspotState?,
    myDeviceType: DeviceType,
    paused: Boolean,
    onTogglePause: () -> Unit,
    permissionHint: String?,
    onToggleRing: (deviceId: String) -> Unit,
    onTrackpad: (TrustedDevice, keyboard: Boolean) -> Unit,
    onSendFiles: (String) -> Unit,
    onMirror: (deviceId: String, deviceName: String) -> Unit,
    onRequestHotspot: (deviceId: String, enable: Boolean) -> Unit,
    onOpen: (SettingsPage) -> Unit,
    onPairNewDevice: () -> Unit,
    onForget: (deviceId: String) -> Unit,
    onSetFallbackHost: (deviceId: String, fallbackHost: String?) -> Unit,
    onSetLockOnLeave: (deviceId: String, enabled: Boolean) -> Unit
) {
    fun reach(id: String) = DeviceConnectivity.classify(id, directDeviceIds, meshDeviceIds, relayedDeviceIds)
    val target = devices.firstOrNull { it.deviceId == selectedId }
        ?: devices.firstOrNull { it.deviceType == DeviceType.MAC && reach(it.deviceId) != Connectivity.NONE }
        ?: devices.firstOrNull { reach(it.deviceId) != Connectivity.NONE }
        ?: devices.firstOrNull { it.deviceType == DeviceType.MAC }
        ?: devices.firstOrNull()
    var settingsForId by remember { mutableStateOf<String?>(null) }
    val colors = MaterialTheme.colorScheme
    val disabled by FeatureSettings.getInstance(LocalContext.current).disabled.collectAsState()
    val height = (LocalConfiguration.current.screenHeightDp * 0.30f).dp.coerceIn(192.dp, 300.dp)
    Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).padding(top = 6.dp, bottom = 20.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_tile_mando), null, Modifier.size(28.dp), tint = colors.primary)
                Text(stringResource(R.string.app_name), Modifier.padding(start = 6.dp).weight(1f),
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                TextButton(onClick = onTogglePause) {
                    Icon(if (paused) Icons.Default.PlayArrow else Icons.Default.Pause, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (paused) "Resume sync" else "Pause sync")
                }
                IconButton(onClick = { onOpen(SettingsPage.ROOT) }) { Icon(Icons.Default.Settings, "Settings") }
            }
            Spacer(Modifier.height(18.dp))
            if (target != null) {
                val id = target.deviceId
                val route = reach(id)
                val online = route != Connectivity.NONE
                val ringing = id in ringingPeers
                var choosing by remember { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        Row(Modifier.heightIn(min = 48.dp).clickable(onClickLabel = "Select device") { choosing = true },
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(target.deviceName, Modifier.weight(1f, fill = false), maxLines = 1,
                                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.headlineLarge,
                                fontWeight = FontWeight.SemiBold)
                            Icon(Icons.Default.ExpandMore, null, Modifier.padding(start = 6.dp))
                        }
                        DropdownMenu(choosing, { choosing = false }) {
                            devices.forEach { device ->
                                DropdownMenuItem(
                                    text = { Text(device.deviceName) },
                                    leadingIcon = { Icon(device.deviceType.icon, null) },
                                    trailingIcon = { if (device == target) Icon(Icons.Default.Check, "Selected") },
                                    onClick = { onSelect(device.deviceId); choosing = false }
                                )
                            }
                            DropdownMenuItem(text = { Text("Pair a device") }, leadingIcon = { Icon(Icons.Default.Add, null) },
                                onClick = { choosing = false; onPairNewDevice() })
                        }
                    }
                    IconButton(onClick = { settingsForId = id }) { Icon(Icons.Default.MoreVert, "Device settings") }
                }
                ConnectionLine(route, connectionState, paused, id in nearbyDeviceIds, batteryStates[id])
                Spacer(Modifier.height(20.dp))
                Crossfade(paused, label = "sync") { stopped ->
                    if (stopped) {
                        HomePrompt("Sync paused", "Resume sync", height, onTogglePause)
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            when (target.deviceType) {
                                DeviceType.MAC -> TrackpadCard(online, height) { onTrackpad(target, it) }
                                DeviceType.ANDROID_PHONE, DeviceType.ANDROID_TABLET -> {
                                    RemoteAction("Mirror screen", Icons.Default.Cast, route == Connectivity.DIRECT) {
                                        onMirror(id, target.deviceName)
                                    }
                                    if (target.deviceType == DeviceType.ANDROID_PHONE) hotspotFor(id)?.let {
                                        RemoteAction(if (it.enabled) "Stop hotspot" else "Start hotspot",
                                            Icons.Default.WifiTethering, Feature.HOTSPOT !in disabled) {
                                            onRequestHotspot(id, !it.enabled)
                                        }
                                    }
                                }
                                DeviceType.WINDOWS, DeviceType.LINUX -> Unit
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                RemoteAction("Send files", Icons.Default.UploadFile, route == Connectivity.DIRECT,
                                    Modifier.weight(1f)) { onSendFiles(id) }
                                RemoteAction(if (ringing) "Stop" else "Ring",
                                    if (ringing) Icons.Default.Stop else Icons.Default.NotificationsActive,
                                    online && Feature.FIND_DEVICE !in disabled, Modifier.weight(1f)) { onToggleRing(id) }
                            }
                            if (online && route != Connectivity.DIRECT) {
                                Text("Sending files needs a direct connection.", style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant)
                            }
                        }
                    }
                }
            } else if (paused) {
                HomePrompt("Sync paused", "Resume sync", height, onTogglePause)
            } else {
                HomePrompt("Connect your first device", "Pair a device", height, onPairNewDevice)
            }
            val localName = when {
                Build.MODEL.startsWith("Pixel") -> "This Pixel"
                myDeviceType == DeviceType.ANDROID_PHONE -> "This phone"
                else -> "This tablet"
            }
            Text(localName, Modifier.padding(start = 4.dp, top = 24.dp, bottom = 12.dp),
                style = MaterialTheme.typography.titleMedium, color = colors.onSurfaceVariant)
            SettingsGroup {
                LocalRow("Clipboard history", Icons.Default.ContentPaste) { onOpen(SettingsPage.CLIPBOARD_HISTORY) }
                HorizontalDivider(Modifier.padding(start = 60.dp), color = colors.outlineVariant)
                LocalRow("Permissions", Icons.Default.Shield, permissionHint) { onOpen(SettingsPage.PERMISSIONS) }
                HorizontalDivider(Modifier.padding(start = 60.dp), color = colors.outlineVariant)
                LocalRow("Sync settings", Icons.Default.Tune) { onOpen(SettingsPage.FEATURES) }
            }
        }
    }
    devices.firstOrNull { it.deviceId == settingsForId }?.let { device ->
        DeviceSettingsSheet(
            device = device,
            onSetFallbackHost = onSetFallbackHost,
            showLockOnLeaveToggle = myDeviceType == DeviceType.ANDROID_PHONE && device.deviceType == DeviceType.MAC,
            onSetLockOnLeave = onSetLockOnLeave,
            onForget = { onForget(device.deviceId); settingsForId = null },
            onDismiss = { settingsForId = null }
        )
    }
}

@Composable
private fun ConnectionLine(route: Connectivity, state: ConnectionState, paused: Boolean, nearby: Boolean, battery: BatteryState?) {
    val colors = MaterialTheme.colorScheme
    val label = when {
        paused -> "Sync paused"
        route == Connectivity.DIRECT -> "Connected · Local network"
        route == Connectivity.RELAYED -> "Connected · Relay"
        route == Connectivity.MESH -> "Connected · Mesh"
        state == ConnectionState.HANDSHAKING -> "Connecting…"
        state == ConnectionState.DISCOVERING -> "Searching…"
        else -> "Offline"
    }
    val dot = when {
        paused -> warningInk
        route == Connectivity.NONE -> colors.outline
        else -> colors.primary
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(8.dp).background(dot, CircleShape))
        Text(if (nearby && !paused) "$label · Nearby" else label, Modifier.weight(1f, fill = false),
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        if (battery != null && !paused && route != Connectivity.NONE) {
            Icon(batteryIcon(battery), if (battery.isCharging) "Charging" else null, Modifier.size(18.dp),
                tint = colors.onSurfaceVariant)
            Text("${battery.level}%", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun HomePrompt(title: String, action: String, height: Dp, onClick: () -> Unit) {
    Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().heightIn(min = height).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(16.dp))
            Button(onClick = onClick) { Text(action) }
        }
    }
}

internal fun Modifier.padDots(ink: Color) = drawBehind {
    val spacing = 18.dp.toPx()
    val dot = ink.copy(alpha = 0.14f)
    val radius = 1.dp.toPx()
    for (x in 0..(size.width / spacing).toInt()) {
        for (y in 0..(size.height / spacing).toInt()) {
            drawCircle(dot, radius, Offset(x * spacing + size.width % spacing / 2, y * spacing + size.height % spacing / 2))
        }
    }
}

@Composable
private fun TrackpadCard(online: Boolean, height: Dp, onOpen: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dark = isSystemInDarkTheme()
    val base = if (!online) colors.surfaceContainer else if (dark) colors.primary else colors.primaryContainer
    val ink = if (!online) colors.onSurfaceVariant else if (dark) colors.onPrimary else colors.onPrimaryContainer
    Box {
        Surface(onClick = { onOpen(false) }, enabled = online, shape = RoundedCornerShape(28.dp),
            color = base, contentColor = ink) {
            Box(Modifier.fillMaxWidth().height(height).padDots(ink)) {
                Icon(painterResource(R.drawable.ic_tile_mando), null, Modifier.align(Alignment.Center).size(68.dp))
                Text("Trackpad", Modifier.align(Alignment.BottomStart).padding(start = 22.dp, bottom = 24.dp, end = 84.dp),
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            }
        }
        Surface(onClick = { onOpen(true) }, enabled = online, shape = RoundedCornerShape(18.dp),
            color = ink, contentColor = base, modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
            Icon(Icons.Default.Keyboard, "Keyboard", Modifier.size(52.dp).padding(12.dp))
        }
    }
}

@Composable
private fun RemoteAction(label: String, icon: ImageVector, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(20.dp), modifier = modifier.fillMaxWidth(),
        color = colors.secondaryContainer, contentColor = colors.onSecondaryContainer.copy(alpha = if (enabled) 1f else 0.5f)) {
        Row(Modifier.heightIn(min = 60.dp).padding(8.dp), horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(22.dp))
            Spacer(Modifier.width(8.dp))
            Text(label, style = MaterialTheme.typography.titleSmall)
        }
    }
}

@Composable
private fun LocalRow(title: String, icon: ImageVector, hint: String? = null, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 64.dp)
        .padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = colors.primary)
        Text(title, Modifier.weight(1f).padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium)
        if (hint != null) Text(hint, style = MaterialTheme.typography.labelMedium, color = warningInk)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.onSurfaceVariant)
    }
}
