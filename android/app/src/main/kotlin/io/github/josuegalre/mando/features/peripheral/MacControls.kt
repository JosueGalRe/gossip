package io.github.josuegalre.mando.features.peripheral

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.DecoratedMediaCustomViewStyle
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

    init {
        // An older build may have left its standalone controls in the shade across an update.
        context.getSystemService(NotificationManager::class.java).cancel(4108)
    }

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

    fun addToNotification(builder: NotificationCompat.Builder, title: String, summary: String, pause: PendingIntent) {
        // Android has five media action slots. Keep Pause sync beside the status, not among the Mac keys.
        builder.setCustomBigContentView(RemoteViews(context.packageName, R.layout.notification_mac_status).apply {
            setTextViewText(R.id.mac_title, title)
            setTextViewText(R.id.mac_summary, summary)
            setOnClickPendingIntent(R.id.pause_sync, pause)
        })
        builder.setStyle(DecoratedMediaCustomViewStyle().setShowActionsInCompactView(1, 2, 3))
        MEDIA_KEYS.forEachIndexed { index, (key, icon, label) ->
            builder.addAction(icon, label, pressIntent(context, key, 30 + index))
        }
    }

    fun stop() {
        senders.values.forEach { it.close() }
        senders.clear()
    }

    companion object {
        const val LOCK = "lock"
        private val MEDIA_KEYS = listOf(
            Triple("volumedown", R.drawable.ic_mac_volume_down, "Volume down"),
            Triple("previous", R.drawable.ic_mac_previous, "Previous"),
            Triple("playpause", R.drawable.ic_mac_play_pause, "Play or pause"),
            Triple("next", R.drawable.ic_mac_next, "Next"),
            Triple("volumeup", R.drawable.ic_mac_volume_up, "Volume up"),
        )
        private val KEYS = MEDIA_KEYS.map { it.first } + listOf("mute", LOCK)

        /** The Mac to send to: the device Mando shows, when it is a connected Mac and sync isn't paused. */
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
