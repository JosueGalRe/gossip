package io.github.josuegalre.mando.service

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import io.github.josuegalre.mando.features.battery.BatteryState
import io.github.josuegalre.mando.protocol.DeviceType
import io.github.josuegalre.mando.transport.Connectivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What Mando is doing, in one place, for the status notification, the Quick Settings tile, the widget and the home. */
data class MandoStatus(
    val paused: Boolean = false,
    val deviceId: String? = null,
    val deviceName: String? = null,
    val deviceType: DeviceType? = null,
    val reach: Connectivity = Connectivity.NONE,
    val battery: BatteryState? = null,
    val searching: Boolean = false
) {
    val connected: Boolean get() = reach != Connectivity.NONE

    /** "Local network · 82%", "Through the relay", "Looking for MacBook…", "Paused". */
    val summary: String
        get() = when {
            paused -> "Paused"
            deviceName == null -> "No devices paired"
            !connected -> if (searching) "Looking for $deviceName…" else "Not connected"
            else -> connectionSummary(compact = false)
        }

    internal fun connectionSummary(compact: Boolean): String {
        val route = when (reach) {
            Connectivity.DIRECT -> if (compact) "Local" else "Local network"
            Connectivity.RELAYED -> if (compact) "Relay" else "Through the relay"
            Connectivity.MESH -> if (compact) "Mesh" else "Through another device"
            Connectivity.NONE -> return "Not connected"
        }
        return listOfNotNull(route, battery?.let { "${it.level}%" + if (it.isCharging) " ⚡" else "" }).joinToString(" · ")
    }
}

/**
 * Mando's on/off switch and its published [status]. Paused means the sync service is stopped (connections, Bluetooth,
 * notification and clipboard sharing all end) and stays stopped, across reboots, until resumed. Kept here rather than
 * in the service so the tile, the widget and the home screen read and drive it whether the service runs or not.
 */
class MandoControl private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("gossip_control", Context.MODE_PRIVATE)
    private val _status = MutableStateFlow(MandoStatus(paused = prefs.getBoolean(KEY_PAUSED, false)))
    val status: StateFlow<MandoStatus> = _status

    private val _quiet = MutableStateFlow(prefs.getBoolean(KEY_QUIET, false))
    /** The status notification kept out of the status bar (its channel at minimum importance). */
    val quiet: StateFlow<Boolean> = _quiet

    private val _macControls = MutableStateFlow(prefs.getBoolean(KEY_MAC_CONTROLS, false))
    /** Include the connected Mac's media keys in the sync notification. */
    val macControls: StateFlow<Boolean> = _macControls

    private val _phoneFiles = MutableStateFlow(prefs.getBoolean(KEY_PHONE_FILES, false))
    /** A paired computer may read this phone's shared storage (read-only; it also needs All files access). */
    val phoneFiles: StateFlow<Boolean> = _phoneFiles

    // Only a visible phone UI can start a location session. Never restore one after a restart.
    data class LocationShare(val mac: String, val precise: Boolean)
    val locationShare = MutableStateFlow<LocationShare?>(null)

    init {
        val trusted = io.github.josuegalre.mando.crypto.TrustedDevicesStore.getInstance(context)
        trusted.addChangeListener {
            locationShare.value?.let { if (!trusted.isTrusted(it.mac)) locationShare.compareAndSet(it, null) }
        }
    }

    val isPaused: Boolean get() = _status.value.paused

    fun pause() {
        locationShare.value = null
        prefs.edit().putBoolean(KEY_PAUSED, true).apply()
        publish(MandoStatus(paused = true))
        context.stopService(Intent(context, SyncForegroundService::class.java))
    }

    fun resume() {
        markResumed()
        ContextCompat.startForegroundService(context, Intent(context, SyncForegroundService::class.java))
    }

    /** The service is starting on its own (a resume intent from the widget): only the flag changes here. */
    internal fun markResumed() {
        prefs.edit().putBoolean(KEY_PAUSED, false).apply()
        if (isPaused) publish(MandoStatus())
    }

    fun setQuiet(quiet: Boolean) {
        prefs.edit().putBoolean(KEY_QUIET, quiet).apply()
        _quiet.value = quiet
    }

    fun setPhoneFiles(on: Boolean) {
        prefs.edit().putBoolean(KEY_PHONE_FILES, on).apply()
        _phoneFiles.value = on
    }

    fun setMacControls(on: Boolean) {
        prefs.edit().putBoolean(KEY_MAC_CONTROLS, on).apply()
        _macControls.value = on
    }

    /** From the running service: the paired device it shows and how it is reached. */
    internal fun publish(status: MandoStatus) {
        if (_status.value == status) return
        _status.value = status
        MandoTileService.refresh(context)
        io.github.josuegalre.mando.ui.MandoWidget.refresh(context)
    }

    companion object {
        private const val KEY_PAUSED = "paused"
        private const val KEY_QUIET = "quietNotification"
        private const val KEY_MAC_CONTROLS = "macControlsNotification"
        private const val KEY_PHONE_FILES = "phoneFilesOnComputer"

        @Volatile private var instance: MandoControl? = null
        fun getInstance(context: Context): MandoControl = instance ?: synchronized(this) {
            instance ?: MandoControl(context.applicationContext).also { instance = it }
        }
    }
}
