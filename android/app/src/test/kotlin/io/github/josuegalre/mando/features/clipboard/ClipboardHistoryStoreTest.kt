// Modified for Mando from vmd1/gossip.
package io.github.josuegalre.mando.features.clipboard

import io.github.josuegalre.mando.crypto.FakeSharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardHistoryStoreTest {
    private fun store(enabled: Boolean = true) = ClipboardHistoryStore(FakeSharedPreferences()).also { it.setEnabled(enabled) }

    @Test
    fun `disabled store records nothing`() {
        val s = store(enabled = false)
        s.record("hello", remote = false)
        assertTrue(s.entries.value.isEmpty())
    }

    @Test
    fun `recopy moves to top without duplicating`() {
        val s = store()
        s.record("a", false); s.record("b", false); s.record("a", false)
        assertEquals(listOf("a", "b"), s.entries.value.map { it.text })
        s.record("a", false)
        assertEquals(2, s.entries.value.size)
    }

    @Test
    fun `pins survive trim and sort first`() {
        val s = store()
        s.record("keep", false)
        s.togglePin(s.entries.value[0].id)
        repeat(ClipboardHistoryStore.MAX_UNPINNED + 5) { s.record("item $it", false) }
        assertEquals(ClipboardHistoryStore.MAX_UNPINNED, s.entries.value.count { !it.pinned })
        assertEquals("keep", s.filtered("").first().text)
    }

    @Test
    fun `search ignores blanks and turning off wipes`() {
        val s = store()
        s.record("Hello World", true); s.record("   ", false)
        assertEquals(listOf("Hello World"), s.filtered("world").map { it.text })
        s.setEnabled(false)
        assertTrue(s.entries.value.isEmpty())
    }

    private fun imageStore(): Pair<ClipboardHistoryStore, java.io.File> {
        val dir = java.nio.file.Files.createTempDirectory("hist-img").toFile()
        return ClipboardHistoryStore(FakeSharedPreferences(), dir).also { it.setEnabled(true) } to dir
    }

    @Test
    fun `link filter matches a whole link and not text containing a link`() {
        val s = store()
        s.record(" HTTPS://example.org/guide?q=1 ", true)
        s.record("https://example.org/guide and notes", false)
        s.record("Read https://example.org", false)
        assertEquals(listOf(" HTTPS://example.org/guide?q=1 "), s.filtered("guide").filter { it.isLink }.map { it.text })
    }

    @Test
    fun `clearing recent copies keeps favorite files until history is turned off`() {
        val (s, dir) = imageStore()
        s.recordImage(byteArrayOf(1), 10, 20, false)
        val image = s.entries.value.single()
        s.togglePin(image.id)
        s.record("Image 10×20", false)
        assertEquals(false, s.entries.value.first().isImage)
        s.recordImage(byteArrayOf(2), 100, 200, true)
        s.clear(keepFavorites = true)
        assertEquals(listOf(image.copy(pinned = true)), s.entries.value)
        assertEquals(listOf(image.imageFile), dir.list()!!.toList())
        s.setEnabled(false)
        assertTrue(dir.list()!!.isEmpty())
    }

    @Test
    fun `an image is stored and the same image moves to the top`() {
        val (s, dir) = imageStore()
        val a = byteArrayOf(1, 2, 3); val b = byteArrayOf(4, 5, 6)
        s.recordImage(a, 10, 20, false); s.recordImage(b, 1, 1, true); s.recordImage(a, 10, 20, false)
        assertEquals(2, s.entries.value.size)
        assertEquals("Image 10×20", s.entries.value[0].text)
        assertTrue(a.contentEquals(s.imageBytes(s.entries.value[0])))
        assertEquals(2, dir.listFiles()!!.size)
    }

    @Test
    fun `removing clearing and trimming delete image files`() {
        val (s, dir) = imageStore()
        repeat(ClipboardHistoryStore.MAX_UNPINNED + 3) { s.recordImage(byteArrayOf((it % 250).toByte(), (it / 250).toByte(), 9), 1, 1, false) }
        assertEquals(ClipboardHistoryStore.MAX_UNPINNED, dir.listFiles()!!.size)
        s.remove(s.entries.value[0].id)
        assertEquals(ClipboardHistoryStore.MAX_UNPINNED - 1, dir.listFiles()!!.size)
        s.clear()
        assertTrue(dir.listFiles()!!.isEmpty())
    }

    @Test
    fun `oversized images and a store without a folder skip images`() {
        val (s, dir) = imageStore()
        s.recordImage(ByteArray(ClipboardHistoryStore.MAX_IMAGE_BYTES + 1), 1, 1, false)
        assertTrue(s.entries.value.isEmpty() && dir.listFiles().orEmpty().isEmpty())
        val noDir = ClipboardHistoryStore(FakeSharedPreferences()).also { it.setEnabled(true) }
        noDir.recordImage(byteArrayOf(1), 1, 1, false)
        assertTrue(noDir.entries.value.isEmpty())
    }
}
