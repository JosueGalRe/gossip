package io.github.josuegalre.mando.features.filetransfer

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import io.github.josuegalre.mando.R
import io.github.josuegalre.mando.crypto.TrustedDevicesStore
import io.github.josuegalre.mando.service.SyncForegroundService
import io.github.josuegalre.mando.transport.MessageRouter
import io.github.josuegalre.mando.transport.TransportManager
import io.github.josuegalre.mando.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Runs [FileTransferManager] for the foreground service (this fork; upstream ships the protocol but nothing starts it): an
 * offer is a notification with Accept and Decline, progress and outcomes replace it, and a received file lands in Download.
 */
class FileTransferHost(
    private val context: Context,
    private val transport: TransportManager,
    messageRouter: MessageRouter,
    selfId: String,
    private val trustedDevices: TrustedDevicesStore,
    serviceScope: CoroutineScope,
) {
    private val scope = CoroutineScope(serviceScope.coroutineContext + Dispatchers.IO)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    /** Where a received file was saved, by transfer id. */
    private val saved = ConcurrentHashMap<String, Uri>()
    /** When each transfer's progress was last shown; [Long.MAX_VALUE] once it ended. */
    private val shownAt = ConcurrentHashMap<String, Long>()

    private val manager = FileTransferManager(
        messageRouter = messageRouter,
        scope = scope,
        selfId = selfId,
        partDir = File(context.cacheDir, "incoming"),
        sendEnvelope = { envelope, raw -> if (raw == null) transport.send(envelope) else transport.send(envelope, raw) },
        isConnected = { it in transport.connectedDeviceIds.value },
        pendingOutboundBytes = { transport.pendingOutboundBytes() },
        peerName = ::peerName,
        saveToDownloads = { part, name ->
            runCatching { save(part, name) }.onFailure { Log.w(TAG, "Could not save a received file: ${it.message}") }.getOrNull()
        },
        // The partial file and its copy in Download exist at once.
        freeSpace = { context.cacheDir.usableSpace / 2 },
        onOffer = ::ask,
        onChanged = ::show,
    )

    fun start() {
        notifications.createNotificationChannel(NotificationChannel(OFFERS, "Incoming files", NotificationManager.IMPORTANCE_HIGH))
        notifications.createNotificationChannel(NotificationChannel(TRANSFERS, "File transfers", NotificationManager.IMPORTANCE_DEFAULT))
        manager.start()
        transport.setRawHandler(CHUNK, manager::onRawChunk)
        scope.launch {
            var known = emptySet<String>()
            transport.connectedDeviceIds.collect { now -> (now - known).forEach { manager.onPeerConnected(it) }; known = now }
        }
        FileTransferHolder.manager = manager
        FileTransferHolder.sendUri = ::send
    }

    fun stop() {
        transport.setRawHandler(CHUNK, null)
        manager.shutdown()
        if (FileTransferHolder.manager === manager) {
            FileTransferHolder.manager = null
            FileTransferHolder.sendUri = null
        }
    }

    /** The prompt's Accept or Decline. */
    fun answer(transferId: String, accept: Boolean) {
        notifications.cancel(transferId, NOTIFICATION_ID)
        scope.launch { runCatching { manager.respond(transferId, accept) }.onFailure { Log.w(TAG, "Could not answer: ${it.message}") } }
    }

    private fun send(peerId: String, uri: Uri) {
        // Opened on the caller's thread: the share sheet's read grant ends with its activity.
        val source = runCatching { UriFileSource(context.contentResolver, uri) }
        scope.launch {
            source.mapCatching { manager.sendFile(peerId, it) }.onFailure {
                runCatching { source.getOrNull()?.close() }
                post(uri.toString(), builder(TRANSFERS, "Couldn't send ${source.getOrNull()?.name ?: "the file"}", it.message ?: "It can't be read"))
            }
        }.invokeOnCompletion { if (it != null) runCatching { source.getOrNull()?.close() } }
    }

    private fun ask(offer: IncomingOffer) {
        fun action(accept: Boolean) = PendingIntent.getService(
            context, 0,
            // The data tells one transfer's intents from another's: extras don't count when Android compares them.
            Intent(context, SyncForegroundService::class.java).setAction(SyncForegroundService.ACTION_FILE_ANSWER)
                .setData(Uri.parse("gossip:file/${Uri.encode(offer.transferId)}/$accept"))
                .putExtra(SyncForegroundService.EXTRA_TRANSFER_ID, offer.transferId)
                .putExtra(SyncForegroundService.EXTRA_ACCEPT, accept),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        post(
            offer.transferId,
            builder(OFFERS, "${offer.peerName} wants to send a file", "${offer.name} · ${Formatter.formatShortFileSize(context, offer.size)}")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                // The manager declines by itself then.
                .setTimeoutAfter(OFFER_TIMEOUT_MS)
                .addAction(0, "Accept", action(true))
                .addAction(0, "Decline", action(false))
        )
    }

    private fun show(info: TransferInfo) {
        val id = info.transferId
        val peer = peerName(info.peerId)
        val direction = if (info.outgoing) "To $peer" else "From $peer"
        val ended = info.state in ENDED
        // Android drops updates that come too fast, and a late progress must not replace the outcome.
        val now = SystemClock.elapsedRealtime()
        val last = shownAt[id]
        if (last == Long.MAX_VALUE || (!ended && last != null && now - last < PROGRESS_EVERY_MS)) return
        shownAt[id] = if (ended) Long.MAX_VALUE else now
        when (info.state) {
            "done" -> post(id, builder(TRANSFERS, if (info.outgoing) "Sent ${info.name}" else "Received ${info.name}", direction).apply {
                saved.remove(id)?.let { setContentIntent(openIntent(it)) }
            })
            "rejected" -> post(id, builder(TRANSFERS, "$peer declined ${info.name}", direction))
            "failed" -> post(id, builder(TRANSFERS, "Couldn't ${if (info.outgoing) "send" else "receive"} ${info.name}", direction))
            "cancelled" -> notifications.cancel(id, NOTIFICATION_ID)
            else -> post(id, builder(TRANSFERS, if (info.outgoing) "Sending ${info.name}" else "Receiving ${info.name}", direction)
                .setSilent(true)
                .setProgress(100, if (info.size > 0) (info.bytes * 100 / info.size).toInt() else 0, info.state == "offered"))
        }
    }

    private fun openIntent(uri: Uri) = PendingIntent.getActivity(
        context, 0,
        Intent(Intent.ACTION_VIEW).setDataAndType(uri, context.contentResolver.getType(uri))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun builder(channel: String, title: String, text: String) = NotificationCompat.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_tile_mando)
        .setContentTitle(title)
        .setContentText(text)
        .setAutoCancel(true)

    /** Without the notification permission a file can still be sent, just not seen here. */
    private fun post(tag: String, builder: NotificationCompat.Builder) {
        runCatching { notifications.notify(tag, NOTIFICATION_ID, builder.build()) }
    }

    private fun peerName(id: String) = trustedDevices.getDevice(id)?.deviceName ?: "A paired device"

    /** Copies [part] into Download and returns the name it got; MediaStore numbers one that is taken. */
    private fun save(part: File, name: String): String {
        val resolver = context.contentResolver
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime ?: "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }) ?: throw IOException("Download refused it")
        try {
            (resolver.openOutputStream(uri) ?: throw IOException("Download can't be written")).use { out ->
                part.inputStream().use { it.copyTo(out) }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        saved[part.nameWithoutExtension] = uri
        return resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: name
    }

    companion object {
        private const val TAG = "FileTransferHost"
        private const val CHUNK = "file.chunk"
        private const val OFFERS = "gossip_file_offers"
        private const val TRANSFERS = "gossip_file_transfers"
        private const val OFFER_TIMEOUT_MS = 120_000L
        private const val PROGRESS_EVERY_MS = 500L
        private val ENDED = setOf("done", "failed", "rejected", "cancelled")
        /** One per transfer, told apart by its tag. The notification listener never mirrors these. */
        const val NOTIFICATION_ID = 4109
    }
}
