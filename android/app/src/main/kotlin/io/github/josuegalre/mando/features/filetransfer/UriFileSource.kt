package io.github.josuegalre.mando.features.filetransfer

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.InputStream
import java.nio.ByteBuffer

/** A file picked through the share sheet or a document picker, read at arbitrary offsets so a resumed send can start mid-file. */
class UriFileSource(resolver: ContentResolver, uri: Uri) : FileSource {
    override val name: String
    override val size: Long
    // Opened now, not on the first read: the share sheet's grant is gone by the time the other device accepts.
    private val pfd: ParcelFileDescriptor
    private val input: ParcelFileDescriptor.AutoCloseInputStream

    init {
        var n = "file"
        var s = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { n = it }
                if (!c.isNull(1)) s = c.getLong(1)
            }
        }
        name = n
        pfd = resolver.openFileDescriptor(uri, "r") ?: error("Cannot open the file")
        input = ParcelFileDescriptor.AutoCloseInputStream(pfd)
        size = if (s >= 0) s else pfd.statSize
        if (size < 0) {
            close()
            error("The file provider did not report a size")
        }
    }

    override fun open(): InputStream = ParcelFileDescriptor.AutoCloseInputStream(pfd.dup())
    override fun close() = input.close()

    override fun read(offset: Long, length: Int): ByteArray {
        val channel = input.channel
        val buffer = ByteBuffer.allocate(length)
        var position = offset
        while (buffer.hasRemaining()) {
            val n = channel.read(buffer, position)
            if (n < 0) break
            position += n
        }
        return buffer.array().copyOf(buffer.position())
    }
}
