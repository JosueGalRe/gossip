package io.github.josuegalre.mando.features.files

import io.github.josuegalre.mando.protocol.Envelope
import io.github.josuegalre.mando.transport.EnvelopeHandler
import io.github.josuegalre.mando.transport.MessageRouter
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * This phone's shared storage, read-only, for a paired computer that shows it in Finder (this fork, `schema/message-types.md`):
 * `fs.list` answers a folder's entries (or one file's) as a raw JSON frame, `fs.read` up to 1 MiB of a file at an offset as
 * a raw frame. Both are pure queries, so a duplicate gets the same answer. Off until the user turns it on, and it needs All
 * files access; a refusal carries the reason so the computer can say what to turn on. Nothing here writes.
 */
class PhoneFilesBridge(
    private val selfId: String,
    private val scope: CoroutineScope,
    private val send: suspend (Envelope, ByteArray?) -> Unit,
    private val isEnabled: () -> Boolean,
    private val hasAccess: () -> Boolean,
    private val root: () -> File,
) {
    private val handler = EnvelopeHandler { envelope -> scope.launch(Dispatchers.IO) { runCatching { handle(envelope) } } }

    fun register(router: MessageRouter) = router.register("fs.", handler)

    internal suspend fun handle(env: Envelope) {
        val reply = when (env.type) { "fs.list" -> "fs.listing"; "fs.read" -> "fs.data"; else -> return }
        val requestId = env.string("requestId")?.takeIf { it.length <= 64 } ?: return
        fun answer(fields: JsonObject, raw: ByteArray? = null) = Envelope(
            type = reply, senderId = selfId, recipientId = env.senderId, ttl = 4, hasRawFollowup = raw != null,
            payload = JsonObject(fields + ("requestId" to JsonPrimitive(requestId)))
        )
        suspend fun refuse(reason: String) = send(answer(buildJsonObject { put("reason", reason) }), null)
        if (!isEnabled()) return refuse("disabled")
        if (!hasAccess()) return refuse("no_permission")
        val file = PhoneFilesRules.resolve(root(), env.string("path"))?.takeIf { it.exists() } ?: return refuse("not_found")
        if (env.type == "fs.list") {
            val raw = PhoneFilesRules.listing(file).toByteArray()
            return send(answer(JsonObject(emptyMap()), raw), raw)
        }
        val offset = env.long("offset")?.takeIf { it >= 0 && !file.isDirectory } ?: return refuse("invalid")
        val length = (env.long("length") ?: PhoneFilesRules.CHUNK.toLong()).coerceIn(1, PhoneFilesRules.CHUNK.toLong()).toInt()
        // Past the end is an empty read, a plain envelope: a raw frame is never empty.
        val raw = PhoneFilesRules.read(file, offset, length).takeIf { it.isNotEmpty() }
        send(answer(buildJsonObject { put("size", raw?.size ?: 0) }, raw), raw)
    }

    private fun Envelope.string(key: String): String? = runCatching { payload[key]?.jsonPrimitive?.contentOrNull }.getOrNull()
    private fun Envelope.long(key: String): Long? = runCatching { payload[key]?.jsonPrimitive?.longOrNull }.getOrNull()
}

/** Paths, listings and reads for [PhoneFilesBridge], pure so they are testable against a temporary folder. */
object PhoneFilesRules {
    const val CHUNK = 1 shl 20
    /** A folder with more is listed in part; the frame stays a few MB. */
    const val MAX_ENTRIES = 20_000

    /** The file at [path] under [root], or null when it is not an absolute path or leads outside [root] (`..`, a link out). */
    fun resolve(root: File, path: String?): File? {
        if (path == null || !path.startsWith("/") || path.length > 4096 || '\u0000' in path) return null
        val base = root.canonicalFile
        val file = File(base, path.removePrefix("/")).canonicalFile
        return file.takeIf { it == base || it.path.startsWith(base.path + File.separator) }
    }

    fun listing(file: File): String = buildJsonObject {
        put("item", entry(file))
        if (file.isDirectory) {
            put("entries", JsonArray((file.listFiles() ?: emptyArray()).asSequence().take(MAX_ENTRIES).map(::entry).toList()))
        }
    }.toString()

    fun read(file: File, offset: Long, length: Int): ByteArray = RandomAccessFile(file, "r").use { f ->
        val size = f.length()
        if (offset >= size) return ByteArray(0)
        ByteArray(minOf(length.toLong(), size - offset).toInt()).also { f.seek(offset); f.readFully(it) }
    }

    private fun entry(f: File) = buildJsonObject {
        put("name", f.name)
        put("dir", f.isDirectory)
        put("size", if (f.isDirectory) 0 else f.length())
        put("mtime", f.lastModified())
    }
}
