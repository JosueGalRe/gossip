package io.github.josuegalre.mando.features.handoff

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import io.github.josuegalre.mando.features.screenmirror.ShizukuShell
import io.github.josuegalre.mando.protocol.Envelope
import io.github.josuegalre.mando.transport.EnvelopeHandler
import io.github.josuegalre.mando.transport.MessageRouter
import io.github.josuegalre.mando.util.Log
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * What a computer hands to this phone (this fork): `url.open` opens an http(s) link, `phone.dial` calls a number.
 *
 * With Shizuku the phone starts it at once, as a tap would (`am start` at shell UID, arguments passed as an array, never
 * through a shell). Without it Android blocks a background app from starting an activity, so a notification does it on a
 * tap instead. Only an http(s) URL or a dialable number gets through [HandoffRules]; an `intent:` or `file:` URI could reach
 * components a link never should.
 */
class HandoffManager(
    private val context: Context,
    private val messageRouter: MessageRouter,
    private val scope: CoroutineScope,
    private val shizukuReady: () -> Boolean
) {
    private val urlHandler = EnvelopeHandler { envelope ->
        HandoffRules.url(envelope.string("url"))?.let { url -> start(Intent.ACTION_VIEW, url, "Open on this phone", url) }
            ?: Log.w(TAG, "url.open refused: not an http(s) link")
    }
    private val dialHandler = EnvelopeHandler { envelope ->
        HandoffRules.number(envelope.string("number"))?.let { number ->
            start(Intent.ACTION_CALL, "tel:" + Uri.encode(number), "Call $number", number)
        } ?: Log.w(TAG, "phone.dial refused: not a phone number")
    }

    fun start() {
        messageRouter.register(URL_TYPE, urlHandler)
        messageRouter.register(DIAL_TYPE, dialHandler)
    }

    fun stop() {
        messageRouter.unregister(urlHandler)
        messageRouter.unregister(dialHandler)
    }

    private fun start(action: String, data: String, title: String, text: String) {
        scope.launch(Dispatchers.IO) {
            val started = shizukuReady() && runCatching {
                val process = ShizukuShell.exec("am", "start", "-a", action, "-d", data)
                process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0
            }.onFailure { Log.w(TAG, "am start failed: ${it.message}") }.getOrDefault(false)
            if (!started) notifyInstead(action, data, title, text)
        }
    }

    /** A tap opens it: a call becomes the dialer with the number filled in, since only shell UID may call right away. */
    private fun notifyInstead(action: String, data: String, title: String, text: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "From your computer", NotificationManager.IMPORTANCE_HIGH))
        val intent = Intent(if (action == Intent.ACTION_CALL) Intent.ACTION_DIAL else action, Uri.parse(data))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val tap = PendingIntent.getActivity(context, data.hashCode(), intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        runCatching { manager.notify(NOTIFICATION_BASE + (data.hashCode() and 0xFFFF), notification) }
    }

    private fun Envelope.string(key: String): String? = runCatching { payload[key]?.jsonPrimitive?.contentOrNull }.getOrNull()

    companion object {
        private const val TAG = "HandoffManager"
        const val URL_TYPE = "url.open"
        const val DIAL_TYPE = "phone.dial"
        private const val CHANNEL_ID = "handoff"
        private const val NOTIFICATION_BASE = 0x4A00000
    }
}

/** What [HandoffManager] accepts from a computer. */
object HandoffRules {
    /** An absolute http(s) URL with a host, at most 2048 characters and no whitespace; anything else is refused. */
    fun url(raw: String?): String? {
        val text = raw?.trim() ?: return null
        if (text.isEmpty() || text.length > 2048 || text.any { it.isWhitespace() || it.isISOControl() }) return null
        val scheme = text.substringBefore("://", "").lowercase()
        if (scheme != "http" && scheme != "https") return null
        val host = text.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringAfter('@')
        return text.takeIf { host.isNotEmpty() }
    }

    /** Digits with an optional leading `+`, and `*`/`#` for codes; spaces, dashes, dots and brackets are dropped. */
    fun number(raw: String?): String? {
        val cleaned = raw?.filterNot { it == ' ' || it == '-' || it == '.' || it == '(' || it == ')' } ?: return null
        return cleaned.takeIf { Regex("""\+?[0-9*#]{2,20}""").matches(it) }
    }
}
