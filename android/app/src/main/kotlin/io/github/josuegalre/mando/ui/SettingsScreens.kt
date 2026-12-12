// Modified for Mando from vmd1/gossip.
package io.github.josuegalre.mando.ui

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import io.github.josuegalre.mando.BuildConfig
import io.github.josuegalre.mando.R
import io.github.josuegalre.mando.features.clipboard.ClipboardHistoryStore
import io.github.josuegalre.mando.features.notifications.NotificationForwardSettings
import io.github.josuegalre.mando.features.settings.Feature
import io.github.josuegalre.mando.features.settings.FeatureSettings
import io.github.josuegalre.mando.service.MandoControl
import io.github.josuegalre.mando.service.MandoTileService
import io.github.josuegalre.mando.ui.theme.Accent
import io.github.josuegalre.mando.ui.theme.ThemeSettings
import io.github.josuegalre.mando.ui.theme.warningInk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class SettingsPage {
    ROOT, DEVICES, NOTIFICATIONS, NOTIFICATION_APPS, FEATURES, RELAY, HOTSPOT, CLIPBOARD_HISTORY, MESSAGES, PERMISSIONS
}

/** Shared chrome for every Settings page: a back arrow + title, then [content]. Set [scroll] to
 *  `false` when the content brings its own scrolling list (e.g. [NotificationAppsContent]). */
@Composable
fun SettingsPageScaffold(
    title: String,
    onBack: () -> Unit,
    scroll: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    Scaffold { padding ->
        Box(Modifier.fillMaxSize().padding(padding).imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 600.dp).fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconButton(onClick = onBack, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                    Text(title, style = MaterialTheme.typography.headlineSmallEmphasized)
                }
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth()
                        .then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    content = content
                )
            }
        }
    }
}

@Composable
internal fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    // Clip the outside once so optional rows don't need to know their position in the group.
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap), content = content)
}

@Composable
fun SettingsMenuRow(
    title: String, subtitle: String? = null, icon: ImageVector? = null, hint: String? = null, onClick: () -> Unit
) {
    SegmentedListItem(
        onClick = onClick,
        modifier = Modifier.heightIn(min = if (subtitle == null) 64.dp else 76.dp),
        shapes = ListItemDefaults.shapes(shape = MaterialTheme.shapes.small),
        colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        leadingContent = icon?.let { image -> { SettingsIcon(image) } },
        supportingContent = (hint ?: subtitle)?.let { text ->
            { Text(text, color = if (hint != null) warningInk else LocalContentColor.current) }
        },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) }
    ) { Text(title, style = MaterialTheme.typography.titleMedium) }
}

@Composable
internal fun SettingsIcon(icon: ImageVector) {
    val colors = MaterialTheme.colorScheme
    Icon(icon, null, Modifier.size(40.dp).background(colors.secondaryContainer, MaterialTheme.shapes.medium)
        .padding(9.dp), tint = colors.onSecondaryContainer)
}

@Composable
internal fun SettingSwitch(
    title: String, detail: String, checked: Boolean, onChecked: (Boolean) -> Unit, onConfigure: (() -> Unit)? = null
) {
    val action = if (onConfigure == null) Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChecked)
        else Modifier.clickable(onClick = onConfigure)
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceContainer)
        .then(action).padding(start = 16.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (onConfigure != null) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.padding(end = 12.dp))
        }
        Switch(checked, if (onConfigure != null) onChecked else null,
            modifier = if (onConfigure != null) Modifier.semantics { contentDescription = title } else Modifier)
    }
}

@Composable
internal fun AppSettings(control: MandoControl, onOpen: (SettingsPage) -> Unit) {
    val context = LocalContext.current
    val quiet by control.quiet.collectAsState()
    val macControls by control.macControls.collectAsState()
    val phoneFiles by control.phoneFiles.collectAsState()
    val themes = ThemeSettings.getInstance(context)
    val accent by themes.accent.collectAsState()
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(24.dp))) {
        Text("Theme · ${accent.label}", Modifier.padding(start = 18.dp, top = 14.dp), style = MaterialTheme.typography.titleMediumEmphasized)
        Row(Modifier.fillMaxWidth().padding(10.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
            Accent.entries.forEach { option ->
                val brush = if (option == Accent.SYSTEM) {
                    Brush.sweepGradient(listOf(Accent.MINT.color, Accent.BLUE.color, Accent.PURPLE.color, Accent.ORANGE.color, Accent.MINT.color))
                } else SolidColor(option.color)
                val selected = option == accent
                val radius by androidx.compose.animation.core.animateDpAsState(
                    if (selected) 12.dp else 20.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "accent")
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(radius + 4.dp))
                    .selectable(selected, role = Role.RadioButton) { themes.setAccent(option) }
                    .semantics { contentDescription = "${option.label} theme" }.padding(4.dp)
                    .background(brush, RoundedCornerShape(radius)), contentAlignment = Alignment.Center) {
                    if (selected) Icon(Icons.Default.Check, null, Modifier.size(24.dp), tint = option.ink)
                }
            }
        }
    }
    SettingsGroup {
        SettingsMenuRow("Devices & pairing", "Manage devices or add one", Icons.Default.Devices) { onOpen(SettingsPage.DEVICES) }
        SettingsMenuRow("Sync settings", "Choose what this device shares", Icons.Default.Tune) { onOpen(SettingsPage.FEATURES) }
        SettingsMenuRow("Permissions", "Access and background activity", Icons.Default.Shield) { onOpen(SettingsPage.PERMISSIONS) }
        SettingsMenuRow("Relay", "Connect across networks", Icons.Default.Dns) { onOpen(SettingsPage.RELAY) }
    }
    SettingsGroup {
        SettingSwitch("Quiet notification", "Hide the sync icon from the status bar", quiet, control::setQuiet)
        SettingSwitch("Mac controls", "Add playback and volume buttons to the sync notification", macControls, control::setMacControls)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            SettingSwitch("Files on your Mac", "Browse shared storage in Finder, read-only", phoneFiles, { on ->
                control.setPhoneFiles(on)
                if (on && !android.os.Environment.isExternalStorageManager()) {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            android.net.Uri.parse("package:${context.packageName}")))
                    }.onFailure {
                        android.widget.Toast.makeText(context, "Allow all files access in Android settings", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            })
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val appName = stringResource(R.string.app_name)
            SettingsMenuRow("Quick Settings tile", "Pause or resume sync from Quick Settings") {
                context.getSystemService(StatusBarManager::class.java)?.requestAddTileService(
                    ComponentName(context, MandoTileService::class.java), appName,
                    android.graphics.drawable.Icon.createWithResource(context, R.drawable.ic_tile_mando), context.mainExecutor
                ) { }
            }
        }
    }
    Text("Mando ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth(),
        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
}

@Composable
private fun BackgroundHealthContent() {
    val context = LocalContext.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var exempt by remember { mutableStateOf(BackgroundHealth.isBatteryExempt(context)) }
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) exempt = BackgroundHealth.isBatteryExempt(context)
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    if (!exempt) {
        SettingsGroup {
            SettingsMenuRow("Background activity", "Allow Mando to sync while the screen is off") {
                BackgroundHealth.requestBatteryExemption(context)
            }
        }
    }
    if (BackgroundHealth.isSamsung()) {
        Text(
            "In Battery → Background usage limits, keep Mando out of Sleeping apps and Deep sleeping apps.",
            style = MaterialTheme.typography.bodySmall
        )
        TextButton(onClick = { BackgroundHealth.openBatterySettings(context) }) { Text("Open battery settings") }
    }
}

/** Settings → Features: one on/off switch per feature for *this* device (all on by default). Turning
 *  one off makes this device stop sending and receiving it entirely — see [FeatureSettings]. */
@Composable
fun ColumnScope.FeatureTogglesContent(
    settings: FeatureSettings,
    isPhone: Boolean = true,
    onConfigure: (SettingsPage) -> Unit = {}
) {
    val context = LocalContext.current
    val disabled by settings.disabled.collectAsState()
    val messages = remember { io.github.josuegalre.mando.features.messages.MessagesSettings.getInstance(context) }
    val messagesOn by messages.enabled.collectAsState()
    val history = remember { ClipboardHistoryStore.getInstance(context) }
    val historyOn by history.enabled.collectAsState()
    val screenOff = remember { io.github.josuegalre.mando.features.screenmirror.ScreenOffMirrorSettings.getInstance(context) }
    val screenOffOn by screenOff.enabled.collectAsState()
    var confirmDisable by rememberSaveable { mutableStateOf(false) }
    Text(
        "These switches apply to this device across all pairings.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    @Composable
    fun FeatureRow(feature: Feature, page: SettingsPage? = null) {
        SettingSwitch(feature.title, feature.detail, feature !in disabled, { settings.setEnabled(feature, it) },
            if (page != null) ({ onConfigure(page) }) else null)
    }
    Text("Sharing", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    SettingsGroup {
        FeatureRow(Feature.CLIPBOARD)
        SettingSwitch("Clipboard history", "Keep copies and favorites on this device only.", historyOn, {
            if (it || history.entries.value.isEmpty()) history.setEnabled(it) else confirmDisable = true
        }) { onConfigure(SettingsPage.CLIPBOARD_HISTORY) }
        FeatureRow(Feature.NOTIFICATIONS, if (isPhone) SettingsPage.NOTIFICATIONS else null)
        if (isPhone) {
            SettingSwitch("Messages", "Let your paired Mac read and send SMS.", messagesOn, messages::setEnabled) {
                onConfigure(SettingsPage.MESSAGES)
            }
        }
        FeatureRow(Feature.DND)
        FeatureRow(Feature.BATTERY)
    }
    Text("Remote control", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    SettingsGroup {
        FeatureRow(Feature.MEDIA)
        FeatureRow(Feature.UNIVERSAL_CONTROL)
        FeatureRow(Feature.SCREEN_MIRRORING)
        SettingSwitch("Screen-off mirroring", "Keep this screen dark while mirrored. It locks again when mirroring ends.",
            screenOffOn, screenOff::setEnabled)
        if (isPhone) {
            val whileLocked by settings.appWindowsWhileLocked.collectAsState()
            SettingSwitch("Mirror apps while locked", "Let paired devices open apps even when this phone is locked.",
                whileLocked, settings::setAppWindowsWhileLocked)
        }
    }
    Text("Nearby & security", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    SettingsGroup {
        FeatureRow(Feature.FIND_DEVICE)
        FeatureRow(Feature.LOCK_ON_LEAVE)
        if (isPhone) FeatureRow(Feature.HOTSPOT, SettingsPage.HOTSPOT)
    }
    if (confirmDisable) {
        AlertDialog(
            onDismissRequest = { confirmDisable = false },
            title = { Text("Turn off history?") },
            text = { Text("All saved copies, including favorites, will be deleted from this device.") },
            confirmButton = { TextButton(onClick = { history.setEnabled(false); confirmDisable = false }) { Text("Delete and turn off") } },
            dismissButton = { TextButton(onClick = { confirmDisable = false }) { Text("Cancel") } }
        )
    }
}

@Composable
internal fun NotificationSettingsContent(
    hasAccess: Boolean, requestAccess: () -> Unit,
    canPost: Boolean, requestPost: () -> Unit,
    paused: Boolean, resume: () -> Unit,
    openApps: () -> Unit, sendTest: () -> Unit
) {
    val context = LocalContext.current
    val features = FeatureSettings.getInstance(context)
    val disabled by features.disabled.collectAsState()
    val enabled = Feature.NOTIFICATIONS !in disabled
    val blocked by NotificationForwardSettings.getInstance(context).blocked.collectAsState()
    if (!hasAccess) {
        SettingsGroup {
            SettingsMenuRow("Allow notification access", "Let Mando read alerts from the apps you choose", onClick = requestAccess)
        }
    }
    SettingsGroup {
        SettingSwitch("Sync notifications", when {
            enabled && !hasAccess -> "Access required to forward alerts."
            enabled && paused -> "Sync is paused."
            else -> "Share alerts and replies with paired devices."
        }, enabled,
            { features.setEnabled(Feature.NOTIFICATIONS, it) })
        SettingsMenuRow("Forwarded apps", when (blocked.size) {
            0 -> "All apps allowed"
            1 -> "1 app blocked"
            else -> "${blocked.size} apps blocked"
        }, Icons.Default.Notifications, onClick = openApps)
    }
    when {
        !enabled -> Text("Turn on sync notifications to test forwarding.")
        paused -> SettingsGroup { SettingsMenuRow("Resume sync", "Notification forwarding is paused", onClick = resume) }
        !hasAccess -> Unit
        !canPost -> SettingsGroup {
            SettingsMenuRow("Allow notifications", "Mando needs permission to post a test alert", onClick = requestPost)
        }
        else -> {
            Text("Send a test alert, then check your connected devices.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            PrimaryAction("Send test notification", onClick = sendTest)
        }
    }
}

private data class AppEntry(val packageName: String, val label: String)

private fun loadLaunchableApps(context: android.content.Context): List<AppEntry> {
    val pm = context.packageManager
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(launcher, 0)
        .map { AppEntry(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
        .filter { it.packageName != context.packageName }
        .distinctBy { it.packageName }
        .sortedBy { it.label.lowercase() }
}

/** Settings → Notifications → Apps: pick which apps' notifications this phone forwards. All apps are
 *  on by default; see [NotificationForwardSettings]. */
@Composable
fun ColumnScope.NotificationAppsContent() {
    val context = LocalContext.current
    val settings = remember { NotificationForwardSettings.getInstance(context) }
    val blocked by settings.blocked.collectAsState()
    val apps by produceState<List<AppEntry>?>(null) { value = withContext(Dispatchers.IO) { loadLaunchableApps(context) } }
    var query by rememberSaveable { mutableStateOf("") }

    val all = apps
    if (all == null) {
        Text("Loading apps…", style = MaterialTheme.typography.bodyMedium)
        return
    }
    val shown = if (query.isBlank()) all else all.filter { it.label.contains(query.trim(), ignoreCase = true) }

    OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        placeholder = { Text("Search apps") },
        leadingIcon = { Icon(Icons.Default.Search, null) },
        trailingIcon = if (query.isEmpty()) null else {
            { IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Clear search") } }
        },
        shape = RoundedCornerShape(20.dp),
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "${all.count { it.packageName !in blocked }} of ${all.size} apps allowed",
            modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        TextButton(onClick = { settings.setAllAllowed() }, enabled = blocked.isNotEmpty()) { Text("Allow all") }
    }
    if (shown.isEmpty()) {
        Text(if (all.isEmpty()) "No apps available." else "No matching apps.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        itemsIndexed(shown, key = { _, app -> app.packageName }) { index, app ->
            val allowed = app.packageName !in blocked
            SegmentedListItem(
                shapes = ListItemDefaults.segmentedShapes(index, shown.size),
                modifier = Modifier.toggleable(allowed, role = Role.Switch) { settings.setAllowed(app.packageName, it) },
                leadingContent = { AppIcon(app.packageName) },
                trailingContent = { Switch(checked = allowed, onCheckedChange = null) }
            ) { Text(app.label, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun AppIcon(packageName: String) {
    val pm = LocalContext.current.packageManager
    val bitmap = remember(packageName) {
        runCatching { pm.getApplicationIcon(packageName).toBitmap(96, 96).asImageBitmap() }.getOrNull()
    }
    if (bitmap != null) {
        Image(bitmap = bitmap, contentDescription = null, modifier = Modifier.size(36.dp))
    } else {
        androidx.compose.foundation.layout.Spacer(Modifier.size(36.dp))
    }
}

private enum class HistoryFilter(val title: String) { ALL("All"), IMAGES("Images"), FAVORITES("Favorites") }

@Composable
fun ColumnScope.ClipboardHistoryContent(onCopy: (io.github.josuegalre.mando.features.clipboard.ClipboardHistoryEntry) -> Unit) {
    val store = ClipboardHistoryStore.getInstance(LocalContext.current)
    val enabled by store.enabled.collectAsState()
    val entries by store.entries.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(HistoryFilter.ALL) }
    var confirmClear by remember { mutableStateOf(false) }

    if (!enabled) {
        Text("History is off. Turn it on to keep future copies on this device.")
        PrimaryAction("Turn on history") { store.setEnabled(true) }
        return
    }
    OutlinedTextField(
        value = query, onValueChange = { query = it }, placeholder = { Text("Search clipboard") },
        leadingIcon = { Icon(Icons.Default.Search, null) }, shape = RoundedCornerShape(20.dp),
        singleLine = true, modifier = Modifier.fillMaxWidth()
    )
    Row(Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        HistoryFilter.entries.forEach { option ->
            ToggleButton(checked = filter == option, onCheckedChange = { filter = option },
                shapes = when (option) {
                    HistoryFilter.ALL -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    HistoryFilter.IMAGES -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    HistoryFilter.FAVORITES -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                }) { Text(option.title) }
        }
    }
    val shown = remember(entries, query, filter) {
        val matches = store.filtered(query)
        when (filter) {
            HistoryFilter.ALL -> matches
            HistoryFilter.IMAGES -> matches.filter { it.isImage }
            HistoryFilter.FAVORITES -> matches.filter { it.pinned }
        }
    }
    LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (shown.isEmpty()) item {
            Text(when {
                entries.isEmpty() -> "Text and images you copy will appear here."
                query.isNotBlank() -> "No matches"
                filter == HistoryFilter.FAVORITES -> "Tap the star on a copy to save a favorite."
                else -> "No images yet"
            }, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(shown, key = { it.id }) { entry ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
                .clickable(onClickLabel = "Copy") { onCopy(entry) }.padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (entry.isImage) {
                        val thumb by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null) {
                            value = withContext(Dispatchers.IO) {
                                store.imageBytes(entry)?.let { bytes ->
                                    val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 }
                                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
                                }
                            }
                        }
                        Box(Modifier.size(width = 160.dp, height = 96.dp).clip(RoundedCornerShape(12.dp))) {
                            val image = thumb
                            if (image == null) Text(entry.text) else Image(image, entry.text, Modifier.fillMaxSize())
                        }
                    } else Text(entry.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(
                        (if (entry.remote) "From another device · " else "") +
                            android.text.format.DateUtils.getRelativeTimeSpanString(entry.date),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { store.togglePin(entry.id) }) {
                    Icon(if (entry.pinned) Icons.Default.Star else Icons.Default.StarBorder,
                        if (entry.pinned) "Remove from favorites" else "Add to favorites", tint = MaterialTheme.colorScheme.primary)
                }
                IconButton(onClick = { store.remove(entry.id) }) {
                    Icon(Icons.Default.DeleteOutline, "Delete", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Saved on this device", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = { confirmClear = true }, enabled = entries.isNotEmpty()) { Text("Clear all (${entries.size})") }
    }
    if (confirmClear) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Delete all clipboard history?") },
            text = { Text("This includes favorites.") },
            confirmButton = { TextButton(onClick = { store.clear(); confirmClear = false }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } }
        )
    }
}

/** Messages permissions and status. Contacts are optional; SMS access is required. */
@Composable
fun ColumnScope.MessagesSettingsContent() {
    val context = LocalContext.current
    val settings = remember { io.github.josuegalre.mando.features.messages.MessagesSettings.getInstance(context) }
    val enabled by settings.enabled.collectAsState()
    val sms = arrayOf(android.Manifest.permission.READ_SMS, android.Manifest.permission.SEND_SMS)
    val contacts = android.Manifest.permission.READ_CONTACTS
    fun allowed(permission: String) = context.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
    var granted by remember { mutableStateOf(sms.all(::allowed)) }
    var names by remember { mutableStateOf(allowed(contacts)) }
    fun refresh() {
        granted = sms.all(::allowed)
        names = allowed(contacts)
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) refresh()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var denied by rememberSaveable { mutableStateOf(false) }
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { result -> refresh(); denied = result.values.any { !it } }

    SettingsGroup {
        if (!granted || (enabled && !names)) {
            SettingsMenuRow(if (!granted) "Allow SMS access" else "Show contact names",
                if (!granted) "Let Mando read and send texts on this phone" else "Optional · Show names instead of phone numbers") {
                if (denied) {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${context.packageName}")))
                } else launcher.launch(if (granted) arrayOf(contacts) else sms)
            }
        }
        SettingSwitch("Messages on Mac", if (enabled && !granted) "Waiting for SMS access."
            else "Let your paired Mac read conversations and send SMS through this phone.", enabled, settings::setEnabled)
    }
    if (enabled && granted) Text("Open Messages from the Mando menu on your Mac.", style = MaterialTheme.typography.titleMedium)
    Text("Messages are encrypted between your devices. MMS and RCS aren’t supported.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** One thing Gossip needs from Android: what it is for, and whether it's allowed or the way to allow it. */
data class PermissionItem(
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val title: String,
    val detail: String,
    val granted: Boolean,
    val actionLabel: String = "Enable",
    /** `null` when there is nothing to do from here (say, Shizuku not installed). */
    val onEnable: (() -> Unit)?
)

/** Settings → Permissions as a checklist: every item with its state, the missing ones with their button. */
@Composable
fun ColumnScope.PermissionChecklist(items: List<PermissionItem>) {
    Text("Allow access for the features you use.", style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    BoxWithConstraints {
        val stack = maxWidth < 328.dp || LocalDensity.current.fontScale > 1.25f
        SettingsGroup {
            items.sortedBy { it.granted || it.onEnable == null }.forEach { item ->
                PermissionRow(item, stack)
            }
        }
    }
    BackgroundHealthContent()
}

@Composable
private fun PermissionRow(item: PermissionItem, stack: Boolean) {
    val colors = MaterialTheme.colorScheme
    @Composable
    fun Status() {
        when {
            item.granted -> Text("Allowed", style = MaterialTheme.typography.labelLarge, color = colors.primary)
            item.onEnable != null -> FilledTonalButton(onClick = item.onEnable, shapes = ButtonDefaults.shapes()) {
                Text(item.actionLabel)
            }
            else -> Text("Unavailable", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
        }
    }
    Row(Modifier.fillMaxWidth().background(colors.surfaceContainer, MaterialTheme.shapes.small)
        .padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = if (stack) Alignment.Top else Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(item.icon, contentDescription = null, tint = when {
            item.granted -> colors.primary
            item.onEnable != null -> warningInk
            else -> colors.onSurfaceVariant
        })
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(item.title, style = MaterialTheme.typography.titleMedium)
            Text(item.detail, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            if (stack) Status()
        }
        if (!stack) Status()
    }
}
