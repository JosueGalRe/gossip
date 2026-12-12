package io.github.josuegalre.mando.features.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import io.github.josuegalre.mando.util.Log
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val TAG = "NetworkState"

/**
 * This fork, phones only: publishes how the phone is online as the `network.state` state slot, for the Droppy droplet:
 * `{transport: "wifi" | "cellular" | "ethernet" | "none", level: 0-4}`, `level` (signal bars) only when known. Republished on
 * a change of network or of bars; the core ignores an unchanged value and keeps the slot correct across reconnects, so there
 * is no resync here. Not under a feature prefix, so no switch turns it off.
 */
class NetworkStateManager(
    context: Context,
    /** [io.github.josuegalre.mando.transport.TransportManager.setState]. */
    private val setState: (slot: String, value: JsonElement?) -> Unit
) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val telephony = context.getSystemService(TelephonyManager::class.java)
    private val mainExecutor = context.mainExecutor

    @Volatile private var capabilities: NetworkCapabilities? = null
    @Volatile private var cellLevel: Int? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            capabilities = caps
            publish()
        }

        override fun onLost(network: Network) {
            capabilities = null
            publish()
        }
    }

    /** Signal bars without a permission: `SignalStrengthsListener` needs none (API 31+; older phones report no cellular bars). */
    private val signalCallback: TelephonyCallback? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener {
            override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
                cellLevel = signalStrength.level
                publish()
            }
        }
    } else null

    fun start() {
        runCatching { connectivity?.registerDefaultNetworkCallback(networkCallback) }
            .onFailure { Log.w(TAG, "registerDefaultNetworkCallback failed: ${it.message}") }
        val signal = signalCallback
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && signal != null) {
            runCatching { telephony?.registerTelephonyCallback(mainExecutor, signal) }
                .onFailure { Log.w(TAG, "registerTelephonyCallback failed: ${it.message}") }
        }
        publish()
    }

    fun stop() {
        runCatching { connectivity?.unregisterNetworkCallback(networkCallback) }
        val signal = signalCallback
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && signal != null) {
            runCatching { telephony?.unregisterTelephonyCallback(signal) }
        }
    }

    @Synchronized
    private fun publish() {
        val caps = capabilities
        val (transport, level) = when {
            caps == null -> "none" to null
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                // Unspecified behind a VPN, whose capabilities carry no signal of their own.
                "wifi" to caps.signalStrength.takeIf { it != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED }?.let(::wifiLevel)
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular" to cellLevel
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet" to null
            else -> "none" to null
        }
        setState(SLOT, payload(transport, level))
    }

    companion object {
        const val SLOT = "network.state"

        /** Wi-Fi RSSI (dBm) to 0-4 bars, the thresholds Android's own status bar uses. */
        fun wifiLevel(rssi: Int): Int = when {
            rssi >= -55 -> 4
            rssi >= -66 -> 3
            rssi >= -77 -> 2
            rssi >= -88 -> 1
            else -> 0
        }

        fun payload(transport: String, level: Int?): JsonObject = buildJsonObject {
            put("transport", transport)
            level?.let { put("level", it.coerceIn(0, 4)) }
        }
    }
}
