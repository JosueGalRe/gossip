// Modified for Mando from vmd1/gossip.
package io.github.josuegalre.mando.ui

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.josuegalre.mando.crypto.IdentityKeyStore
import io.github.josuegalre.mando.crypto.TrustedDevicesStore
import io.github.josuegalre.mando.features.filetransfer.FileTransferHolder
import io.github.josuegalre.mando.features.hotspot.ShizukuManager
import io.github.josuegalre.mando.features.proximity.LockOnLeaveManager
import io.github.josuegalre.mando.features.settings.Feature
import io.github.josuegalre.mando.features.settings.FeatureSettings
import io.github.josuegalre.mando.onboarding.OnboardingActivity
import io.github.josuegalre.mando.onboarding.OnboardingPreferences
import io.github.josuegalre.mando.pairing.CodePairActivity
import io.github.josuegalre.mando.pairing.PairingMethods
import io.github.josuegalre.mando.pairing.QRScanActivity
import io.github.josuegalre.mando.pairing.ShowQrActivity
import io.github.josuegalre.mando.protocol.DeviceType
import io.github.josuegalre.mando.protocol.detectDeviceType
import io.github.josuegalre.mando.service.SyncForegroundService
import io.github.josuegalre.mando.transport.ConnectionState
import io.github.josuegalre.mando.transport.DeviceConnectivity
import io.github.josuegalre.mando.transport.TransportManagerHolder
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.DoNotDisturbOn
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.Icons

/**
 * Mando's remote and local settings. Starts and binds the foreground sync service.
 */
class MainActivity : ComponentActivity() {

    /** A plain `var` here would never trigger recomposition when the async service
     *  bind completes: `connectionStateProvider`/etc. below are plain lambdas whose
     *  body only re-runs when something they read is observed Compose state, and a
     *  raw property mutation outside Compose's snapshot system doesn't count. That
     *  left every screen permanently showing whatever it captured at first
     *  composition (near-certainly `null`/disconnected, since `bindService` is
     *  async and its callback fires after `setContent` has already composed once) —
     *  this is why the UI could show "disconnected" forever even once the real
     *  transport connected. Compose state fixes it at the source. */
    private var boundService by androidx.compose.runtime.mutableStateOf<SyncForegroundService?>(null)
    private var serviceConnection: ServiceConnection? = null
    private var serviceBound = false
    private val mandoControl by lazy { io.github.josuegalre.mando.service.MandoControl.getInstance(applicationContext) }

    private val requestNotificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            notificationPermissionGranted = granted
        }

    // Posting sync status and alerts is separate from reading notifications to mirror them.
    private var notificationPermissionGranted by androidx.compose.runtime.mutableStateOf(true)

    private val requestBluetoothPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            if (results.values.all { it }) {
                boundService?.bleProximityMonitor()?.let { monitor ->
                    monitor.rebuildFingerprintMap()
                    monitor.start()
                }
            }
            bluetoothPermissionGranted = results.values.all { it }
        }

    private var bluetoothPermissionGranted by androidx.compose.runtime.mutableStateOf(false)

    private var deviceAdminActive by androidx.compose.runtime.mutableStateOf(false)

    private val requestDeviceAdmin =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            deviceAdminActive = isDeviceAdminActive(this)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The home screen's background runs under the status and navigation bars.
        enableEdgeToEdge()

        if (!OnboardingPreferences(applicationContext).isCompleted) {
            startActivity(Intent(this, OnboardingActivity::class.java))
            finish()
            return
        }

        val serviceIntent = Intent(this, SyncForegroundService::class.java)

        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                boundService = (binder as? SyncForegroundService.LocalBinder)?.service()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                boundService = null
            }
        }
        serviceConnection = connection
        // Running unless paused (from here, the notification, the tile or the widget): a bound service can't stop, so
        // a pause also lets go of it here, and a resume starts and binds it again.
        lifecycleScope.launch {
            mandoControl.status.map { it.paused }.distinctUntilChanged().collect { paused ->
                if (paused) {
                    if (serviceBound) runCatching { unbindService(connection) }
                    serviceBound = false
                    boundService = null
                } else {
                    runCatching { androidx.core.content.ContextCompat.startForegroundService(this@MainActivity, serviceIntent) }
                    if (!serviceBound) serviceBound = bindService(serviceIntent, connection, Context.BIND_AUTO_CREATE)
                }
            }
        }

        val trustedDevicesStore = TrustedDevicesStore.getInstance(applicationContext)
        val myDeviceType = detectDeviceType(applicationContext)

        setContent {
            io.github.josuegalre.mando.ui.theme.ConnectTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    ConnectHomeScreen(
                        connectionStateProvider = { boundService?.transportManager()?.connectionState },
                        mandoControl = mandoControl,
                        shizukuStateProvider = { boundService?.shizukuManager()?.state },
                        onRequestShizuku = { boundService?.shizukuManager()?.requestPermission() },
                        trustedDevicesStore = trustedDevicesStore,
                        onPairNewDevice = {
                            startActivity(Intent(this@MainActivity, QRScanActivity::class.java))
                        },
                        onShowQrToPair = {
                            startActivity(Intent(this@MainActivity, ShowQrActivity::class.java))
                        },
                        onRunSetupAgain = {
                            startActivity(Intent(this@MainActivity, OnboardingActivity::class.java))
                        },
                        isNotificationAccessGranted = { isNotificationListenerEnabled(this@MainActivity) },
                        onEnableNotificationAccess = {
                            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        },
                        onSendTestNotification = { postTestNotification() },
                        notificationPermissionGranted = { notificationPermissionGranted },
                        onRequestNotificationPermission = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                                requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                            }
                        },
                        onRequestDndAccess = { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) },
                        rosterGossipManagerProvider = { boundService?.rosterGossipManager() },
                        bluetoothPermissionGranted = { bluetoothPermissionGranted },
                        onRequestBluetoothPermission = { requestBluetoothPermissions.launch(nearbyPermissions()) },
                        nearbyDeviceIdsProvider = { boundService?.bleProximityMonitor()?.nearbyDeviceIds },
                        myDeviceType = myDeviceType,
                        deviceAdminActive = { deviceAdminActive },
                        onRequestDeviceAdmin = {
                            val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, LockOnLeaveManager.adminComponentName(this@MainActivity))
                                putExtra(
                                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                                    "Lets Mando lock this screen when a paired phone leaves Bluetooth range."
                                )
                            }
                            requestDeviceAdmin.launch(intent)
                        },
                        provideHotspotEnabledProvider = { OnboardingPreferences(applicationContext).provideHotspotEnabled },
                        onSetProvideHotspotEnabled = { enabled ->
                            OnboardingPreferences(applicationContext).provideHotspotEnabled = enabled
                            boundService?.bleProximityMonitor()?.setHotspotAvailable(
                                enabled && io.github.josuegalre.mando.features.settings.FeatureSettings.getInstance(applicationContext)
                                    .isEnabled(io.github.josuegalre.mando.features.settings.Feature.HOTSPOT)
                            )
                        },
                        hotspotStatesProvider = { boundService?.hotspotStateManager()?.hotspotStateBySenderId },
                        bleHotspotOnStatesProvider = { boundService?.bleProximityMonitor()?.hotspotOnByDeviceId },
                        onRequestHotspot = { deviceId, enable -> requestHotspot(deviceId, enable) },
                        hotspotOverrides = hotspotOverrides,
                        directDeviceIdsProvider = { boundService?.transportManager()?.connectedDeviceIds },
                        meshDeviceIdsProvider = { boundService?.transportManager()?.meshReachableDeviceIds },
                        relayedDeviceIdsProvider = { boundService?.transportManager()?.relayedDeviceIds },
                        relayStatusProvider = { boundService?.transportManager()?.let { t -> RelayUiState(t.relayStatus, t.relayIdle, t.relayErrorCode) } },
                        batteryStatesProvider = { boundService?.batterySyncManager()?.batteryBySenderId },
                        ringingPeersProvider = { boundService?.ringManager()?.ringingPeers },
                        onToggleRing = { deviceId -> boundService?.ringManager()?.toggleRing(deviceId) }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Skipping a permission during setup must not trigger another prompt on launch.
        notificationPermissionGranted = NotificationManagerCompat.from(this).areNotificationsEnabled()
        bluetoothPermissionGranted = nearbyPermissions().all {
            ContextCompat.checkSelfPermission(this, it) == android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        deviceAdminActive = isDeviceAdminActive(this)
    }

    override fun onDestroy() {
        if (serviceBound) serviceConnection?.let { runCatching { unbindService(it) } }
        activeHotspotConnection?.let { io.github.josuegalre.mando.features.hotspot.HotspotAutoConnect.disconnect(this, it) }
        super.onDestroy()
    }

    /** Network callback for a Wi-Fi connection this device joined via
     *  [io.github.josuegalre.mando.features.hotspot.HotspotAutoConnect] — kept so it can be released
     *  ([io.github.josuegalre.mando.features.hotspot.HotspotAutoConnect.disconnect]) once this device
     *  no longer needs it, rather than holding the connection open forever. Only one at
     *  a time, matching [requestHotspot] only ever having one request in flight. */
    /** The hotspot state the phone itself just confirmed over GATT, per device (state, time ms). The BLE
     *  advertisement bit and the mesh report both lag a real toggle by several seconds, so the icon
     *  trusts this until they catch up — see [PairedDevicesScreen]. */
    private val hotspotOverrides = androidx.compose.runtime.mutableStateMapOf<String, Pair<Boolean, Long>>()

    private var activeHotspotConnection: android.net.ConnectivityManager.NetworkCallback? = null

    /** Sends a signed `hotspot.toggle_request` to [deviceId] over BLE GATT, and on a
     *  successful response carrying credentials, joins that network automatically. See
     *  `docs/ble-hotspot-protocol.md`. Feedback is a plain `Toast` — this is the
     *  feature's first cut of UI, not a polished flow (no persistent "connecting..."
     *  indicator, no retry). */
    private fun requestHotspot(deviceId: String, enable: Boolean) {
        val bluetoothDevice = boundService?.bleProximityMonitor()?.bluetoothDevice(deviceId)
        if (bluetoothDevice == null) {
            android.widget.Toast.makeText(this, "Device is no longer nearby", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val identity = IdentityKeyStore.getInstance(applicationContext)
        val trustedDevicesStore = TrustedDevicesStore.getInstance(applicationContext)
        val client = io.github.josuegalre.mando.features.hotspot.HotspotGattClient(applicationContext, identity, trustedDevicesStore)
        android.widget.Toast.makeText(
            this,
            if (enable) "Requesting hotspot…" else "Requesting hotspot off…",
            android.widget.Toast.LENGTH_SHORT
        ).show()
        lifecycleScope.launch {
            when (val result = client.requestToggle(bluetoothDevice, deviceId, enable = enable)) {
                is io.github.josuegalre.mando.features.hotspot.HotspotGattClient.Result.Failed -> {
                    android.widget.Toast.makeText(this@MainActivity, "Hotspot request failed: ${result.reason}", android.widget.Toast.LENGTH_LONG).show()
                }
                is io.github.josuegalre.mando.features.hotspot.HotspotGattClient.Result.Success -> {
                    hotspotOverrides[deviceId] = result.enabled to System.currentTimeMillis()
                    if (!enable) {
                        val message = if (!result.enabled) "Hotspot turned off" else "That device kept its hotspot on"
                        android.widget.Toast.makeText(this@MainActivity, message, android.widget.Toast.LENGTH_SHORT).show()
                        return@launch
                    }
                    if (!result.enabled) {
                        android.widget.Toast.makeText(this@MainActivity, "That device declined the hotspot request", android.widget.Toast.LENGTH_LONG).show()
                        return@launch
                    }
                    val ssid = result.ssid
                    val passphrase = result.passphrase
                    if (ssid == null || passphrase == null) {
                        android.widget.Toast.makeText(
                            this@MainActivity,
                            "Hotspot is on — connect manually (credentials weren't available to auto-connect)",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                        return@launch
                    }
                    activeHotspotConnection?.let { io.github.josuegalre.mando.features.hotspot.HotspotAutoConnect.disconnect(this@MainActivity, it) }
                    activeHotspotConnection = io.github.josuegalre.mando.features.hotspot.HotspotAutoConnect.connect(applicationContext, ssid, passphrase) { connected ->
                        val message = if (connected) "Connected to $ssid" else "Could not auto-connect to $ssid — connect manually"
                        android.widget.Toast.makeText(this@MainActivity, message, android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    /** Posts a plain local notification (own dedicated channel — distinct from
     *  [SyncForegroundService]'s persistent low-priority sync channel) so the
     *  "Send Test Notification" button has something for
     *  [io.github.josuegalre.mando.features.notifications.NotificationListenerImpl] to actually
     *  pick up and mirror, without needing a real third-party app to trigger one.
     *  Uses a fixed notification ID so repeated taps replace rather than stack. */
    private fun postTestNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val channelId = "connect_test"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(android.app.NotificationManager::class.java)
            val channel = android.app.NotificationChannel(
                channelId,
                "Test notifications",
                android.app.NotificationManager.IMPORTANCE_DEFAULT
            )
            manager.createNotificationChannel(channel)
        }
        val notification = androidx.core.app.NotificationCompat.Builder(this, channelId)
            .setContentTitle("Mando test notification")
            .setContentText("If this shows up on your paired devices, mirroring is working.")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(this).notify(TEST_NOTIFICATION_ID, notification)
    }

    companion object {
        private const val TEST_NOTIFICATION_ID = 2001
    }
}

/** Whether the user has granted this app "Notification access" special access, required
 *  for [io.github.josuegalre.mando.features.notifications.NotificationListenerImpl] to run. This
 *  permission has no runtime-dialog equivalent — it can only be granted from Settings. */
fun isNotificationListenerEnabled(context: Context): Boolean =
    NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

internal fun nearbyPermissions() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
    arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
} else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

/** Whether this app is an active device admin, required for [DevicePolicyManager.lockNow]
 *  in Lock-on-Leave (tablet side — see [LockOnLeaveManager]). Also has no runtime-dialog
 *  equivalent — only the dedicated `ACTION_ADD_DEVICE_ADMIN` system screen grants it. */
fun isDeviceAdminActive(context: Context): Boolean {
    val dpm = context.getSystemService(DevicePolicyManager::class.java)
    return dpm?.isAdminActive(LockOnLeaveManager.adminComponentName(context)) == true
}

// Give each optional flow its own composition group. Binding the service must not shift
// the remembered state of the following collector into this one's slot.
@Composable
internal fun <T> StateFlow<T>?.collectWhileBound(): T? {
    if (this == null) return null
    return collectAsState().value
}

@Composable
fun ConnectHomeScreen(
    connectionStateProvider: () -> kotlinx.coroutines.flow.StateFlow<ConnectionState>?,
    mandoControl: io.github.josuegalre.mando.service.MandoControl,
    shizukuStateProvider: () -> kotlinx.coroutines.flow.StateFlow<io.github.josuegalre.mando.features.hotspot.ShizukuManager.State>? = { null },
    onRequestShizuku: () -> Unit = {},
    trustedDevicesStore: TrustedDevicesStore,
    onPairNewDevice: () -> Unit,
    onShowQrToPair: () -> Unit = {},
    onRunSetupAgain: () -> Unit = {},
    isNotificationAccessGranted: () -> Boolean = { true },
    onEnableNotificationAccess: () -> Unit = {},
    onSendTestNotification: () -> Unit = {},
    notificationPermissionGranted: () -> Boolean = { true },
    onRequestNotificationPermission: () -> Unit = {},
    onRequestDndAccess: () -> Unit = {},
    rosterGossipManagerProvider: () -> io.github.josuegalre.mando.features.trust.RosterGossipManager? = { null },
    bluetoothPermissionGranted: () -> Boolean = { true },
    onRequestBluetoothPermission: () -> Unit = {},
    nearbyDeviceIdsProvider: () -> kotlinx.coroutines.flow.StateFlow<Set<String>>? = { null },
    myDeviceType: DeviceType = DeviceType.ANDROID_PHONE,
    deviceAdminActive: () -> Boolean = { true },
    onRequestDeviceAdmin: () -> Unit = {},
    provideHotspotEnabledProvider: () -> Boolean = { false },
    onSetProvideHotspotEnabled: (Boolean) -> Unit = {},
    hotspotStatesProvider: () -> kotlinx.coroutines.flow.StateFlow<Map<String, io.github.josuegalre.mando.features.hotspot.HotspotState>>? = { null },
    bleHotspotOnStatesProvider: () -> kotlinx.coroutines.flow.StateFlow<Map<String, Boolean>>? = { null },
    onRequestHotspot: (deviceId: String, enable: Boolean) -> Unit = { _, _ -> },
    hotspotOverrides: Map<String, Pair<Boolean, Long>> = emptyMap(),
    directDeviceIdsProvider: () -> kotlinx.coroutines.flow.StateFlow<Set<String>>? = { null },
    meshDeviceIdsProvider: () -> kotlinx.coroutines.flow.StateFlow<Set<String>>? = { null },
    relayedDeviceIdsProvider: () -> kotlinx.coroutines.flow.StateFlow<Set<String>>? = { null },
    relayStatusProvider: () -> RelayUiState? = { null },
    batteryStatesProvider: () -> kotlinx.coroutines.flow.StateFlow<Map<String, io.github.josuegalre.mando.features.battery.BatteryState>>? = { null },
    ringingPeersProvider: () -> kotlinx.coroutines.flow.StateFlow<Set<String>>? = { null },
    onToggleRing: (deviceId: String) -> Unit = {}
) {
    val devices by trustedDevicesStore.devices.collectAsState()
    val connectionState = connectionStateProvider().collectWhileBound() ?: ConnectionState.DISCONNECTED
    var notificationAccessGranted by remember { mutableStateOf(isNotificationAccessGranted()) }

    // Recheck notification access when the user returns from Android Settings.
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    // Asked of the system, not the service: right after a launch the service may not be bound yet, and a false
    // "no access" would put a warning on the home screen.
    val notificationManager = androidx.compose.ui.platform.LocalContext.current.getSystemService(android.app.NotificationManager::class.java)
    var dndAccessGranted by remember { mutableStateOf(notificationManager.isNotificationPolicyAccessGranted) }
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                dndAccessGranted = notificationManager.isNotificationPolicyAccessGranted
                notificationAccessGranted = isNotificationAccessGranted()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Pages have several entry points. Back returns to the one the user actually took.
    var path by rememberSaveable { mutableStateOf(listOf<SettingsPage>()) }
    fun open(page: SettingsPage) { path = path + page }
    fun back() { path = path.dropLast(1) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var settingsForId by rememberSaveable { mutableStateOf<String?>(null) }
    val gossipStatus by mandoControl.status.collectAsState()
    val isPhone = myDeviceType == DeviceType.ANDROID_PHONE
    val shizuku = shizukuStateProvider().collectWhileBound()
    val context = androidx.compose.ui.platform.LocalContext.current
    val openShizuku = {
        context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")?.let(context::startActivity) ?: Unit
    }
    // Keep the recipient fixed while the picker is open, even if the active connection changes.
    var recipient by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val peer = recipient?.let(trustedDevicesStore::getDevice)
        recipient = null
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val send = FileTransferHolder.sendUri
        val connected = TransportManagerHolder.instance?.connectedDeviceIds?.value.orEmpty()
        if (peer == null || peer.deviceId !in connected || mandoControl.isPaused || send == null) {
            android.widget.Toast.makeText(context, "Can't send files. Reconnect and try again.", android.widget.Toast.LENGTH_LONG).show()
        } else {
            scope.launch(kotlinx.coroutines.Dispatchers.IO) { uris.forEach { send(peer.deviceId, it) } }
            android.widget.Toast.makeText(context, "Offering to ${peer.deviceName}", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val permissionItems = buildList {
        if (isPhone) add(PermissionItem(Icons.Default.Notifications, "Notification access", "Share this phone's notifications with your devices", notificationAccessGranted) {
            onEnableNotificationAccess()
            notificationAccessGranted = isNotificationAccessGranted()
        })
        add(PermissionItem(Icons.Default.NotificationsActive, "Show notifications", "Your devices' notifications, rings and alerts", notificationPermissionGranted(), onEnable = onRequestNotificationPermission))
        add(PermissionItem(Icons.Default.DoNotDisturbOn, "Do Not Disturb", "Keep Do Not Disturb in sync with your devices",
            dndAccessGranted, onEnable = onRequestDndAccess))
        add(PermissionItem(Icons.Default.Bluetooth, "Nearby devices", "Lock on leave and Instant Hotspot", bluetoothPermissionGranted(), onEnable = onRequestBluetoothPermission))
        if (!isPhone) add(PermissionItem(Icons.Default.AdminPanelSettings, "Device admin", "Let a paired phone lock this device", deviceAdminActive(), onEnable = onRequestDeviceAdmin))
        if (shizuku != null) add(
            PermissionItem(
                Icons.Default.Terminal, "Shizuku", when (shizuku) {
                    ShizukuManager.State.NOT_AVAILABLE -> "Not installed. Optional for background clipboard, mirroring and Universal Control."
                    ShizukuManager.State.NOT_RUNNING -> "Start Shizuku again after a restart to sync the clipboard in the background."
                    else -> "Background clipboard, mirroring and Universal Control"
                },
                shizuku == ShizukuManager.State.CONNECTED,
                actionLabel = if (shizuku == ShizukuManager.State.NOT_RUNNING) "Start" else "Allow",
                onEnable = when (shizuku) {
                    ShizukuManager.State.NOT_RUNNING -> openShizuku
                    ShizukuManager.State.NOT_CONNECTED -> onRequestShizuku
                    else -> null
                }
            )
        )
    }
    androidx.activity.compose.BackHandler(enabled = path.isNotEmpty(), onBack = ::back)
    @Composable
    fun SettingsScreen(page: SettingsPage) {
        when (page) {
            SettingsPage.ROOT -> SettingsPageScaffold("Settings", onBack = ::back) {
                AppSettings(mandoControl, ::open)
            }

            SettingsPage.DEVICES -> SettingsPageScaffold("Devices & pairing", onBack = ::back) {
                if (gossipStatus.paused) {
                    SettingsGroup {
                        SettingsMenuRow("Resume sync", "Sync needs to be running to pair devices") { mandoControl.resume() }
                    }
                } else {
                    Text("Keep both devices on the same network.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    PairingMethods(onPairNewDevice, onShowQrToPair) {
                        context.startActivity(Intent(context, CodePairActivity::class.java))
                    }
                }
                if (devices.isNotEmpty()) {
                    val direct = directDeviceIdsProvider().collectWhileBound().orEmpty()
                    val mesh = meshDeviceIdsProvider().collectWhileBound().orEmpty()
                    val relay = relayedDeviceIdsProvider().collectWhileBound().orEmpty()
                    Text("Paired devices", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    SettingsGroup {
                        devices.forEach { device ->
                            val id = device.deviceId
                            val status = connectionLabel(DeviceConnectivity.classify(id, direct, mesh, relay), gossipStatus.paused)
                            SettingsMenuRow(device.deviceName, status, device.deviceType.icon) { settingsForId = id }
                        }
                    }
                }
                SettingsGroup {
                    SettingsMenuRow("Run setup again", "Review pairing and permissions", onClick = onRunSetupAgain)
                }
            }

            SettingsPage.NOTIFICATIONS -> SettingsPageScaffold("Notifications", onBack = ::back) {
                NotificationSettingsContent(
                    notificationAccessGranted, onEnableNotificationAccess,
                    notificationPermissionGranted(), onRequestNotificationPermission,
                    gossipStatus.paused, { mandoControl.resume() },
                    { open(SettingsPage.NOTIFICATION_APPS) }, onSendTestNotification
                )
            }

            SettingsPage.NOTIFICATION_APPS -> SettingsPageScaffold("Forwarded apps", onBack = ::back, scroll = false) {
                NotificationAppsContent()
            }

            SettingsPage.MESSAGES -> SettingsPageScaffold("Messages", onBack = ::back) {
                MessagesSettingsContent()
            }

            SettingsPage.CLIPBOARD_HISTORY -> {
                SettingsPageScaffold("Clipboard history", onBack = ::back, scroll = false) {
                    ClipboardHistoryContent { entry ->
                        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        if (entry.isImage) {
                            val png = io.github.josuegalre.mando.features.clipboard.ClipboardHistoryStore.getInstance(context).imageBytes(entry)
                            if (png != null) io.github.josuegalre.mando.features.clipboard.ClipboardSyncManager.putPngOnClipboard(context, cm, png)
                            else android.widget.Toast.makeText(context, "Image unavailable", android.widget.Toast.LENGTH_SHORT).show()
                        } else cm.setPrimaryClip(android.content.ClipData.newPlainText("Mando", entry.text))
                    }
                }
            }

            SettingsPage.FEATURES -> SettingsPageScaffold("Sync settings", onBack = ::back) {
                FeatureTogglesContent(io.github.josuegalre.mando.features.settings.FeatureSettings.getInstance(context), isPhone, ::open)
            }

            SettingsPage.RELAY -> SettingsPageScaffold("Relay", onBack = ::back) {
                RelaySettingsContent(
                    settings = io.github.josuegalre.mando.transport.RelaySettings.getInstance(androidx.compose.ui.platform.LocalContext.current),
                    state = relayStatusProvider()
                )
            }

            SettingsPage.HOTSPOT -> SettingsPageScaffold("Instant Hotspot", onBack = ::back) {
                var provide by remember { mutableStateOf(provideHotspotEnabledProvider()) }
                val features = FeatureSettings.getInstance(context)
                val disabled by features.disabled.collectAsState()
                SettingsGroup {
                    SettingSwitch("Instant Hotspot", "Request or share a connection with paired devices.",
                        Feature.HOTSPOT !in disabled, { features.setEnabled(Feature.HOTSPOT, it) })
                    SettingSwitch("Share this phone’s hotspot",
                        "Nearby paired devices without internet can request a hotspot. Uses mobile data and battery.",
                        provide, { provide = it; onSetProvideHotspotEnabled(it) })
                }
                if (provide && Feature.HOTSPOT in disabled) {
                    Text("Turn on Instant Hotspot to allow requests.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            SettingsPage.PERMISSIONS -> SettingsPageScaffold("Permissions", onBack = ::back) {
                PermissionChecklist(permissionItems)
            }
        }
    }

    Crossfade(path.lastOrNull(), animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(), label = "page") { page ->
        if (page != null) {
            SettingsScreen(page)
            return@Crossfade
        }
        val nearbyDeviceIds = nearbyDeviceIdsProvider().collectWhileBound().orEmpty()
        val hotspotStates = hotspotStatesProvider().collectWhileBound().orEmpty()
        val bleHotspotOnStates = bleHotspotOnStatesProvider().collectWhileBound().orEmpty()
        val missing = permissionItems.count { !it.granted && it.onEnable != null }
        val permissionHint = when (shizuku) {
            ShizukuManager.State.NOT_RUNNING -> "Shizuku is off"
            ShizukuManager.State.NOT_CONNECTED -> "Allow Shizuku"
            else -> if (missing > 0) "$missing pending" else null
        }
        GossipHome(
            devices = devices,
            selectedId = selectedId,
            onSelect = { selectedId = it },
            connectionState = connectionState,
            directDeviceIds = directDeviceIdsProvider().collectWhileBound().orEmpty(),
            meshDeviceIds = meshDeviceIdsProvider().collectWhileBound().orEmpty(),
            relayedDeviceIds = relayedDeviceIdsProvider().collectWhileBound().orEmpty(),
            nearbyDeviceIds = nearbyDeviceIds,
            batteryStates = batteryStatesProvider().collectWhileBound().orEmpty(),
            ringingPeers = ringingPeersProvider().collectWhileBound().orEmpty(),
            hotspotFor = { id -> mergedHotspotState(id, nearbyDeviceIds, bleHotspotOnStates, hotspotStates, hotspotOverrides) },
            myDeviceType = myDeviceType,
            paused = gossipStatus.paused,
            onTogglePause = { if (mandoControl.isPaused) mandoControl.resume() else mandoControl.pause() },
            permissionHint = permissionHint,
            onToggleRing = onToggleRing,
            onTrackpad = { peer, keyboard ->
                io.github.josuegalre.mando.features.peripheral.TrackpadActivity.start(context, peer.deviceId, peer.deviceName, keyboard)
            },
            onSendFiles = { id ->
                recipient = id
                try {
                    files.launch(arrayOf("*/*"))
                } catch (_: android.content.ActivityNotFoundException) {
                    recipient = null
                    android.widget.Toast.makeText(context, "No file picker available", android.widget.Toast.LENGTH_SHORT).show()
                }
            },
            onMirror = { id, name -> io.github.josuegalre.mando.features.screenmirror.ScreenViewerActivity.start(context, id, name) },
            onRequestHotspot = onRequestHotspot,
            onOpen = ::open,
            onDeviceSettings = { settingsForId = it }
        )
    }
    devices.firstOrNull { it.deviceId == settingsForId }?.let { device ->
        DeviceSettingsSheet(
            device = device,
            showLockOnLeaveToggle = isPhone && device.deviceType == DeviceType.MAC,
            onForget = {
                // Revoke across the mesh when bound; otherwise drop local trust immediately.
                val roster = rosterGossipManagerProvider()
                if (roster != null) roster.revoke(device.deviceId) else trustedDevicesStore.revoke(device.deviceId)
                settingsForId = null
            },
            onSetFallbackHost = { deviceId, fallbackHost ->
                if (!trustedDevicesStore.setFallbackHost(deviceId, fallbackHost)) {
                    android.widget.Toast.makeText(context, "That isn't a valid IP address or hostname", android.widget.Toast.LENGTH_SHORT).show()
                }
            },
            onSetLockOnLeave = trustedDevicesStore::setLockOnLeaveEnabled,
            onDismiss = { settingsForId = null }
        )
    }
}
