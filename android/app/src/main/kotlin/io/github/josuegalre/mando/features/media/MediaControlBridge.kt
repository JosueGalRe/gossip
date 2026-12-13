// Modified for Mando from vmd1/gossip.
package io.github.josuegalre.mando.features.media

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Base64
import io.github.josuegalre.mando.util.Log
import io.github.josuegalre.mando.crypto.IdentityKeyStore
import io.github.josuegalre.mando.protocol.Envelope
import io.github.josuegalre.mando.transport.EnvelopeHandler
import io.github.josuegalre.mando.transport.MessageRouter
import io.github.josuegalre.mando.transport.TransportManager
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import uniffi.gossip_ffi.CommandGuard as CoreCommandGuard
import uniffi.gossip_ffi.MediaAction

private const val TAG = "MediaControlBridge"

/** `type` values this unit registers in `schema/message-types.md`. */
object MediaMessageType {
    /** The synchronised state slot a phone keeps its now-playing state in. */
    const val NOWPLAYING_SLOT = "media.nowplaying"
    const val COMMAND = "media.command"
    /** Mac -> phone: the music stream's volume, an absolute `level` or one `direction` step (see `handleVolume`). */
    const val VOLUME = "media.volume"
    /** Mac -> phone (this fork): `shuffle` (bool) and/or `repeat` (`off`/`all`/`one`), set on the session. Idempotent. */
    const val MODE = "media.mode"
    /** Mac -> phone (this fork): jump to the queue item `queueId`. Jumping to the same item twice ends the same way. */
    const val QUEUE_PLAY = "media.queue_play"
    /** Playing Next rows sent at most: the current one and the next 25, which is all Droppy's queue shows. */
    const val QUEUE_LIMIT = 26

    /** The music-stream volume index for a 0-100 [level] on a stream whose maximum index is [max]. */
    fun volumeIndex(level: Int, max: Int): Int = Math.round(level.coerceIn(0, 100) / 100f * max).coerceIn(0, max)
}

/** Lets the notification listener tell [MediaControlBridge] that notification access is now available, so the bridge never
 *  has to poll for it. */
object MediaListenerAccess {
    @Volatile var onConnected: (() -> Unit)? = null
}

/**
 * Plain-data snapshot of a media session's now-playing state (android -> mac),
 * independent of `MediaController`/`MediaMetadata` so it can be unit tested and
 * JSON-encoded directly per the `media.nowplaying` payload shape in
 * `schema/message-types.md`.
 */
data class NowPlayingSnapshot(
    val title: String,
    val artist: String,
    val artBase64: String?,
    val isPlaying: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val packageName: String,
    /** This fork: the music stream's volume, 0-100. */
    val volume: Int? = null,
    /** This fork: `null` when the session does not report shuffle or repeat. */
    val shuffle: Boolean? = null,
    val repeat: String? = null,
    val queue: List<QueueEntry> = emptyList()
) {
    /** [art]: a small cover, base64 JPEG at most [MediaControlBridge.THUMB_SIDE] px, when the player gives one. */
    data class QueueEntry(val id: String, val title: String, val artist: String, val current: Boolean, val art: String? = null)

    fun toPayload(): JsonObject = buildJsonObject {
        put("title", title)
        put("artist", artist)
        artBase64?.let { put("artBase64", it) }
        put("isPlaying", isPlaying)
        put("positionMs", positionMs)
        put("durationMs", durationMs)
        put("packageName", packageName)
        volume?.let { put("volume", it) }
        shuffle?.let { put("shuffle", it) }
        repeat?.let { put("repeat", it) }
        if (queue.isNotEmpty()) {
            put("queue", kotlinx.serialization.json.buildJsonArray {
                queue.forEach { entry ->
                    add(buildJsonObject {
                        put("id", entry.id)
                        put("title", entry.title)
                        put("artist", entry.artist)
                        if (entry.current) put("current", true)
                        entry.art?.let { put("art", it) }
                    })
                }
            })
        }
    }
}

/**
 * Bridges the phone's active [MediaController] session(s) to the wire protocol:
 * mirrors now-playing state to the Mac as `media.nowplaying`, and translates incoming
 * `media.command` envelopes into [MediaController.getTransportControls] calls.
 *
 * Enumerating sessions via [MediaSessionManager.getActiveSessions] requires
 * notification-listener access bound to a listener service's `ComponentName`; Gossip's one
 * listener ([io.github.josuegalre.mando.features.notifications.NotificationListenerImpl]) is used.
 * If the user hasn't granted that access yet, [start] logs and no-ops rather than
 * crashing; call [start] again (e.g. on resume) once access may have been granted.
 */
class MediaControlBridge(
    private val context: Context,
    private val messageRouter: MessageRouter,
    private val transportManager: TransportManager,
    private val identityKeyStore: IdentityKeyStore
) {
    private val mediaSessionManager =
        context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
    /** `getActiveSessions` needs an enabled notification listener of this app: the same one that mirrors notifications
     *  ("Notification access" in Settings), so there is a single permission to grant. */
    private val listenerComponent = ComponentName(context, io.github.josuegalre.mando.features.notifications.NotificationListenerImpl::class.java)
    private val scope = CoroutineScope(Dispatchers.Main)
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var listening = false

    @Volatile private var activeController: MediaController? = null
    /** The same session through androidx.media: the framework controller has no shuffle or repeat, the compat one reads
     *  and sets them on Compat and Media3 sessions alike. */
    @Volatile private var compatController: MediaControllerCompat? = null
    /** The last artwork encoded, so a volume or position change does not compress the same bitmap again. */
    private var encodedArt: Pair<Bitmap, String>? = null
    /** Queue covers already encoded, by media id or icon URI; "" for one that could not be loaded. Main thread only. */
    private val thumbnails = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > 120
    }
    private val thumbnailsLoading = mutableSetOf<String>()
    /** Loads queue covers that come as a URI (a content provider or the player's CDN), one at a time. */
    private var thumbnailLoader: java.util.concurrent.ExecutorService? = null

    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = publishNowPlaying()
        override fun onMetadataChanged(metadata: MediaMetadata?) = publishNowPlaying()
        override fun onQueueChanged(queue: MutableList<android.media.session.MediaSession.QueueItem>?) = publishNowPlaying()
        override fun onSessionDestroyed() = refreshActiveSessions()
    }

    private val compatCallback = object : MediaControllerCompat.Callback() {
        override fun onShuffleModeChanged(shuffleMode: Int) = publishNowPlaying()
        override fun onRepeatModeChanged(repeatMode: Int) = publishNowPlaying()
    }

    /** The system's own volume broadcast: no public listener reports the music stream's level. */
    private val volumeReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, intent: android.content.Intent) {
            if (intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) == android.media.AudioManager.STREAM_MUSIC) {
                publishNowPlaying()
            }
        }
    }

    private val sessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers -> refreshActiveSessions(controllers) }
    private val mediaKeyListener = if (Build.VERSION.SDK_INT >= 33) {
        MediaSessionManager.OnMediaKeyEventSessionChangedListener { _, _ -> if (listening) refreshActiveSessions() }
    } else null

    private val commandHandler = EnvelopeHandler { envelope -> handleCommand(envelope) }
    private val volumeHandler = EnvelopeHandler { envelope -> handleVolume(envelope) }
    private val modeHandler = EnvelopeHandler { envelope -> handleMode(envelope) }
    private val queuePlayHandler = EnvelopeHandler { envelope -> handleQueuePlay(envelope) }
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
    /** A volume step is not idempotent either: each `commandId` is acted on once. Bounded. */
    private val volumeCommands = object : LinkedHashMap<String, Boolean>(16, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > 32
    }

    /** Acts on each `media.command` `commandId` once. `skipToNext()`/`skipToPrevious()` are not idempotent, so a duplicate delivery
     *  (retry, relay race, dedupe-cache eviction) must not skip twice; the bounded recently-handled cache and the validation
     *  are the core's `CommandGuard` (`desktop/core/src/features/media.rs`), shared with every platform. */
    private val commandGuard = CoreCommandGuard()

    /** Registers the `media.command` handler and starts observing active sessions. If notification access is not
     *  granted yet nothing polls: the listener service calls [MediaListenerAccess.onConnected] the moment access is
     *  granted (or the system reconnects it), which tries again. */
    fun start() {
        messageRouter.register(MediaMessageType.COMMAND, commandHandler)
        messageRouter.register(MediaMessageType.VOLUME, volumeHandler)
        messageRouter.register(MediaMessageType.MODE, modeHandler)
        messageRouter.register(MediaMessageType.QUEUE_PLAY, queuePlayHandler)
        androidx.core.content.ContextCompat.registerReceiver(
            context, volumeReceiver, android.content.IntentFilter("android.media.VOLUME_CHANGED_ACTION"),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
        )
        MediaListenerAccess.onConnected = { handler.post { tryListen() } }
        tryListen()
    }

    private fun tryListen() {
        if (listening) return
        try {
            mediaSessionManager.addOnActiveSessionsChangedListener(sessionsChangedListener, listenerComponent)
            listening = true
            if (Build.VERSION.SDK_INT >= 33 && mediaKeyListener != null) {
                try {
                    mediaSessionManager.addOnMediaKeyEventSessionChangedListener(context.mainExecutor, mediaKeyListener)
                } catch (_: SecurityException) {
                    Log.w(TAG, "Media button listener unavailable; following active sessions")
                }
            }
            refreshActiveSessions()
            return
        } catch (e: SecurityException) {
            // not enabled in Settings > Notification access yet
        }
        Log.w(TAG, "Notification access not granted to Mando; media controls unavailable until it is")
    }

    fun stop() {
        MediaListenerAccess.onConnected = null
        handler.removeCallbacksAndMessages(null)
        listening = false
        messageRouter.unregister(commandHandler)
        messageRouter.unregister(volumeHandler)
        messageRouter.unregister(modeHandler)
        messageRouter.unregister(queuePlayHandler)
        runCatching { context.unregisterReceiver(volumeReceiver) }
        runCatching { mediaSessionManager.removeOnActiveSessionsChangedListener(sessionsChangedListener) }
        if (Build.VERSION.SDK_INT >= 33) {
            mediaKeyListener?.let { runCatching { mediaSessionManager.removeOnMediaKeyEventSessionChangedListener(it) } }
        }
        activeController?.unregisterCallback(controllerCallback)
        activeController = null
        compatController?.unregisterCallback(compatCallback)
        compatController = null
        thumbnailLoader?.shutdownNow()
        thumbnailLoader = null
        thumbnailsLoading.clear()
    }

    private fun refreshActiveSessions(controllers: List<MediaController>? = null) {
        val sessions = controllers ?: try {
            mediaSessionManager.getActiveSessions(listenerComponent)
        } catch (e: SecurityException) {
            Log.w(TAG, "getActiveSessions failed: notification listener access not granted", e)
            emptyList()
        }

        val keySession = if (Build.VERSION.SDK_INT >= 33) {
            try { mediaSessionManager.mediaKeyEventSession } catch (_: SecurityException) { null }
        } else null
        val chosen = selectMostRelevant(
            sessions,
            hasQueue = { !it.queue.isNullOrEmpty() },
            isMediaKeySession = { it.sessionToken == keySession },
            isPlaying = { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        )
        if (chosen?.sessionToken != activeController?.sessionToken) {
            activeController?.unregisterCallback(controllerCallback)
            compatController?.unregisterCallback(compatCallback)
            activeController = chosen
            chosen?.registerCallback(controllerCallback)
            compatController = chosen?.let { controller ->
                runCatching { MediaControllerCompat(context, MediaSessionCompat.Token.fromToken(controller.sessionToken)) }.getOrNull()
            }
            compatController?.registerCallback(compatCallback, handler)
        }
        publishNowPlaying()
    }

    private fun handleCommand(envelope: Envelope) {
        if (envelope.type != MediaMessageType.COMMAND) return
        // `null`: a duplicate delivery or a malformed command.
        val accepted = runCatching { commandGuard.accept(envelope.payload.toString()) }.getOrNull() ?: return
        val controls = activeController?.transportControls ?: return
        when (accepted.action) {
            MediaAction.PLAY -> controls.play()
            MediaAction.PAUSE -> controls.pause()
            MediaAction.NEXT -> controls.skipToNext()
            MediaAction.PREVIOUS -> controls.skipToPrevious()
        }
        accepted.seekMs?.let { controls.seekTo(it) }
    }

    /** `media.volume`, one of two forms. An absolute `level` (0-100): setting a value is idempotent, so a duplicate or a
     *  periodic repeat ends in the same state and needs no dedupe key. Or one step, `direction` up or down: not idempotent,
     *  so each `commandId` is acted on once. */
    private fun handleVolume(envelope: Envelope) {
        if (envelope.type != MediaMessageType.VOLUME) return
        val payload = envelope.payload
        (payload["level"] as? JsonPrimitive)?.intOrNull?.let { level ->
            val index = MediaMessageType.volumeIndex(level, audioManager.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC))
            runCatching { audioManager.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, index, 0) }
                .onFailure { Log.w(TAG, "setStreamVolume failed: ${it.message}") }
            return
        }
        val commandId = (payload["commandId"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return
        val direction = when ((payload["direction"] as? kotlinx.serialization.json.JsonPrimitive)?.content) {
            "up" -> android.media.AudioManager.ADJUST_RAISE
            "down" -> android.media.AudioManager.ADJUST_LOWER
            else -> return
        }
        synchronized(volumeCommands) {
            if (volumeCommands.containsKey(commandId)) return
            volumeCommands[commandId] = true
        }
        audioManager.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, direction, android.media.AudioManager.FLAG_SHOW_UI)
    }

    /** `media.mode`: shuffle and repeat are settings, so setting them again is harmless. */
    private fun handleMode(envelope: Envelope) {
        if (envelope.type != MediaMessageType.MODE) return
        val controls = compatController?.transportControls ?: return
        (envelope.payload["shuffle"] as? JsonPrimitive)?.booleanOrNull?.let { on ->
            controls.setShuffleMode(if (on) PlaybackStateCompat.SHUFFLE_MODE_ALL else PlaybackStateCompat.SHUFFLE_MODE_NONE)
        }
        when ((envelope.payload["repeat"] as? JsonPrimitive)?.contentOrNull) {
            "off" -> controls.setRepeatMode(PlaybackStateCompat.REPEAT_MODE_NONE)
            "all" -> controls.setRepeatMode(PlaybackStateCompat.REPEAT_MODE_ALL)
            "one" -> controls.setRepeatMode(PlaybackStateCompat.REPEAT_MODE_ONE)
        }
    }

    /** `media.queue_play`: a jump to one queue item, which ends the same way however often it arrives. */
    private fun handleQueuePlay(envelope: Envelope) {
        if (envelope.type != MediaMessageType.QUEUE_PLAY) return
        val queueId = (envelope.payload["queueId"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: return
        activeController?.transportControls?.skipToQueueItem(queueId)
    }

    /** Reports the current now-playing state as the `media.nowplaying` state slot. The core sends it to every device that
     *  connects later and repairs it periodically (see `docs/plans/state-sync.md`), so nothing here resends it. No session
     *  (it ended, or never existed) clears the slot, so the Macs stop showing the last track. Setting what the slot
     *  already holds does nothing, so this is safe to call on any event. */
    /** A track change fires a dozen callbacks (metadata, art, queue, state, modes) within a few milliseconds; they coalesce
     *  into one publish of the whole slot, cover art included, instead of a dozen. */
    private val publishRunnable = Runnable { publishNow() }

    private fun publishNowPlaying() {
        handler.removeCallbacks(publishRunnable)
        handler.postDelayed(publishRunnable, 150)
    }

    private fun publishNow() {
        val snapshot = activeController?.let { snapshotFrom(it) }
        Log.i(TAG, "publishing now-playing: ${snapshot?.let { "${it.packageName} playing=${it.isPlaying} art=${it.artBase64?.length ?: 0}B" } ?: "none"}")
        transportManager.setState(MediaMessageType.NOWPLAYING_SLOT, snapshot?.toPayload())
    }

    private fun snapshotFrom(controller: MediaController): NowPlayingSnapshot? {
        val metadata = controller.metadata ?: return null
        val state = controller.playbackState
        val artBitmap = metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_ART)
        val compat = compatController
        val maxVolume = audioManager.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
        return NowPlayingSnapshot(
            title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty(),
            artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
            artBase64 = artBitmap?.let { bitmap ->
                encodedArt?.takeIf { it.first === bitmap }?.second
                    ?: encodeArtwork(bitmap)?.also { encodedArt = bitmap to it }
            },
            isPlaying = state?.state == PlaybackState.STATE_PLAYING,
            positionMs = state?.position ?: 0L,
            durationMs = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION),
            packageName = controller.packageName.orEmpty(),
            volume = if (maxVolume > 0) {
                Math.round(audioManager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) * 100f / maxVolume)
            } else null,
            shuffle = compat?.shuffleMode?.let(::shuffleFrom),
            repeat = compat?.repeatMode?.let(::repeatFrom),
            queue = controller.queue.orEmpty().let { items ->
                val descriptions = items.associate { it.queueId.toString() to it.description }
                queueWindow(items.map { item ->
                    NowPlayingSnapshot.QueueEntry(
                        id = item.queueId.toString(),
                        title = item.description.title?.toString().orEmpty(),
                        artist = item.description.subtitle?.toString().orEmpty(),
                        current = item.queueId == state?.activeQueueItemId
                    )
                }).map { entry -> entry.copy(art = descriptions[entry.id]?.let(::queueArt)) }
            }
        )
    }

    /** A queue item's cover: its bitmap encoded now, or its URI loaded in the background and published when it arrives. */
    private fun queueArt(description: MediaDescription): String? {
        description.iconBitmap?.let { bitmap ->
            val key = "id:${description.mediaId ?: description.title}"
            return thumbnails[key]?.ifEmpty { null } ?: encodeThumbnail(bitmap).also { thumbnails[key] = it.orEmpty() }
        }
        val uri = description.iconUri ?: return null
        val key = uri.toString()
        thumbnails[key]?.let { return it.ifEmpty { null } }
        if (thumbnailsLoading.add(key)) {
            val loader = thumbnailLoader ?: java.util.concurrent.Executors.newSingleThreadExecutor().also { thumbnailLoader = it }
            runCatching {
                loader.execute {
                    val encoded = runCatching { loadThumbnail(uri) }
                        .onFailure { Log.w(TAG, "queue cover failed: ${it.message}") }.getOrNull()
                    handler.post {
                        thumbnailsLoading.remove(key)
                        thumbnails[key] = encoded.orEmpty()
                        if (encoded != null) publishNowPlaying()
                    }
                }
            }
        }
        return null
    }

    /** Off the main thread: the bytes behind a cover URI, at most 4 MB, decoded at a fraction of their size. */
    private fun loadThumbnail(uri: android.net.Uri): String? {
        val bytes = when (uri.scheme) {
            "http", "https" -> (java.net.URL(uri.toString()).openConnection() as java.net.HttpURLConnection).run {
                connectTimeout = 5_000
                readTimeout = 5_000
                try { inputStream.use(::readBounded) } finally { disconnect() }
            }
            "content", "file", "android.resource" -> context.contentResolver.openInputStream(uri)?.use(::readBounded)
            else -> null
        } ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val options = BitmapFactory.Options().apply {
            inSampleSize = (maxOf(bounds.outWidth, bounds.outHeight) / (THUMB_SIDE * 2)).coerceAtLeast(1)
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.let(::encodeThumbnail)
    }

    companion object {
        /** Lyrics overlays can rank ahead of the player, even before its queue loads. Follow Android's media buttons. */
        fun <T> selectMostRelevant(
            candidates: List<T>,
            hasQueue: (T) -> Boolean = { false },
            isMediaKeySession: (T) -> Boolean = { false },
            isPlaying: (T) -> Boolean
        ): T? {
            candidates.firstOrNull(isMediaKeySession)?.let { return it }
            val pool = candidates.filter(isPlaying).ifEmpty { candidates }
            return pool.firstOrNull(hasQueue) ?: pool.firstOrNull()
        }

        /** The current item and what follows it, at most [MediaMessageType.QUEUE_LIMIT]; the start when none is current. */
        fun queueWindow(queue: List<NowPlayingSnapshot.QueueEntry>): List<NowPlayingSnapshot.QueueEntry> {
            val start = queue.indexOfFirst { it.current }.coerceAtLeast(0)
            return queue.drop(start).take(MediaMessageType.QUEUE_LIMIT)
        }

        fun shuffleFrom(mode: Int): Boolean? = when (mode) {
            PlaybackStateCompat.SHUFFLE_MODE_NONE -> false
            PlaybackStateCompat.SHUFFLE_MODE_ALL, PlaybackStateCompat.SHUFFLE_MODE_GROUP -> true
            else -> null
        }

        fun repeatFrom(mode: Int): String? = when (mode) {
            PlaybackStateCompat.REPEAT_MODE_NONE -> "off"
            PlaybackStateCompat.REPEAT_MODE_ONE -> "one"
            PlaybackStateCompat.REPEAT_MODE_ALL, PlaybackStateCompat.REPEAT_MODE_GROUP -> "all"
            else -> null
        }

        /** Cover art as large as the slot allows: at most 720 px, and smaller and softer until its base64 fits in 140 000
         *  characters, so with the queue's covers the whole `media.nowplaying` value stays under the core's 256 KiB slot limit. */
        /** Queue covers: 48 px, so 26 of them stay near 70 KB beside the cover art. */
        const val THUMB_SIDE = 48

        fun encodeThumbnail(bitmap: Bitmap): String? {
            val scale = minOf(1f, THUMB_SIDE.toFloat() / maxOf(bitmap.width, bitmap.height, 1))
            val scaled = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1), true)
            val stream = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 70, stream)
            return Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP).takeIf { it.length <= 4_000 }
        }

        fun readBounded(input: java.io.InputStream, limit: Int = 4 shl 20): ByteArray? {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (out.size() + read > limit) return null
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }

        fun encodeArtwork(bitmap: Bitmap): String? {
            for ((side, quality) in listOf(720 to 85, 600 to 75, 480 to 70, 320 to 65)) {
                val scale = minOf(1f, side.toFloat() / maxOf(bitmap.width, bitmap.height))
                val scaled = if (scale < 1f) {
                    Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1),
                        (bitmap.height * scale).toInt().coerceAtLeast(1), true)
                } else bitmap
                val stream = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, quality, stream)
                val encoded = Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
                if (encoded.length <= 140_000) return encoded
            }
            return null
        }
    }
}
