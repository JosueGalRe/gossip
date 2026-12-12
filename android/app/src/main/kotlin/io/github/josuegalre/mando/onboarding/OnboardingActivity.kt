// Modified for Mando from vmd1/gossip.
package io.github.josuegalre.mando.onboarding

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import io.github.josuegalre.mando.R
import io.github.josuegalre.mando.features.hotspot.HotspotToggleMechanism
import io.github.josuegalre.mando.features.hotspot.ShizukuManager
import io.github.josuegalre.mando.features.hotspot.TetherHelper
import io.github.josuegalre.mando.features.proximity.LockOnLeaveManager
import io.github.josuegalre.mando.pairing.CodePairActivity
import io.github.josuegalre.mando.pairing.PairingMethods
import io.github.josuegalre.mando.pairing.QRScanActivity
import io.github.josuegalre.mando.pairing.ShowQrActivity
import io.github.josuegalre.mando.protocol.DeviceType
import io.github.josuegalre.mando.protocol.detectDeviceType
import io.github.josuegalre.mando.service.SyncForegroundService
import io.github.josuegalre.mando.ui.MainActivity
import io.github.josuegalre.mando.ui.MandoCursor
import io.github.josuegalre.mando.ui.PrimaryAction
import io.github.josuegalre.mando.ui.SettingsGroup
import io.github.josuegalre.mando.ui.SettingsMenuRow
import io.github.josuegalre.mando.ui.collectWhileBound
import io.github.josuegalre.mando.ui.isDeviceAdminActive
import io.github.josuegalre.mando.ui.isNotificationListenerEnabled
import io.github.josuegalre.mando.ui.nearbyPermissions
import kotlinx.coroutines.launch

/**
 * First-run guided setup: "do you have another device?" → pairing, then a permissions
 * walkthrough, then a one-time hotspot-mechanism probe — chrome around the mechanisms
 * [MainActivity]'s `ConnectHomeScreen` already exposes as individual "Grant X" buttons, not
 * a rewrite of them (see `HANDOFF_ONBOARDING_AND_POLISH.md` Phase 2). Shown once
 * ([OnboardingPreferences.isCompleted]); re-enterable later via [MainActivity]'s own
 * "Run Setup Again" button, since permissions can be revoked out-of-band (Settings, an OS
 * update) and the hotspot mechanism that works can change across an OS upgrade.
 */
class OnboardingActivity : ComponentActivity() {

    private var boundService by androidx.compose.runtime.mutableStateOf<SyncForegroundService?>(null)
    private var serviceConnection: ServiceConnection? = null

    private var pairedTick by androidx.compose.runtime.mutableIntStateOf(0)
    private var notificationPermissionGranted by androidx.compose.runtime.mutableStateOf(true)
    private val requestNotificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            notificationPermissionGranted = granted
        }

    private var bluetoothPermissionGranted by androidx.compose.runtime.mutableStateOf(false)
    private val requestBluetoothPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            bluetoothPermissionGranted = results.values.all { it }
        }

    private var deviceAdminActive by androidx.compose.runtime.mutableStateOf(false)
    private val requestDeviceAdmin =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            deviceAdminActive = isDeviceAdminActive(this)
        }

    private var notificationAccessGranted by androidx.compose.runtime.mutableStateOf(false)
    private var dndAccessGranted by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val myDeviceType = detectDeviceType(applicationContext)

        // MainActivity hands off to onboarding *before* it starts the sync service on a fresh
        // install, so start it here too — without it nothing listens or advertises on the network
        // (no mDNS registration, no server socket) and pairing from the onboarding screens fails
        // with "could not find <device> on the local network". Starting an already-running service
        // is a no-op.
        ContextCompat.startForegroundService(this, Intent(this, SyncForegroundService::class.java))

        // Same-process bind as MainActivity: gets a handle to the running service (ShizukuManager
        // for the hotspot probe step, etc.).
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                boundService = (binder as? SyncForegroundService.LocalBinder)?.service()
            }
            override fun onServiceDisconnected(name: ComponentName?) {
                boundService = null
            }
        }
        serviceConnection = connection
        bindService(Intent(this, SyncForegroundService::class.java), connection, Context.BIND_AUTO_CREATE)

        val prefs = OnboardingPreferences(applicationContext)
        // Pairing (scan or show) finishing with RESULT_OK moves onboarding on by itself.
        val pairingLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) pairedTick++
        }

        setContent {
            io.github.josuegalre.mando.ui.theme.ConnectTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    OnboardingFlow(
                        myDeviceType = myDeviceType,
                        onScanQr = { pairingLauncher.launch(Intent(this, QRScanActivity::class.java)) },
                        pairedTick = pairedTick,
                        onShowQr = { pairingLauncher.launch(Intent(this, ShowQrActivity::class.java)) },
                        onCode = { pairingLauncher.launch(Intent(this, CodePairActivity::class.java)) },
                        notificationAccessGranted = { notificationAccessGranted },
                        onEnableNotificationAccess = {
                            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        },
                        notificationPermissionGranted = { notificationPermissionGranted },
                        onRequestNotificationPermission = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        dndAccessGranted = { dndAccessGranted },
                        onRequestDndAccess = {
                            boundService?.dndSyncManager()?.let { startActivity(it.requestPolicyAccessIntent()) }
                        },
                        bluetoothPermissionGranted = { bluetoothPermissionGranted },
                        onRequestBluetoothPermission = { requestBluetoothPermissions.launch(nearbyPermissions()) },
                        deviceAdminActive = { deviceAdminActive },
                        onRequestDeviceAdmin = {
                            val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, LockOnLeaveManager.adminComponentName(this@OnboardingActivity))
                                putExtra(
                                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                                    "Lets Mando lock this screen when a paired phone leaves Bluetooth range."
                                )
                            }
                            requestDeviceAdmin.launch(intent)
                        },
                        shizukuState = (boundService?.shizukuManager()?.state).collectWhileBound(),
                        onRequestShizuku = {
                            val manager = boundService?.shizukuManager()
                            if (manager?.state?.value == ShizukuManager.State.NOT_RUNNING) {
                                packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")?.let(::startActivity)
                            } else manager?.requestPermission()
                        },
                        onProbeHotspotMechanisms = { onComplete ->
                            lifecycleScope.launch {
                                val available = TetherHelper.probeMechanisms(applicationContext, boundService?.shizukuManager())
                                onComplete(available)
                            }
                        },
                        onPersistPreferredMechanism = { id -> prefs.preferredHotspotMechanismId = id },
                        onFinish = {
                            prefs.isCompleted = true
                            startActivity(Intent(this, MainActivity::class.java))
                            finish()
                        }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Refresh the special-access permissions (no runtime-dialog result to observe)
        // whenever this screen resumes — same rationale as MainActivity's DisposableEffect:
        // these only change via a round-trip through Settings/another activity.
        notificationAccessGranted = isNotificationListenerEnabled(this)
        notificationPermissionGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        bluetoothPermissionGranted = nearbyPermissions().all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
        dndAccessGranted = getSystemService(android.app.NotificationManager::class.java).isNotificationPolicyAccessGranted
        deviceAdminActive = isDeviceAdminActive(this)
    }

    override fun onDestroy() {
        serviceConnection?.let { runCatching { unbindService(it) } }
        super.onDestroy()
    }
}

private enum class OnboardingStep { OTHER_DEVICE, PERMISSIONS, HOTSPOT_TEST, DONE }

@Composable
private fun OnboardingFlow(
    myDeviceType: DeviceType,
    pairedTick: Int,
    onScanQr: () -> Unit,
    onShowQr: () -> Unit,
    onCode: () -> Unit,
    notificationAccessGranted: () -> Boolean,
    onEnableNotificationAccess: () -> Unit,
    notificationPermissionGranted: () -> Boolean,
    onRequestNotificationPermission: () -> Unit,
    dndAccessGranted: () -> Boolean,
    onRequestDndAccess: () -> Unit,
    bluetoothPermissionGranted: () -> Boolean,
    onRequestBluetoothPermission: () -> Unit,
    deviceAdminActive: () -> Boolean,
    onRequestDeviceAdmin: () -> Unit,
    shizukuState: ShizukuManager.State?,
    onRequestShizuku: () -> Unit,
    onProbeHotspotMechanisms: ((List<HotspotToggleMechanism>) -> Unit) -> Unit,
    onPersistPreferredMechanism: (String?) -> Unit,
    onFinish: () -> Unit
) {
    var step by rememberSaveable { mutableStateOf(OnboardingStep.OTHER_DEVICE) }
    // A completed pairing on the first step moves straight on to permissions.
    androidx.compose.runtime.LaunchedEffect(pairedTick) {
        if (pairedTick > 0 && step == OnboardingStep.OTHER_DEVICE) step = OnboardingStep.PERMISSIONS
    }
    val steps = OnboardingStep.entries.filter { it != OnboardingStep.HOTSPOT_TEST || myDeviceType == DeviceType.ANDROID_PHONE }
    val index = steps.indexOf(step)
    BackHandler(enabled = index > 0) { step = steps[index - 1] }

    val progress by animateFloatAsState((index + 1) / steps.size.toFloat(),
        MaterialTheme.motionScheme.defaultEffectsSpec(), label = "setup progress")
    Scaffold { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).wrapContentWidth().widthIn(max = 600.dp)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(painterResource(R.drawable.ic_tile_mando), null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
                Text("Mando", Modifier.weight(1f), style = MaterialTheme.typography.titleLargeEmphasized)
                Text("${index + 1} / ${steps.size}", style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LinearWavyProgressIndicator(
                progress = { progress }, waveSpeed = 0.dp,
                modifier = Modifier.fillMaxWidth()
            )
            Crossfade(step, animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(), label = "onboarding_step") { targetStep ->
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    when (targetStep) {
                        OnboardingStep.OTHER_DEVICE -> OtherDeviceStep(
                            onScanQr = onScanQr,
                            onShowQr = onShowQr,
                            onCode = onCode,
                            onContinue = { step = OnboardingStep.PERMISSIONS }
                        )
                        OnboardingStep.PERMISSIONS -> PermissionsStep(
                            myDeviceType = myDeviceType,
                            notificationAccessGranted = notificationAccessGranted(),
                            onEnableNotificationAccess = onEnableNotificationAccess,
                            notificationPermissionGranted = notificationPermissionGranted(),
                            onRequestNotificationPermission = onRequestNotificationPermission,
                            dndAccessGranted = dndAccessGranted(),
                            onRequestDndAccess = onRequestDndAccess,
                            bluetoothPermissionGranted = bluetoothPermissionGranted(),
                            onRequestBluetoothPermission = onRequestBluetoothPermission,
                            deviceAdminActive = deviceAdminActive(),
                            onRequestDeviceAdmin = onRequestDeviceAdmin,
                            myIsNonPhone = myDeviceType != DeviceType.ANDROID_PHONE,
                            shizukuState = shizukuState,
                            onRequestShizuku = onRequestShizuku,
                            // Only a phone can ever provide Instant Hotspot (see
                            // docs/ble-hotspot-protocol.md's "GATT roles") — the
                            // hotspot-mechanism probe step is meaningless for a
                            // tablet/anything else, which never calls
                            // TetherHelper.setHotspotEnabled as a provider.
                            onContinue = {
                                step = if (myDeviceType == DeviceType.ANDROID_PHONE) {
                                    OnboardingStep.HOTSPOT_TEST
                                } else {
                                    OnboardingStep.DONE
                                }
                            }
                        )
                        OnboardingStep.HOTSPOT_TEST -> HotspotTestStep(
                            onProbe = onProbeHotspotMechanisms,
                            onPersistPreferredMechanism = onPersistPreferredMechanism,
                            onContinue = { step = OnboardingStep.DONE }
                        )
                        OnboardingStep.DONE -> DoneStep(onFinish = onFinish)
                    }
                }
            }
        }
    }
}

@Composable
private fun OtherDeviceStep(onScanQr: () -> Unit, onShowQr: () -> Unit, onCode: () -> Unit, onContinue: () -> Unit) {
    MandoCursor(Modifier.size(88.dp))
    Text("Connect your Mac", style = MaterialTheme.typography.displaySmallEmphasized)
    Text(
        "On the same network, open Mando on your Mac and choose Pair New Device.",
        style = MaterialTheme.typography.bodyLarge
    )
    PairingMethods(onScanQr, onShowQr, onCode)
    TextButton(onClick = onContinue) { Text("Skip for now") }
}

@Composable
private fun PermissionsStep(
    myDeviceType: DeviceType,
    notificationAccessGranted: Boolean,
    onEnableNotificationAccess: () -> Unit,
    notificationPermissionGranted: Boolean,
    onRequestNotificationPermission: () -> Unit,
    dndAccessGranted: Boolean,
    onRequestDndAccess: () -> Unit,
    bluetoothPermissionGranted: Boolean,
    onRequestBluetoothPermission: () -> Unit,
    deviceAdminActive: Boolean,
    onRequestDeviceAdmin: () -> Unit,
    myIsNonPhone: Boolean,
    shizukuState: ShizukuManager.State?,
    onRequestShizuku: () -> Unit,
    onContinue: () -> Unit
) {
    Text("Choose what to share", style = MaterialTheme.typography.headlineMediumEmphasized)
    Text("Allow only what you use. You can change access later in Permissions.")

    SettingsGroup {
        if (!notificationPermissionGranted) {
            SettingsMenuRow("Post notifications", "Show sync status and alerts from paired devices.",
                onClick = onRequestNotificationPermission)
        }
        if (myDeviceType == DeviceType.ANDROID_PHONE && !notificationAccessGranted) {
            SettingsMenuRow("Notification mirroring", "Show this phone’s notifications on paired devices.",
                onClick = onEnableNotificationAccess)
        }
        if (!dndAccessGranted) {
            SettingsMenuRow("Do Not Disturb sync", "Keep Focus and Do Not Disturb in sync.", onClick = onRequestDndAccess)
        }
        if (!bluetoothPermissionGranted) {
            SettingsMenuRow("Bluetooth", "Detect nearby devices for Lock when I leave.", onClick = onRequestBluetoothPermission)
        }
        if (myIsNonPhone && !deviceAdminActive) {
            SettingsMenuRow("Device admin", "Let a paired phone lock this device when it leaves Bluetooth range.",
                onClick = onRequestDeviceAdmin)
        }
        if (shizukuState == ShizukuManager.State.NOT_RUNNING || shizukuState == ShizukuManager.State.NOT_CONNECTED) {
            SettingsMenuRow(if (shizukuState == ShizukuManager.State.NOT_RUNNING) "Start Shizuku" else "Allow Shizuku",
                "Enable background clipboard sync, mirroring and Universal Control.", onClick = onRequestShizuku)
        }
    }
    PrimaryAction("Continue", onClick = onContinue)
}

@Composable
private fun HotspotTestStep(
    onProbe: ((List<HotspotToggleMechanism>) -> Unit) -> Unit,
    onPersistPreferredMechanism: (String?) -> Unit,
    onContinue: () -> Unit
) {
    var probed by remember { mutableStateOf(false) }
    var available by remember { mutableStateOf<List<HotspotToggleMechanism>>(emptyList()) }

    Text("Instant Hotspot", style = MaterialTheme.typography.headlineMediumEmphasized)
    Text(
        "Check how paired devices can start this phone’s hotspot. Sharing stays off until you enable it.",
        style = MaterialTheme.typography.bodyLarge
    )

    if (!probed) {
        PrimaryAction("Check compatibility") {
            onProbe { result ->
                available = result
                onPersistPreferredMechanism(result.firstOrNull()?.id)
                probed = true
            }
        }
        TextButton(onClick = onContinue) { Text("Skip for now") }
    } else {
        Text(
            if (available.isEmpty()) {
                "No hotspot method is available yet on this device — grant a permission " +
                    "above (or install Shizuku) and try again from Settings later."
            } else {
                "Found ${available.size} working method(s): ${available.joinToString { it.id }}. " +
                    "Mando will use ${available.first().id} by default."
            },
            style = MaterialTheme.typography.bodySmall
        )
        PrimaryAction("Continue", onClick = onContinue)
    }
}

@Composable
private fun DoneStep(onFinish: () -> Unit) {
    MandoCursor(Modifier.size(88.dp))
    Text("Ready to go", style = MaterialTheme.typography.displaySmallEmphasized)
    Text(
        "Choose your device on the home screen. Tap the trackpad to move the pointer or the keyboard to type.",
        style = MaterialTheme.typography.bodyLarge
    )
    PrimaryAction("Open Mando", onClick = onFinish)
}
