package io.github.josuegalre.mando.ui

import android.os.Build
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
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
    onDeviceSettings: (String) -> Unit
) {
    fun reach(id: String) = DeviceConnectivity.classify(id, directDeviceIds, meshDeviceIds, relayedDeviceIds)
    val target = devices.firstOrNull { it.deviceId == selectedId }
        ?: devices.firstOrNull { it.deviceType == DeviceType.MAC && reach(it.deviceId) != Connectivity.NONE }
        ?: devices.firstOrNull { reach(it.deviceId) != Connectivity.NONE }
        ?: devices.firstOrNull { it.deviceType == DeviceType.MAC }
        ?: devices.firstOrNull()
    val colors = MaterialTheme.colorScheme
    val disabled by FeatureSettings.getInstance(LocalContext.current).disabled.collectAsState()
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        val wide = maxWidth >= 840.dp
        val compact = maxWidth < 360.dp || LocalDensity.current.fontScale > 1.25f
        val height = (maxHeight * if (wide) 0.44f else 0.31f).coerceIn(192.dp, if (wide) 400.dp else 320.dp)
        Column(
            Modifier.widthIn(max = if (wide) 1040.dp else 600.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).padding(top = 6.dp, bottom = 20.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_tile_mando), null, Modifier.size(28.dp), tint = colors.primary)
                Text(stringResource(R.string.app_name), Modifier.padding(start = 6.dp).weight(1f),
                    style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!paused) {
                    if (compact) {
                        FilledTonalIconButton(onClick = onTogglePause, shapes = IconButtonDefaults.shapes()) {
                            Icon(Icons.Default.Pause, "Pause sync")
                        }
                    } else {
                        FilledTonalButton(onClick = onTogglePause, shapes = ButtonDefaults.shapes(),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                            Icon(Icons.Default.Pause, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Pause sync")
                        }
                    }
                }
                IconButton(onClick = { onOpen(SettingsPage.ROOT) }, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Default.Settings, "Settings")
                }
            }
            Spacer(Modifier.height(18.dp))
            @Composable
            fun Remote() {
                if (target == null) {
                    if (paused) HomePrompt("Sync paused", "Resume sync", height, onTogglePause)
                    else HomePrompt("Connect your first device", "Pair a device", height) { onOpen(SettingsPage.DEVICES) }
                    return
                }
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
                                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.displaySmallEmphasized)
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
                                onClick = { choosing = false; onOpen(SettingsPage.DEVICES) })
                        }
                    }
                    FilledTonalIconButton(onClick = { onDeviceSettings(id) }, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.Default.MoreVert, "Device settings")
                    }
                }
                ConnectionLine(route, connectionState, paused, id in nearbyDeviceIds, batteryStates[id])
                Spacer(Modifier.height(20.dp))
                Crossfade(paused, animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(), label = "sync") { stopped ->
                    if (stopped) {
                        HomePrompt("Resume sharing with your devices", "Resume sync", height, onTogglePause)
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
                            Row(Modifier.height(IntrinsicSize.Min),
                                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                                RemoteAction("Send files", Icons.Default.UploadFile, route == Connectivity.DIRECT,
                                    Modifier.weight(1f).fillMaxHeight(), connectedKeyShape(0, 2)) { onSendFiles(id) }
                                RemoteAction(if (ringing) "Stop" else "Ring",
                                    if (ringing) Icons.Default.Stop else Icons.Default.NotificationsActive,
                                    online && Feature.FIND_DEVICE !in disabled, Modifier.weight(1f).fillMaxHeight(), connectedKeyShape(1, 2),
                                    active = ringing) { onToggleRing(id) }
                            }
                            if (online && route != Connectivity.DIRECT) {
                                Text("Sending files needs a direct connection.", style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
            if (wide) {
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Column(Modifier.weight(1.5f)) { Remote() }
                    Column(Modifier.weight(1f)) { LocalControls(myDeviceType, permissionHint, onOpen) }
                }
            } else {
                Remote()
                Spacer(Modifier.height(24.dp))
                LocalControls(myDeviceType, permissionHint, onOpen)
            }
        }
    }
}

@Composable
private fun LocalControls(type: DeviceType, permissionHint: String?, onOpen: (SettingsPage) -> Unit) {
    val localName = when {
        Build.MODEL.startsWith("Pixel") -> "This Pixel"
        type == DeviceType.ANDROID_PHONE -> "This phone"
        else -> "This tablet"
    }
    Text(localName, Modifier.padding(start = 4.dp, bottom = 12.dp),
        style = MaterialTheme.typography.titleMediumEmphasized, color = MaterialTheme.colorScheme.primary)
    SettingsGroup {
        SettingsMenuRow("Clipboard history", icon = Icons.Default.ContentPaste) { onOpen(SettingsPage.CLIPBOARD_HISTORY) }
        SettingsMenuRow("Permissions", icon = Icons.Default.Shield, hint = permissionHint) { onOpen(SettingsPage.PERMISSIONS) }
        SettingsMenuRow("Sync settings", icon = Icons.Default.Tune) { onOpen(SettingsPage.FEATURES) }
    }
}

internal fun connectionLabel(route: Connectivity, paused: Boolean, state: ConnectionState = ConnectionState.DISCONNECTED) =
    when {
        paused -> "Sync paused"
        route == Connectivity.DIRECT -> "Connected · Local network"
        route == Connectivity.RELAYED -> "Connected · Relay"
        route == Connectivity.MESH -> "Connected · Mesh"
        state == ConnectionState.HANDSHAKING -> "Connecting…"
        state == ConnectionState.DISCOVERING -> "Searching…"
        else -> "Offline"
    }

@Composable
private fun ConnectionLine(route: Connectivity, state: ConnectionState, paused: Boolean, nearby: Boolean, battery: BatteryState?) {
    val colors = MaterialTheme.colorScheme
    val label = connectionLabel(route, paused, state)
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
    Surface(shape = MaterialTheme.shapes.extraLargeIncreased, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().heightIn(min = height).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            MandoCursor(Modifier.size(80.dp))
            Spacer(Modifier.height(16.dp))
            Text(title, style = MaterialTheme.typography.headlineSmallEmphasized,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Spacer(Modifier.height(16.dp))
            PrimaryAction(action, onClick = onClick)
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
    val motion = MaterialTheme.motionScheme
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.88f else 1f, motion.fastSpatialSpec(), label = "cursor")
    val base by animateColorAsState(if (online) colors.primaryContainer else colors.surfaceContainer,
        motion.fastEffectsSpec(), label = "pad")
    val ink = if (online) colors.onPrimaryContainer else colors.onSurfaceVariant
    Box {
        Surface(onClick = { onOpen(false) }, enabled = online, interactionSource = interactions,
            shape = MaterialTheme.shapes.extraExtraLarge, color = base, contentColor = ink) {
            Column(Modifier.fillMaxWidth().heightIn(min = height).padDots(ink).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceBetween) {
                Box(Modifier.height(height - 88.dp), contentAlignment = Alignment.Center) {
                    MandoCursor(Modifier.size(height * 0.43f).graphicsLayer { scaleX = scale; scaleY = scale },
                        if (online) colors.primary else colors.surfaceContainerHighest, if (online) colors.onPrimary else ink)
                }
                Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 8.dp, end = 96.dp),
                    contentAlignment = Alignment.CenterStart) {
                    Text("Trackpad", style = MaterialTheme.typography.headlineSmallEmphasized)
                }
            }
        }
        FilledIconButton(onClick = { onOpen(true) }, enabled = online,
            shapes = IconButtonDefaults.shapes(IconButtonDefaults.mediumRoundShape, IconButtonDefaults.mediumPressedShape),
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp).size(84.dp, 56.dp)) {
            Icon(Icons.Default.Keyboard, "Keyboard", Modifier.size(28.dp))
        }
    }
}

@Composable
private fun RemoteAction(
    label: String, icon: ImageVector, enabled: Boolean, modifier: Modifier = Modifier,
    shapes: ButtonShapes = ButtonDefaults.shapesFor(ButtonDefaults.MediumContainerHeight),
    active: Boolean = false, onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    FilledTonalButton(onClick = onClick, enabled = enabled, shapes = shapes,
        modifier = modifier.fillMaxWidth().heightIn(min = ButtonDefaults.MediumContainerHeight),
        contentPadding = PaddingValues(12.dp),
        colors = if (active) ButtonDefaults.filledTonalButtonColors(colors.primary, colors.onPrimary)
            else ButtonDefaults.filledTonalButtonColors()) {
        Icon(icon, null, Modifier.size(22.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.titleMediumEmphasized)
    }
}
