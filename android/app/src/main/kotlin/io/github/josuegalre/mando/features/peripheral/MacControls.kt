package io.github.josuegalre.mando.features.peripheral

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.widget.Toast
import io.github.josuegalre.mando.R
import io.github.josuegalre.mando.protocol.DeviceType
import io.github.josuegalre.mando.service.MandoStatus
import io.github.josuegalre.mando.service.SyncForegroundService
import io.github.josuegalre.mando.transport.TransportManager
import kotlinx.coroutines.CoroutineScope

/**
 * The connected Mac's media and volume keys in the notification shade, and its lock in a Quick Settings tile. Both send
 * `peripheral.input` (a media `key`, or kind `lock`), so the Mac's "Phone as trackpad & keyboard" switch gates them as it
 * gates the trackpad. The Mac does not say what it plays, so the notification is keys, not a player with a title.
 */
class MacControls(
    private val context: Context,
    private val transport: TransportManager,
    private val selfId: String,
    private val scope: CoroutineScope,
) {
    private val senders = mutableMapOf<String, PeripheralInputSender>()
    private val manager = context.getSystemService(NotificationManager::class.java)

    /** Presses [key] on the Mac [status] shows, or says why the Mac won't take it. */
    fun press(status: MandoStatus, key: String) {
        val macId = target(status) ?: return
        if (key !in KEYS) return
        val name = status.deviceName ?: "Your Mac"
        TrackpadStatus.problem(name, connected = true, transport.state(macId, TrackpadStatus.SLOT))?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
        }
        val sender = senders.getOrPut(macId) { PeripheralInputSender(transport, selfId, macId, scope) }
        if (key == LOCK) sender.lock() else sender.key(key)
    }

    /** The media notification while [enabled] and a Mac is connected; gone otherwise. */
    fun show(status: MandoStatus, enabled: Boolean) {
        if (!enabled || target(status) == null) return manager.cancel(NOTIFICATION_ID)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Mac controls", NotificationManager.IMPORTANCE_LOW))
        val keys = listOf(
            Triple("volumedown", R.drawable.ic_mac_volume_down, "Volume down"),
            Triple("previous", R.drawable.ic_mac_previous, "Previous"),
            Triple("playpause", R.drawable.ic_mac_play_pause, "Play or pause"),
            Triple("next", R.drawable.ic_mac_next, "Next"),
            Triple("volumeup", R.drawable.ic_mac_volume_up, "Volume up"),
        )
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_widget_laptop)
            .setContentTitle(status.deviceName ?: "Mac")
            .setContentText("Media keys")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setStyle(Notification.MediaStyle().setShowActionsInCompactView(1, 2, 3))
        keys.forEachIndexed { index, (key, icon, title) ->
            builder.addAction(Notification.Action.Builder(Icon.createWithResource(context, icon), title, pressIntent(context, key, 30 + index)).build())
        }
        runCatching { manager.notify(NOTIFICATION_ID, builder.build()) }
    }

    fun stop() {
        manager.cancel(NOTIFICATION_ID)
        senders.values.forEach { it.close() }
        senders.clear()
    }

    companion object {
        const val LOCK = "lock"
        private val KEYS = setOf("playpause", "next", "previous", "volumeup", "volumedown", "mute", LOCK)
        private const val CHANNEL_ID = "gossip_mac_controls"
        private const val NOTIFICATION_ID = 4108

        /** The Mac to send to: the device Gossip shows, when it is a connected Mac and Gossip isn't paused. */
        fun target(status: MandoStatus): String? =
            status.deviceId?.takeIf { status.deviceType == DeviceType.MAC && status.connected && !status.paused }

        /** Starts the running service to press [key] (it is already in the foreground, so this start is allowed). */
        fun pressIntent(context: Context, key: String, requestCode: Int): PendingIntent = PendingIntent.getService(
            context, requestCode,
            Intent(context, SyncForegroundService::class.java)
                .setAction(SyncForegroundService.ACTION_MAC_KEY).putExtra(SyncForegroundService.EXTRA_KEY, key),
            PendingIntent.FLAG_IMMUTABLE
        )
    }
}
