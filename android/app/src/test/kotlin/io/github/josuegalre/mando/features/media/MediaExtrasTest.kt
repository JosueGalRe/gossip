package io.github.josuegalre.mando.features.media

import android.support.v4.media.session.PlaybackStateCompat
import io.github.josuegalre.mando.features.network.NetworkStateManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** This fork's additions to `media.nowplaying` (queue, shuffle, repeat) and the `network.state` slot. */
class MediaExtrasTest {
    private fun entry(id: Int, current: Boolean = false) = NowPlayingSnapshot.QueueEntry("$id", "Song $id", "Artist", current)

    @Test
    fun `the queue starts at the current item and keeps at most 26`() {
        val queue = (0 until 40).map { entry(it, current = it == 5) }
        val window = MediaControlBridge.queueWindow(queue)
        assertEquals("5", window.first().id)
        assertEquals(MediaMessageType.QUEUE_LIMIT, window.size)
    }

    @Test
    fun `a queue with no current item starts at its beginning`() {
        assertEquals("0", MediaControlBridge.queueWindow((0 until 3).map { entry(it) }).first().id)
    }

    @Test
    fun `shuffle and repeat map from the session and are null when it does not report them`() {
        assertEquals(true, MediaControlBridge.shuffleFrom(PlaybackStateCompat.SHUFFLE_MODE_ALL))
        assertEquals(false, MediaControlBridge.shuffleFrom(PlaybackStateCompat.SHUFFLE_MODE_NONE))
        assertNull(MediaControlBridge.shuffleFrom(PlaybackStateCompat.SHUFFLE_MODE_INVALID))
        assertEquals("one", MediaControlBridge.repeatFrom(PlaybackStateCompat.REPEAT_MODE_ONE))
        assertEquals("all", MediaControlBridge.repeatFrom(PlaybackStateCompat.REPEAT_MODE_GROUP))
        assertNull(MediaControlBridge.repeatFrom(PlaybackStateCompat.REPEAT_MODE_INVALID))
    }

    @Test
    fun `the payload carries the extras only when known`() {
        val bare = NowPlayingSnapshot("T", "A", null, true, 0, 0, "pkg").toPayload()
        assertNull(bare["volume"])
        assertNull(bare["queue"])
        val full = NowPlayingSnapshot("T", "A", null, true, 0, 0, "pkg", volume = 40, shuffle = true, repeat = "all",
            queue = listOf(entry(1, current = true), entry(2).copy(art = "AAAA"))).toPayload()
        assertEquals("40", full["volume"].toString())
        assertEquals("\"all\"", full["repeat"].toString())
        assertEquals("""[{"id":"1","title":"Song 1","artist":"Artist","current":true},{"id":"2","title":"Song 2","artist":"Artist","art":"AAAA"}]""",
            full["queue"].toString())
    }

    @Test
    fun `reading a cover stops past its limit`() {
        assertEquals(3, MediaControlBridge.readBounded(java.io.ByteArrayInputStream(byteArrayOf(1, 2, 3)))?.size)
        assertNull(MediaControlBridge.readBounded(java.io.ByteArrayInputStream(ByteArray(10)), limit = 5))
    }

    @Test
    fun `wifi bars follow the status bar thresholds and the network payload drops an unknown level`() {
        assertEquals(4, NetworkStateManager.wifiLevel(-50))
        assertEquals(2, NetworkStateManager.wifiLevel(-70))
        assertEquals(0, NetworkStateManager.wifiLevel(-95))
        assertEquals("""{"transport":"cellular","level":3}""", NetworkStateManager.payload("cellular", 3).toString())
        assertEquals("""{"transport":"none"}""", NetworkStateManager.payload("none", null).toString())
    }
}
