package io.github.josuegalre.mando.features.find

import android.annotation.SuppressLint
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import io.github.josuegalre.mando.protocol.Envelope
import io.github.josuegalre.mando.transport.TransportManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

internal fun locationEnvelope(self: String, mac: String, latitude: Double, longitude: Double, accuracy: Float, time: Long): Envelope? {
    if (mac.isBlank() || latitude !in -90.0..90.0 || longitude !in -180.0..180.0 ||
        !accuracy.isFinite() || accuracy <= 0 || accuracy > 100_000 || time <= 0) return null
    return Envelope(type = "device.location", senderId = self, recipientId = mac, ttl = 0, payload = buildJsonObject {
        put("latitudeE6", (latitude * 1e6).roundToInt())
        put("longitudeE6", (longitude * 1e6).roundToInt())
        put("accuracy", accuracy.roundToInt().coerceAtLeast(1))
        put("timestamp", time)
    })
}

/** A single in-memory fix. Reconnect sends the newest fix, never a trail or a mesh-wide state slot. */
@SuppressLint("MissingPermission") // The foreground service checks coarse permission before entering this scope.
internal suspend fun shareLastLocation(
    manager: LocationManager, transport: TransportManager, mac: String, stillAllowed: () -> Boolean
) {
    val latest = MutableStateFlow<Location?>(null)
    val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (location.hasAccuracy() && location.time > (latest.value?.time ?: 0)) latest.value = location
        }
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
        @Deprecated("For Android 10")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }
    val provider = LocationManager.NETWORK_PROVIDER
    require(manager.isProviderEnabled(provider))
    manager.getLastKnownLocation(provider)?.let(listener::onLocationChanged)
    try {
        manager.requestLocationUpdates(provider, 15 * 60_000L, 100f, listener, Looper.getMainLooper())
        val reachable = combine(transport.connectedDeviceIds, transport.relayedDeviceIds) { direct, relay ->
            mac in direct || mac in relay
        }.distinctUntilChanged()
        combine(latest, reachable) { fix, online -> fix?.takeIf { online } }.collect { fix ->
            if (fix == null || !stillAllowed()) return@collect
            val envelope = locationEnvelope(transport.identityKeyStore.deviceId, mac, fix.latitude, fix.longitude,
                fix.accuracy, fix.time) ?: return@collect
            runCatching { transport.send(envelope) }
        }
    } finally {
        manager.removeUpdates(listener)
    }
}
