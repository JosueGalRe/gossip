// Modified for Mando from vmd1/gossip.
package io.github.josuegalre.mando.service

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import io.github.josuegalre.mando.features.find.shareLastLocation
import io.github.josuegalre.mando.features.settings.Feature
import android.content.pm.ServiceInfo
import androidx.core.graphics.drawable.toBitmap
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import io.github.josuegalre.mando.util.Log
import android.os.IBinder
import androidx.core.app.NotificationCompat
import io.github.josuegalre.mando.R
import io.github.josuegalre.mando.crypto.IdentityKeyStore
import io.github.josuegalre.mando.crypto.TrustedDevicesStore
import io.github.josuegalre.mando.features.clipboard.ClipboardSyncManager
import io.github.josuegalre.mando.features.dnd.DndSyncManager
import io.github.josuegalre.mando.features.media.MediaControlBridge
import io.github.josuegalre.mando.features.notifications.NotificationMirrorReceiver
import io.github.josuegalre.mando.features.peripheral.MacControls
import io.github.josuegalre.mando.features.proximity.BLEProximityMonitor
import io.github.josuegalre.mando.features.proximity.LockOnLeaveManager
import io.github.josuegalre.mando.features.screenmirror.ScreenMirrorState
import io.github.josuegalre.mando.features.trust.RosterGossipManager
import io.github.josuegalre.mando.protocol.detectDeviceType
import io.github.josuegalre.mando.transport.ConnectionState
import io.github.josuegalre.mando.transport.MessageRouter
import io.github.josuegalre.mando.transport.TransportManager
import io.github.josuegalre.mando.transport.TransportManagerHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import io.github.josuegalre.mando.protocol.Envelope
import io.github.josuegalre.mando.protocol.MessageType
import kotlinx.coroutines.launch
import io.github.josuegalre.mando.protocol.DeviceType
import android.app.PendingIntent

/**
 * Foreground service that owns the [TransportManager] for the lifetime of the app,
 * so the device keeps listening/reconnecting to its paired Mac even while no UI is
 * visible. Runs with a persistent low-priority "Gossip is running" notification, as
 * required for a `dataSync`-typed foreground service.
 */
class SyncForegroundService : Service() {

    private lateinit var transportManager: TransportManager
    lateinit var screenMirrorState: ScreenMirrorState
    lateinit var controlSessionState: io.github.josuegalre.mando.features.universalcontrol.ControlSessionState
    private lateinit var mediaControlBridge: MediaControlBridge
    private lateinit var clipboardSyncManager: ClipboardSyncManager
    private lateinit var dndSyncManager: DndSyncManager
    private lateinit var rosterGossipManager: RosterGossipManager
    private lateinit var beaconKeyManager: io.github.josuegalre.mando.features.proximity.BeaconKeyManager
    private lateinit var bleProximityMonitor: BLEProximityMonitor
    private lateinit var lockOnLeaveManager: LockOnLeaveManager
    private lateinit var handoffManager: io.github.josuegalre.mando.features.handoff.HandoffManager
    private lateinit var macControls: MacControls
    private lateinit var fileTransfers: io.github.josuegalre.mando.features.filetransfer.FileTransferHost
    private var shizukuManager: io.github.josuegalre.mando.features.hotspot.ShizukuManager? = null
    private var messagesBridge: io.github.josuegalre.mando.features.messages.MessagesBridge? = null
    private var smsObserver: android.database.ContentObserver? = null
    private var hotspotGattServer: io.github.josuegalre.mando.features.hotspot.HotspotGattServer? = null
    private lateinit var hotspotStateManager: io.github.josuegalre.mando.features.hotspot.HotspotStateManager
    private lateinit var ringManager: io.github.josuegalre.mando.features.find.RingManager
    private lateinit var displayInfoSync: io.github.josuegalre.mando.features.universalcontrol.DisplayInfoSync
    private lateinit var batterySyncManager: io.github.josuegalre.mando.features.battery.BatterySyncManager
    private var networkStateManager: io.github.josuegalre.mando.features.network.NetworkStateManager? = null
    private val tailnet by lazy { io.github.josuegalre.mando.features.tailnet.TailnetAddresses(applicationContext) }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        IdentityKeyStore.ensureInitialized(applicationContext)
        val identity = IdentityKeyStore.getInstance(applicationContext)
        val trustedDevices = TrustedDevicesStore.getInstance(applicationContext)
        val featureSettings = io.github.josuegalre.mando.features.settings.FeatureSettings.getInstance(applicationContext)
        val messageRouter = MessageRouter(isMessageAllowed = featureSettings::isMessageAllowed)
        val deviceType = detectDeviceType(applicationContext)
        screenMirrorState = ScreenMirrorState(
            selfId = identity.deviceId,
            scope = serviceScope,
            shizukuReady = { shizukuManager?.state?.value == io.github.josuegalre.mando.features.hotspot.ShizukuManager.State.CONNECTED },
            send = { envelope -> serviceScope.launch { runCatching { transportManager.send(envelope) } } },
            sessionFactory = { sessionId, options, onEnded ->
                io.github.josuegalre.mando.features.screenmirror.ScreenBridge(applicationContext, sessionId, options, onEnded)
            },
            appLister = {
                val pm = applicationContext.packageManager
                // MATCH_DISABLED_*: disabled apps stay in the list; opening one enables it first (see prepareApp).
                val flags = android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS or
                    android.content.pm.PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS
                pm.queryIntentActivities(
                    android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER), flags
                ).map {
                        val pkg = it.activityInfo.packageName
                        val version = runCatching { pm.getPackageInfo(pkg, 0).lastUpdateTime }.getOrDefault(0L)
                        io.github.josuegalre.mando.features.screenmirror.ScreenMirrorState.AppInfo(
                            pkg, it.loadLabel(pm).toString(), version, disabled = !it.activityInfo.applicationInfo.enabled
                        )
                    }
                    .filter { it.pkg != packageName }
                    .distinctBy { it.pkg }
                    .sortedBy { it.label.lowercase() }
            },
            appChecker = { pkg ->
                val pm = applicationContext.packageManager
                val info = runCatching { pm.getApplicationInfo(pkg, android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS) }.getOrNull()
                // A disabled app has no launcher intent until it is enabled, so only an enabled one is checked for it.
                if (info == null || (info.enabled && pm.getLaunchIntentForPackage(pkg) == null)) "app_unavailable" else null
            },
            prepareApp = { pkg ->
                val pm = applicationContext.packageManager
                // `ApplicationInfo.enabled` is false for "disabled until used" apps (Samsung ships many) even though opening
                // them on the phone just works, so only a real user/system disable needs enabling by hand.
                val setting = runCatching { pm.getApplicationEnabledSetting(pkg) }.getOrDefault(android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
                val needsEnable = setting == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
                    setting == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER ||
                    runCatching { pm.getApplicationInfo(pkg, 0) }.isFailure
                var reason: String? = null
                if (needsEnable) {
                    // Enable it for the user (shell UID, through Shizuku), like `pm enable --user 0 <pkg>`.
                    runCatching {
                        val p = io.github.josuegalre.mando.features.screenmirror.ShizukuShell.exec("pm", "enable", "--user", "0", pkg)
                        val out = p.inputStream.bufferedReader().readText() + p.errorStream.bufferedReader().readText()
                        val code = p.waitFor()
                        if (code != 0) io.github.josuegalre.mando.util.Log.w("SyncForegroundService", "pm enable $pkg exited $code: ${out.trim()}")
                    }.onFailure { io.github.josuegalre.mando.util.Log.w("SyncForegroundService", "pm enable $pkg failed: ${it.message}") }
                    // Judge by the result, not the exit code: it only matters that the app can now be launched.
                    if (pm.getLaunchIntentForPackage(pkg) == null) reason = "app_enable_failed"
                }
                // Wake the screen so the app's launch is visible and not held behind a dark display.
                io.github.josuegalre.mando.features.screenmirror.ScreenOff.wake()
                reason
            },
            iconProvider = { pkg ->
                runCatching {
                    val bmp = applicationContext.packageManager.getApplicationIcon(pkg).toBitmap(48, 48)
                    java.io.ByteArrayOutputStream().also { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
                }.getOrNull()
            },
            logReadyToken = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0,
            isEnabled = { featureSettings.isEnabled(io.github.josuegalre.mando.features.settings.Feature.SCREEN_MIRRORING) },
            screenOffEnabled = { io.github.josuegalre.mando.features.screenmirror.ScreenOffMirrorSettings.getInstance(applicationContext).enabled.value },
            isLocked = { isPhoneLocked() && !featureSettings.appWindowsWhileLocked.value }
        )
        screenMirrorState.register(messageRouter)
        // A phone that locks takes its app windows with it. A secure lock can land a moment after the screen goes off
        // (lock-after-timeout), so the keyguard is checked again shortly after.
        registerReceiver(
            object : android.content.BroadcastReceiver() {
                override fun onReceive(ctx: android.content.Context, intent: Intent) {
                    if (isPhoneLocked() && !featureSettings.appWindowsWhileLocked.value) screenMirrorState.onDeviceLocked()
                    else serviceScope.launch { kotlinx.coroutines.delay(2_000); if (isPhoneLocked() && !featureSettings.appWindowsWhileLocked.value) screenMirrorState.onDeviceLocked() }
                }
            },
            IntentFilter(Intent.ACTION_SCREEN_OFF),
            android.content.Context.RECEIVER_NOT_EXPORTED
        )
        controlSessionState = io.github.josuegalre.mando.features.universalcontrol.ControlSessionState(
            selfId = identity.deviceId,
            scope = serviceScope,
            shizukuReady = { shizukuManager?.state?.value == io.github.josuegalre.mando.features.hotspot.ShizukuManager.State.CONNECTED },
            send = { envelope -> serviceScope.launch { runCatching { transportManager.send(envelope) } } },
            sessionFactory = { sessionId, secret, onEnded ->
                io.github.josuegalre.mando.features.universalcontrol.ControlBridge(applicationContext, sessionId, secret, onEnded)
            },
            isEnabled = { featureSettings.isEnabled(io.github.josuegalre.mando.features.settings.Feature.UNIVERSAL_CONTROL) }
        )
        controlSessionState.register(messageRouter)
        observeRemoteAccess()
        val relayDirectory = io.github.josuegalre.mando.transport.RelayDirectoryService.getInstance(applicationContext)
        transportManager = TransportManager(
            context = applicationContext,
            identityKeyStore = identity,
            trustedDevicesStore = trustedDevices,
            messageRouter = messageRouter,
            deviceType = deviceType,
            isMessageAllowed = featureSettings::isMessageAllowed,
            initialDisabledFeatures = featureSettings.disabled.value.map(::coreFeatureKey),
            relayTopicStore = io.github.josuegalre.mando.transport.RelayTopicStore.getInstance(applicationContext),
            relayDirectory = relayDirectory
        )
        // The relay is opt-in (Settings > Relay): push the user's choice to the engine now and on every change. With the
        // custom address (if set) wins, then the relay the directory names, then the built-in default.
        val relaySettings = io.github.josuegalre.mando.transport.RelaySettings.getInstance(applicationContext)
        shareRelaySettings(relaySettings)
        kotlinx.coroutines.flow.combine(relaySettings.enabled, relaySettings.customUrl, relayDirectory.state) { _, _, directory ->
            relayDirectory.wanted = relaySettings.enabled.value // polled only while the relay is on
            relaySettings.configuration(directory.cachedOrigin, directory.isFresh, directory.awaitingFirstAnswer)
        }
            .onEach { transportManager.setRelayEnabled(it.enabled, it.origin) }
            .launchIn(serviceScope)
        // The engine applies the same per-feature gate on delivery, so it needs to hear about every change.
        featureSettings.disabled
            .onEach { transportManager.setDisabledFeatures(it.map(::coreFeatureKey)) }
            .launchIn(serviceScope)
        mediaControlBridge = MediaControlBridge(
            context = applicationContext,
            messageRouter = messageRouter,
            transportManager = transportManager,
            identityKeyStore = identity
        )
        TransportManagerHolder.instance = transportManager
        // The notification listener may have connected before the transport existed; let it register
        // its reply/dismiss handlers now.
        io.github.josuegalre.mando.features.notifications.NotificationListenerImpl.active?.ensureHandlersRegistered()
        shizukuManager = io.github.josuegalre.mando.features.hotspot.ShizukuManager(applicationContext).also { it.start() }
        setUpMessages(messageRouter, identity.deviceId)
        // Sessions leaked by an earlier run (a crash, an update) would keep virtual displays alive and steal input focus
        // from the real screen; none of ours can be live yet, so clear them once Shizuku is up.
        serviceScope.launch {
            shizukuManager?.state?.first { it == io.github.josuegalre.mando.features.hotspot.ShizukuManager.State.CONNECTED }
            io.github.josuegalre.mando.features.screenmirror.ScrcpyServerSession.killAllStale()
            // A screen-off mirror that was killed mid-session could have left screen_off_timeout raised (a persisted
            // setting that survives a reboot); no mirror can be live yet, so put it back now that Shizuku is up.
            io.github.josuegalre.mando.features.screenmirror.ScreenOffGuard.recoverIfOrphaned(applicationContext)
        }
        clipboardSyncManager = ClipboardSyncManager(
            context = applicationContext,
            transportManager = transportManager,
            deviceId = identity.deviceId,
            scope = serviceScope,
            shizukuManager = shizukuManager,
            isEnabled = { featureSettings.isEnabled(io.github.josuegalre.mando.features.settings.Feature.CLIPBOARD) }
        )
        dndSyncManager = DndSyncManager(
            context = applicationContext,
            identityKeyStore = identity,
            transportManager = transportManager,
            messageRouter = messageRouter,
            scope = serviceScope
        )
        dndSyncManager.start()
        NotificationMirrorReceiver.instance = NotificationMirrorReceiver(
            context = applicationContext,
            transportManager = transportManager,
            identityKeyStore = identity,
            messageRouter = messageRouter,
            scope = serviceScope
        )
        rosterGossipManager = RosterGossipManager(transportManager)
        bleProximityMonitor = BLEProximityMonitor(
            context = applicationContext,
            identityKeyStore = identity,
            trustedDevicesStore = trustedDevices,
            deviceType = deviceType
        )
        beaconKeyManager = io.github.josuegalre.mando.features.proximity.BeaconKeyManager(
            transportManager = transportManager,
            trustedDevicesStore = trustedDevices,
            identityKeyStore = identity,
            scope = serviceScope,
            onKeysChanged = { bleProximityMonitor.rebuildFingerprintMap() }
        )
        // Seed the "hotspot available" capability bit from the persisted toggle before
        // the first advertise — the toggle's own UI callback only fires on a live
        // change, so a phone that already had this enabled from a previous session
        // needs this to advertise the bit correctly from service startup, not just
        // after the user re-touches the switch.
        // The advertised "hotspot available" capability needs both the provide-hotspot policy and the
        // Instant Hotspot feature toggle; recomputed whenever the feature toggle changes.
        serviceScope.launch {
            featureSettings.disabled.collect {
                bleProximityMonitor.setHotspotAvailable(
                    io.github.josuegalre.mando.onboarding.OnboardingPreferences(applicationContext).provideHotspotEnabled &&
                        featureSettings.isEnabled(io.github.josuegalre.mando.features.settings.Feature.HOTSPOT)
                )
            }
        }
        // Same reasoning, for the "hotspot currently on" bit: HotspotStateManager's own
        // WIFI_AP_STATE_CHANGED_ACTION receiver only fires on a live change, so a phone
        // whose hotspot was already on before this service (re)started needs this seed
        // to advertise the bit correctly from the start.
        bleProximityMonitor.setHotspotOn(io.github.josuegalre.mando.features.hotspot.TetherHelper.isHotspotEnabled(applicationContext))
        if (bleProximityMonitor.hasRequiredPermissions()) {
            bleProximityMonitor.start()
        }
        // GATT server (provider/peripheral role) — phone-only, per
        // docs/ble-hotspot-protocol.md's "GATT roles": a tablet/Mac only ever requests,
        // never provides. Started unconditionally on a phone (not gated on the "Provide
        // Instant Hotspot" toggle) — the toggle instead gates the advertisement's
        // capability bit (above) and every individual request inside the server itself
        // (defense in depth), matching that doc's "not advertise at all, not just refuse
        // requests after the fact" requirement without needing to restart this server
        // every time the toggle flips.
        if (deviceType == io.github.josuegalre.mando.protocol.DeviceType.ANDROID_PHONE) {
            hotspotGattServer = io.github.josuegalre.mando.features.hotspot.HotspotGattServer(
                context = applicationContext,
                identityKeyStore = identity,
                trustedDevicesStore = trustedDevices,
                scope = serviceScope,
                shizukuManager = shizukuManager
            ).also { it.start() }
        }
        hotspotStateManager = io.github.josuegalre.mando.features.hotspot.HotspotStateManager(
            context = applicationContext,
            identityKeyStore = identity,
            transportManager = transportManager,
            scope = serviceScope,
            deviceType = deviceType,
            shizukuManager = shizukuManager,
            bleProximityMonitor = bleProximityMonitor
        )
        hotspotStateManager.start()
        lockOnLeaveManager = LockOnLeaveManager(
            context = applicationContext,
            trustedDevicesStore = trustedDevices,
            bleProximityMonitor = bleProximityMonitor,
            transportManager = transportManager,
            identityKeyStore = identity,
            localDeviceType = deviceType,
            scope = serviceScope,
            isEnabled = { featureSettings.isEnabled(io.github.josuegalre.mando.features.settings.Feature.LOCK_ON_LEAVE) },
            messageRouter = messageRouter
        )
        lockOnLeaveManager.start()

        // Find my device: rings on `device.ring`; a notification with a Stop action silences it.
        ringManager = io.github.josuegalre.mando.features.find.RingManager(
            messageRouter = messageRouter,
            ringer = io.github.josuegalre.mando.features.find.AlarmRinger(applicationContext),
            scope = serviceScope,
            onRingingChanged = { ringing -> showRingNotification(ringing) },
            selfId = identity.deviceId,
            send = { envelope -> serviceScope.launch { runCatching { transportManager.send(envelope) } } }
        )
        ringManager.start()
        if (deviceType == DeviceType.ANDROID_PHONE) {
            val control = MandoControl.getInstance(this)
            serviceScope.launch {
                featureSettings.disabled.collect { if (Feature.FIND_DEVICE in it) control.locationMac.value = null }
            }
            serviceScope.launch {
                control.locationMac.collectLatest { mac ->
                    if (mac == null) return@collectLatest
                    fun allowed() = control.locationMac.value == mac && !control.isPaused &&
                        featureSettings.isEnabled(Feature.FIND_DEVICE) && trustedDevices.getDevice(mac)?.deviceType == DeviceType.MAC &&
                        checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    try {
                        require(allowed() && started)
                        sharingLocation = true
                        enterForeground()
                        shareLastLocation(getSystemService(android.location.LocationManager::class.java)!!, transportManager, mac, ::allowed)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        control.locationMac.value = null
                        android.widget.Toast.makeText(this@SyncForegroundService, "Check Location, Find my device and sync.", android.widget.Toast.LENGTH_LONG).show()
                    } finally {
                        sharingLocation = false
                        if (started && !control.isPaused) enterForeground()
                    }
                }
            }
        }
        // A computer opens a link or places a call here (this fork).
        handoffManager = io.github.josuegalre.mando.features.handoff.HandoffManager(
            context = applicationContext,
            messageRouter = messageRouter,
            scope = serviceScope,
            shizukuReady = { shizukuManager?.state?.value == io.github.josuegalre.mando.features.hotspot.ShizukuManager.State.CONNECTED }
        ).also { it.start() }
        // The Mac's media keys in the shade and its lock tile (this fork).
        macControls = MacControls(applicationContext, transportManager, identity.deviceId, serviceScope)
        // Files to and from a paired computer (this fork starts what upstream's file transfer leaves unwired).
        fileTransfers = io.github.josuegalre.mando.features.filetransfer.FileTransferHost(
            applicationContext, transportManager, messageRouter, identity.deviceId, trustedDevices, serviceScope
        ).also { it.start() }
        // This phone's storage in a computer's Finder, read-only (this fork).
        io.github.josuegalre.mando.features.files.PhoneFilesBridge(
            selfId = identity.deviceId,
            scope = serviceScope,
            send = { envelope, raw -> if (raw == null) transportManager.send(envelope) else transportManager.send(envelope, raw) },
            isEnabled = { MandoControl.getInstance(applicationContext).phoneFiles.value },
            hasAccess = { Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && android.os.Environment.isExternalStorageManager() },
            root = { android.os.Environment.getExternalStorageDirectory() },
        ).register(messageRouter)
        registerReceiver(
            object : android.content.BroadcastReceiver() {
                override fun onReceive(ctx: android.content.Context, intent: Intent) { ringManager.stopRinging() }
            },
            IntentFilter(ACTION_STOP_RING),
            android.content.Context.RECEIVER_NOT_EXPORTED
        )

        // Battery sync: broadcasts this device's level (reconciled on connect + every 60s), tracks
        // peers' levels for the paired-devices list, alerts when a peer runs low.
        batterySyncManager = io.github.josuegalre.mando.features.battery.BatterySyncManager(
            context = applicationContext,
            scope = serviceScope,
            setState = { slot, value -> transportManager.setState(slot, value) },
            stateChanges = transportManager.stateChanges,
            onLowBattery = { senderId, level -> showLowBatteryNotification(senderId, level) },
            isEnabled = { featureSettings.isEnabled(io.github.josuegalre.mando.features.settings.Feature.BATTERY) }
        )
        batterySyncManager.start()
        publishStatus()

        // This fork: how the phone is online (Wi-Fi or cellular, and its bars), for the Droppy droplet.
        if (deviceType == DeviceType.ANDROID_PHONE) {
            networkStateManager = io.github.josuegalre.mando.features.network.NetworkStateManager(applicationContext) { slot, value ->
                transportManager.setState(slot, value)
            }.also { it.start() }
        }

        // Display size, so the Mac's Universal Control layout draws this device at its real shape before any session
        // exists. A state slot: the core keeps it correct, and it is republished when the display rotates.
        displayInfoSync = io.github.josuegalre.mando.features.universalcontrol.DisplayInfoSync(
            setState = { slot, value -> transportManager.setState(slot, value) },
            readSize = { io.github.josuegalre.mando.features.universalcontrol.DisplayInfoSync.readFromSystem(applicationContext) }
        )
        displayInfoSync.start(applicationContext)

        // Developer hooks (adb broadcasts that toggle the hotspot, read hotspot credentials and the clipboard, drive
        // screen mirroring...). They are exported receivers that log sensitive values, so they exist ONLY in
        // debuggable builds: the app that ships is a non-debuggable release build, where none of this is registered.
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            // TEMPORARY debug hook to verify TetherHelper works end-to-end via adb before the
            // real GATT request path exists — remove once Instant Hotspot's GATT channel lands.
            registerReceiver(
                object : android.content.BroadcastReceiver() {
                    override fun onReceive(ctx: android.content.Context, intent: Intent) {
                        val enable = intent.getBooleanExtra("enable", true)
                        serviceScope.launch {
                            val preferredMechanismId = io.github.josuegalre.mando.onboarding.OnboardingPreferences(applicationContext)
                                .preferredHotspotMechanismId
                            val result = io.github.josuegalre.mando.features.hotspot.TetherHelper.setHotspotEnabled(
                                applicationContext, enable, shizukuManager, preferredMechanismId = preferredMechanismId
                            )
                            Log.i("HotspotDebug", "setHotspotEnabled(enable=$enable) -> $result")
                        }
                    }
                },
                IntentFilter("io.github.josuegalre.mando.DEBUG_TOGGLE_HOTSPOT"),
                "android.permission.DUMP", null, android.content.Context.RECEIVER_EXPORTED
            )

            // TEMPORARY debug hook to flip "Provide Instant Hotspot" without touching the
            // real UI, for live end-to-end GATT testing — remove once the toggle's real UI
            // is exercised directly instead.
            registerReceiver(
                object : android.content.BroadcastReceiver() {
                    override fun onReceive(ctx: android.content.Context, intent: Intent) {
                        val enable = intent.getBooleanExtra("enable", true)
                        io.github.josuegalre.mando.onboarding.OnboardingPreferences(applicationContext).provideHotspotEnabled = enable
                        bleProximityMonitor.setHotspotAvailable(enable)
                        Log.i("HotspotDebug", "provideHotspotEnabled -> $enable")
                    }
                },
                IntentFilter("io.github.josuegalre.mando.DEBUG_SET_PROVIDE_HOTSPOT"),
                "android.permission.DUMP", null, android.content.Context.RECEIVER_EXPORTED
            )

            // TEMPORARY debug hook to verify HotspotCredentialReader's reflection-based
            // getSoftApConfiguration() call against a real device before the real GATT
            // response path exists — remove once Instant Hotspot's credential-delivery path
            // is live-tested end-to-end via GATT instead.
            registerReceiver(
                object : android.content.BroadcastReceiver() {
                    override fun onReceive(ctx: android.content.Context, intent: Intent) {
                        val credentials = io.github.josuegalre.mando.features.hotspot.HotspotCredentialReader.readCredentials(applicationContext, shizukuManager)
                        Log.i("HotspotDebug", "readCredentials() -> $credentials")
                    }
                },
                IntentFilter("io.github.josuegalre.mando.DEBUG_READ_HOTSPOT_CREDENTIALS"),
                "android.permission.DUMP", null, android.content.Context.RECEIVER_EXPORTED
            )

            // TEMPORARY debug hook to trigger the one-time Shizuku permission dialog before
            // there's a real onboarding UI for it — remove once that UI lands.
            registerReceiver(
                object : android.content.BroadcastReceiver() {
                    override fun onReceive(ctx: android.content.Context, intent: Intent) {
                        Log.i("HotspotDebug", "Shizuku state before request: ${shizukuManager?.state?.value}")
                        shizukuManager?.requestPermission()
                    }
                },
                IntentFilter("io.github.josuegalre.mando.DEBUG_REQUEST_SHIZUKU"),
                "android.permission.DUMP", null, android.content.Context.RECEIVER_EXPORTED
            )

            // TEMPORARY debug hooks (registered only in debuggable builds): inject a screen.start /
            // screen.stop envelope as if from a paired viewer, so the capture bridge can be exercised on
            // an emulator with no Mac paired. `screen.ready`'s token is logged under tag ScreenMirror.
            if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                // Plays a 2 s 440 Hz tone on the media stream so audio capture can be verified without
                // needing a music app: `am broadcast -a io.github.josuegalre.mando.DEBUG_PLAY_TONE`.
                registerReceiver(
                    object : android.content.BroadcastReceiver() {
                        override fun onReceive(ctx: android.content.Context, intent: Intent) {
                            Thread {
                                val rate = 48_000
                                val samples = ShortArray(rate * 2) { (Math.sin(2 * Math.PI * 440 * it / rate) * 8000).toInt().toShort() }
                                val track = android.media.AudioTrack.Builder()
                                    .setAudioAttributes(android.media.AudioAttributes.Builder()
                                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA).build())
                                    .setAudioFormat(android.media.AudioFormat.Builder()
                                        .setSampleRate(rate).setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                                        .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO).build())
                                    .setBufferSizeInBytes(samples.size * 2).build()
                                track.write(samples, 0, samples.size); track.play()
                                Thread.sleep(2300); track.release()
                            }.start()
                        }
                    },
                    IntentFilter("io.github.josuegalre.mando.DEBUG_PLAY_TONE"),
                    "android.permission.DUMP", null, android.content.Context.RECEIVER_EXPORTED
                )
                registerReceiver(
                    object : android.content.BroadcastReceiver() {
                        override fun onReceive(ctx: android.content.Context, intent: Intent) {
                            val start = intent.action == "io.github.josuegalre.mando.DEBUG_SCREEN_START"
                            val payload = kotlinx.serialization.json.buildJsonObject {
                                intent.getStringExtra("sessionId")?.let { put("sessionId", kotlinx.serialization.json.JsonPrimitive(it)) }
                                for (k in listOf("maxSize", "bitRate", "maxFps")) {
                                    if (intent.hasExtra(k)) put(k, kotlinx.serialization.json.JsonPrimitive(intent.getIntExtra(k, 0)))
                                }
                                if (intent.hasExtra("audio")) put("audio", kotlinx.serialization.json.JsonPrimitive(intent.getBooleanExtra("audio", false)))
                            }
                            val env = Envelope(
                                type = if (start) MessageType.SCREEN_START else MessageType.SCREEN_STOP,
                                senderId = "debug-viewer", recipientId = identity.deviceId, payload = payload
                            )
                            messageRouter.dispatch(env)
                        }
                    },
                    IntentFilter().apply {
                        addAction("io.github.josuegalre.mando.DEBUG_SCREEN_START"); addAction("io.github.josuegalre.mando.DEBUG_SCREEN_STOP")
                    },
                    "android.permission.DUMP", null, android.content.Context.RECEIVER_EXPORTED
                )
            }

            // TEMPORARY debug hooks to verify ShizukuClipboardReader's background read works —
            // remove once this has real test coverage.
            registerReceiver(
                object : android.content.BroadcastReceiver() {
                    override fun onReceive(ctx: android.content.Context, intent: Intent) {
                        val text = intent.getStringExtra("text") ?: return
                        (applicationContext.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                            .setPrimaryClip(android.content.ClipData.newPlainText("debug", text))
                        Log.i("ClipboardDebug", "Set clipboard to: $text")
                    }
                },
                IntentFilter("io.github.josuegalre.mando.DEBUG_SET_CLIPBOARD"),
                "android.permission.DUMP", null, android.content.Context.RECEIVER_EXPORTED
            )
            registerReceiver(
                object : android.content.BroadcastReceiver() {
                    override fun onReceive(ctx: android.content.Context, intent: Intent) {
                        val focusedRead = runCatching {
                            (applicationContext.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                                .primaryClip?.getItemAt(0)?.coerceToText(applicationContext)?.toString()
                        }.getOrNull()
                        val shizukuRead = io.github.josuegalre.mando.features.clipboard.ShizukuClipboardReader.readText()
                        Log.i("ClipboardDebug", "Focus-gated read: $focusedRead | Shizuku read: $shizukuRead")
                    }
                },
                IntentFilter("io.github.josuegalre.mando.DEBUG_READ_CLIPBOARD"),
                "android.permission.DUMP", null, android.content.Context.RECEIVER_EXPORTED
            )
        }

        // Start/stop clipboard sync in lockstep with the transport connection, same as
        // the loop-suppression contract in schema/message-types.md requires.
        transportManager.connectionState
            .onEach { state ->
                if (state == ConnectionState.CONNECTED) {
                    clipboardSyncManager.start()
                } else {
                    clipboardSyncManager.stop()
                }
            }
            .launchIn(serviceScope)

        tailnet.start(serviceScope, transportManager::setState, transportManager.stateChanges)
        runFallbackDialLoop(trustedDevices)
    }

    /** Persistent, non-dismissible indicator while another device is viewing this screen or its cursor is here. */
    private fun observeRemoteAccess() {
        kotlinx.coroutines.flow.combine(
            screenMirrorState.isMirroring,
            io.github.josuegalre.mando.features.remote.RemoteActivity.remoteInput
        ) { viewing, controlled -> viewing to controlled }
            .onEach { (viewing, controlled) -> showRemoteAccessNotification(viewing, controlled) }
            .launchIn(serviceScope)
        registerReceiver(
            object : android.content.BroadcastReceiver() {
                override fun onReceive(ctx: android.content.Context, intent: Intent) { screenMirrorState.stopActive() }
            },
            IntentFilter(ACTION_STOP_REMOTE),
            android.content.Context.RECEIVER_NOT_EXPORTED
        )
    }

    private fun showRemoteAccessNotification(viewing: Boolean, controlled: Boolean) {
        val manager = getSystemService(NotificationManager::class.java)
        if (!viewing && !controlled) { manager.cancel(REMOTE_NOTIFICATION_ID); return }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(REMOTE_CHANNEL_ID, "Remote access", NotificationManager.IMPORTANCE_HIGH))
        }
        val text = when {
            viewing && controlled -> "A paired device is viewing this phone's screen or apps and using its mouse and keyboard here."
            viewing -> "A paired device is viewing this phone's screen or apps."
            else -> "A paired device is using its mouse and keyboard on this one."
        }
        val builder = NotificationCompat.Builder(this, REMOTE_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Mando: remote access active")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (viewing) {
            val stop = android.app.PendingIntent.getBroadcast(
                this, 1, Intent(ACTION_STOP_REMOTE).setPackage(packageName),
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(android.R.drawable.ic_media_pause, "Stop viewing", stop)
        }
        runCatching { manager.notify(REMOTE_NOTIFICATION_ID, builder.build()) }
    }

    private fun showRingNotification(ringing: Boolean) {
        val manager = getSystemService(NotificationManager::class.java)
        if (!ringing) { manager.cancel(RING_NOTIFICATION_ID); return }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(RING_CHANNEL_ID, "Find my device", NotificationManager.IMPORTANCE_HIGH))
        }
        val stop = android.app.PendingIntent.getBroadcast(
            this, 0, Intent(ACTION_STOP_RING).setPackage(packageName),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(this, RING_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Mando is ringing this device")
            .setContentText("A paired device asked this one to ring.")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stop)
            .setContentIntent(stop)
            .build()
        runCatching { manager.notify(RING_NOTIFICATION_ID, n) }
    }

    private fun showLowBatteryNotification(senderId: String, level: Int) {
        val name = TrustedDevicesStore.getInstance(applicationContext).allDevices()
            .firstOrNull { it.deviceId == senderId }?.deviceName ?: "A paired device"
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(BATTERY_CHANNEL_ID, "Low battery on paired devices", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val n = NotificationCompat.Builder(this, BATTERY_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("$name battery low")
            .setContentText("$name is at $level% and not charging.")
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(BATTERY_NOTIFICATION_BASE + (senderId.hashCode() and 0xFFFF), n) }
    }

    /** Android only ever listens for inbound connections (`transportManager.listen()`) on
     *  the LAN — Mac-initiated discovery/dialing (Bonjour browse + `NWConnection`) doesn't
     *  reach a device that isn't on the same LAN/mDNS domain (e.g. different networks
     *  bridged only by a Tailscale tunnel), so there is no path to a connection at all in
     *  that case unless *something* dials out. This loop is that something: dials *every*
     *  trusted device with a configured fallback address (see `TrustedDevice.fallbackHost`,
     *  set from the Paired Devices UI) that isn't already connected — not just the first
     *  one found while fully idle, since with a mesh this device may already be connected
     *  to some trusted devices while still needing to fallback-dial others.
     *  `TransportManager.connect`'s own dedupe guard (skips if already connected/dialing to
     *  that exact `deviceId`) is what keeps this from piling up overlapping attempts. */
    private fun runFallbackDialLoop(trustedDevices: TrustedDevicesStore) {
        serviceScope.launch {
            while (isActive) {
                delay(FALLBACK_DIAL_INTERVAL_MS)
                val connected = transportManager.connectedDeviceIds.value
                for (target in trustedDevices.allDevices()) {
                    // One typed in wins; else the tailnet address the device published (Tailscale, set up by itself).
                    val host = target.fallbackHost?.takeIf { it.isNotBlank() } ?: tailnet.hostFor(target.deviceId)
                    if (host == null || target.deviceId in connected) continue
                    transportManager.connect(
                        host = host,
                        port = TransportManager.DEFAULT_PORT,
                        remoteStaticPublicKey = target.publicKey,
                        deviceId = target.deviceId
                    )
                }
            }
        }
    }

    private var sharingLocation = false

    private fun enterForeground() {
        val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or
            (if (sharingLocation) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
        startForeground(NOTIFICATION_ID, buildNotification(), type)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        enterForeground()
        val control = MandoControl.getInstance(applicationContext)
        when (intent?.action) {
            ACTION_PAUSE -> {
                control.pause()
                return START_NOT_STICKY
            }
            ACTION_RESUME -> control.markResumed()
            ACTION_RING -> {
                intent.getStringExtra(EXTRA_DEVICE_ID)?.takeIf { TrustedDevicesStore.getInstance(this).isTrusted(it) }
                    ?.let(ringManager::toggleRing)
                // Already running: ringing is all this start was for.
                if (started) return START_STICKY
            }
            ACTION_MAC_KEY -> {
                intent.getStringExtra(EXTRA_KEY)?.let { macControls.press(control.status.value, it) }
                if (started) return START_STICKY
            }
            ACTION_FILE_ANSWER -> {
                intent.getStringExtra(EXTRA_TRANSFER_ID)?.let { fileTransfers.answer(it, intent.getBooleanExtra(EXTRA_ACCEPT, false)) }
                if (started) return START_STICKY
            }
        }
        // Paused, and started by something that didn't know (a sticky restart, an old shortcut): stay off.
        if (control.isPaused) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        started = true
        transportManager.listen()
        mediaControlBridge.start()
        return START_STICKY
    }

    /** Whether [onStartCommand] brought the transport up; until then the status notification isn't this service's. */
    private var started = false

    /** Publishes what Gossip is doing (the paired device it shows, how it is reached, its battery) for the status
     *  notification, the Quick Settings tile, the widget and the home screen, as it changes. */
    private fun publishStatus() {
        val control = MandoControl.getInstance(applicationContext)
        val trusted = TrustedDevicesStore.getInstance(applicationContext)
        serviceScope.launch {
            kotlinx.coroutines.flow.combine(
                transportManager.connectionState,
                transportManager.connectedDeviceIds,
                transportManager.relayedDeviceIds,
                transportManager.meshReachableDeviceIds,
                batterySyncManager.batteryBySenderId
            ) { state, direct, relayed, mesh, batteries ->
                val devices = trusted.allDevices()
                fun reach(id: String) = io.github.josuegalre.mando.transport.DeviceConnectivity.classify(id, direct, mesh, relayed)
                val none = io.github.josuegalre.mando.transport.Connectivity.NONE
                // The same device the home screen shows: a connected Mac, else any connected device, else the first.
                val device = devices.firstOrNull { it.deviceType == DeviceType.MAC && reach(it.deviceId) != none }
                    ?: devices.firstOrNull { reach(it.deviceId) != none }
                    ?: devices.firstOrNull { it.deviceType == DeviceType.MAC }
                    ?: devices.firstOrNull()
                MandoStatus(
                    deviceId = device?.deviceId,
                    deviceName = device?.deviceName,
                    deviceType = device?.deviceType,
                    reach = device?.let { reach(it.deviceId) } ?: none,
                    battery = device?.let { batteries[it.deviceId] },
                    searching = state == ConnectionState.DISCOVERING || state == ConnectionState.HANDSHAKING
                )
            }.collect { status ->
                if (control.isPaused) return@collect
                control.publish(status)
                refreshNotification()
            }
        }
        serviceScope.launch { control.quiet.collect { refreshNotification() } }
        serviceScope.launch { control.macControls.collect { refreshNotification() } }
    }

    private fun refreshNotification() {
        if (!started) return
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification()) }
    }

    /**
     * Relay settings follow the mesh: this device's choice is the `relay.config` slot and a paired device's newer edit is
     * adopted ([io.github.josuegalre.mando.transport.RelaySettings.adopt]; the newest edit wins, see
     * `desktop/core/src/features/relay_config.rs`).
     */
    private fun shareRelaySettings(settings: io.github.josuegalre.mando.transport.RelaySettings) {
        val slot = uniffi.gossip_ffi.relayConfigSlot()
        fun publish(config: uniffi.gossip_ffi.RelayConfig) = transportManager.setState(
            slot, kotlinx.serialization.json.Json.parseToJsonElement(uniffi.gossip_ffi.relayConfigPayload(config))
        )
        settings.onChange = { publish(it) }
        if (settings.changedAt > 0) publish(settings.config)
        serviceScope.launch {
            transportManager.stateChanges.collect { change ->
                if (change.slot != slot) return@collect
                val parsed = change.value?.toString()?.let { uniffi.gossip_ffi.relayConfigParse(it) } ?: return@collect
                // A malformed custom address from a peer must not become this device's relay.
                val url = parsed.customUrl
                val normalized = if (url == null) null else (io.github.josuegalre.mando.transport.RelayEndpointPolicy.normalizeOrigin(url)
                    as? io.github.josuegalre.mando.transport.RelayEndpointPolicy.Result.Ok)?.origin ?: return@collect
                settings.adopt(parsed.copy(customUrl = normalized))
            }
        }
    }

    override fun onDestroy() {
        started = false
        MandoControl.getInstance(this).locationMac.value = null
        smsObserver?.let { runCatching { contentResolver.unregisterContentObserver(it) } }
        mediaControlBridge.stop()
        dndSyncManager.stop()
        clipboardSyncManager.stop()
        bleProximityMonitor.stop()
        hotspotStateManager.stop()
        lockOnLeaveManager.stop()
        handoffManager.stop()
        macControls.stop()
        fileTransfers.stop()
        ringManager.shutdown()
        batterySyncManager.stop()
        networkStateManager?.stop()
        transportManager.shutdown()
        if (TransportManagerHolder.instance === transportManager) {
            TransportManagerHolder.instance = null
        }
        NotificationMirrorReceiver.instance = null
        serviceScope.cancel()
        super.onDestroy()
    }

    /** The phone side of the Messages app: off until the user turns it on in Settings, and serving SMS only. */
    private fun setUpMessages(router: MessageRouter, selfId: String) {
        val settings = io.github.josuegalre.mando.features.messages.MessagesSettings.getInstance(applicationContext)
        val bridge = io.github.josuegalre.mando.features.messages.MessagesBridge(
            selfId = selfId,
            scope = serviceScope,
            backend = io.github.josuegalre.mando.features.messages.SmsBackend(applicationContext),
            send = { envelope -> serviceScope.launch { runCatching { transportManager.send(envelope) } } },
            publishState = { state -> transportManager.setState(io.github.josuegalre.mando.features.messages.MessagesBridge.SLOT, state) },
            isEnabled = { settings.enabled.value },
        )
        messagesBridge = bridge
        bridge.register(router)
        bridge.start()
        // A new or changed SMS publishes the new state right away (the 60 s resync covers anything missed).
        val observer = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = bridge.notifyChanged().let { }
        }
        runCatching { contentResolver.registerContentObserver(android.provider.Telephony.Sms.CONTENT_URI, true, observer) }
        smsObserver = observer
        serviceScope.launch { settings.enabled.collect { bridge.notifyChanged() } }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    fun transportManager(): TransportManager = transportManager

    fun dndSyncManager(): DndSyncManager = dndSyncManager

    fun rosterGossipManager(): RosterGossipManager = rosterGossipManager

    fun bleProximityMonitor(): BLEProximityMonitor = bleProximityMonitor

    fun hotspotStateManager(): io.github.josuegalre.mando.features.hotspot.HotspotStateManager = hotspotStateManager

    fun ringManager(): io.github.josuegalre.mando.features.find.RingManager = ringManager

    fun batterySyncManager(): io.github.josuegalre.mando.features.battery.BatterySyncManager = batterySyncManager

    /** Exposed so the home screen can show a "your screen is being mirrored" indicator —
     *  see [io.github.josuegalre.mando.features.screenmirror.ScreenMirrorState]'s own doc comment, which
     *  already anticipated this accessor ("exists purely so a future 'Mirroring active'
     *  indicator... has something to observe") but nothing had wired it up yet; found
     *  during this handoff's Phase 3 parity audit (`HANDOFF_ONBOARDING_AND_POLISH.md`) —
     *  the state was tracked correctly the whole time, just never surfaced anywhere. */
    fun screenMirrorState(): ScreenMirrorState = screenMirrorState

    /** Locked behind a PIN, pattern or password. A swipe-only lock screen doesn't count: it protects nothing. */
    private fun isPhoneLocked(): Boolean {
        val km = getSystemService(android.content.Context.KEYGUARD_SERVICE) as android.app.KeyguardManager
        return km.isKeyguardLocked && km.isDeviceSecure
    }

    /** Null until Shizuku's binder lifecycle initializes it in [onCreate] — practically
     *  always non-null by the time a bound client reads this, since binding itself is
     *  already async. Exposed so onboarding's hotspot-mechanism-test step (see
     *  `HANDOFF_ONBOARDING_AND_POLISH.md` Phase 2) can call [io.github.josuegalre.mando.features.hotspot.
     *  TetherHelper.probeMechanisms] with the real, running instance instead of
     *  constructing a second one. */
    fun shizukuManager(): io.github.josuegalre.mando.features.hotspot.ShizukuManager? = shizukuManager

    inner class LocalBinder : android.os.Binder() {
        fun service(): SyncForegroundService = this@SyncForegroundService
    }

    private val binder = LocalBinder()

    /** The ongoing notification says what Gossip is doing ("Connected to MacBook · Local network · 82%"), opens the
     *  app and pauses it. Quiet, it sits on a minimum-importance channel: out of the status bar, collapsed in the shade. */
    private fun buildNotification(): Notification {
        val control = MandoControl.getInstance(applicationContext)
        val status = control.status.value
        val quiet = control.quiet.value && !sharingLocation
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, io.github.josuegalre.mando.ui.MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val pause = PendingIntent.getService(
            this, 2, Intent(this, SyncForegroundService::class.java).setAction(ACTION_PAUSE), PendingIntent.FLAG_IMMUTABLE
        )
        val name = status.deviceName
        val title = when {
            name == null -> getString(R.string.sync_notification_title)
            status.connected -> "Connected to $name"
            else -> name
        }
        val summary = when {
            sharingLocation -> "Sharing last location · Pause to stop"
            name == null -> getString(R.string.sync_notification_text)
            else -> status.summary
        }
        val showKeys = !sharingLocation && control.macControls.value && MacControls.target(status) != null
        val builder = NotificationCompat.Builder(this, ensureChannel(quiet))
            .setContentTitle(if (showKeys) name else title)
            .setContentText(if (showKeys) status.connectionSummary(compact = true) else summary)
            .setSmallIcon(R.drawable.ic_tile_mando)
            .setPriority(if (quiet) NotificationCompat.PRIORITY_MIN else NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(open)
        if (showKeys) {
            macControls.addToNotification(builder, title, summary, pause)
        } else {
            builder.addAction(0, getString(R.string.pause_sync), pause)
        }
        return builder.build()
    }

    private fun ensureChannel(quiet: Boolean): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.sync_notification_channel), NotificationManager.IMPORTANCE_LOW)
            )
            manager.createNotificationChannel(
                NotificationChannel(QUIET_CHANNEL_ID, "Mando status (quiet)", NotificationManager.IMPORTANCE_MIN)
            )
        }
        return if (quiet) QUIET_CHANNEL_ID else CHANNEL_ID
    }

    companion object {
        /** Pause Gossip (the status notification's action). */
        const val ACTION_PAUSE = "io.github.josuegalre.mando.PAUSE"
        /** Resume a paused Gossip (the widget's button while paused): starting the service is the resume. */
        const val ACTION_RESUME = "io.github.josuegalre.mando.RESUME"
        /** Ring [EXTRA_DEVICE_ID], or stop ringing it (the widget's button). */
        const val ACTION_RING = "io.github.josuegalre.mando.RING"
        const val EXTRA_DEVICE_ID = "deviceId"
        /** Press [EXTRA_KEY] (a media key or `lock`) on the connected Mac (the Mac controls notification and tile). */
        const val ACTION_MAC_KEY = "io.github.josuegalre.mando.MAC_KEY"
        const val EXTRA_KEY = "key"
        /** Accept ([EXTRA_ACCEPT]) or decline the file offered as [EXTRA_TRANSFER_ID] (its notification's actions). */
        const val ACTION_FILE_ANSWER = "io.github.josuegalre.mando.FILE_ANSWER"
        const val EXTRA_TRANSFER_ID = "transferId"
        const val EXTRA_ACCEPT = "accept"
        private const val CHANNEL_ID = "connect_sync"
        private const val QUIET_CHANNEL_ID = "connect_sync_quiet"
        private const val ACTION_STOP_RING = "io.github.josuegalre.mando.STOP_RING"
        private const val ACTION_STOP_REMOTE = "io.github.josuegalre.mando.STOP_REMOTE"
        private const val REMOTE_CHANNEL_ID = "remote_access"
        private const val REMOTE_NOTIFICATION_ID = 4107
        private const val RING_CHANNEL_ID = "gossip_find_device"
        private const val RING_NOTIFICATION_ID = 1002
        private const val BATTERY_CHANNEL_ID = "gossip_battery_low"
        private const val BATTERY_NOTIFICATION_BASE = 6000
        /** Not private: [io.github.josuegalre.mando.features.notifications.NotificationListenerImpl]
         *  needs this to specifically exclude the persistent "Gossip is running"
         *  notification from mirroring, without excluding every notification this
         *  app posts (e.g. a manual test notification). */
        const val NOTIFICATION_ID = 1001
        private const val FALLBACK_DIAL_INTERVAL_MS = 15_000L
    }
}

/** The engine's key for a feature (`desktop/core` `Feature::key`): the enum name in lowerCamelCase. */
private fun coreFeatureKey(feature: io.github.josuegalre.mando.features.settings.Feature): String =
    feature.name.lowercase().split('_').mapIndexed { i, part -> if (i == 0) part else part.replaceFirstChar { it.uppercase() } }.joinToString("")
