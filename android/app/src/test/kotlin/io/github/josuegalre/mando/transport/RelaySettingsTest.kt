// Modified for Mando from vmd1/gossip.
package io.github.josuegalre.mando.transport

import io.github.josuegalre.mando.crypto.FakeSharedPreferences
import io.github.josuegalre.mando.ui.RelayStatusText
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelaySettingsTest {
    @Test
    fun followsTheNewestEditAcrossTheMesh() {
        val settings = RelaySettings(FakeSharedPreferences()) { 1_000L }
        val published = mutableListOf<uniffi.gossip_ffi.RelayConfig>()
        settings.onChange = { published += it }
        assertEquals(0L, settings.config.value.changedAt)
        // A device that was never edited adopts a peer's choice, keeping the peer's timestamp.
        val theirs = uniffi.gossip_ffi.RelayConfig(true, "wss://eu.example.com", 500L)
        assertTrue(settings.adopt(theirs))
        assertEquals(theirs, settings.config.value)
        // Applying it again, or an older choice, changes nothing.
        assertFalse(settings.adopt(theirs))
        assertFalse(settings.adopt(uniffi.gossip_ffi.RelayConfig(false, null, 400L)))
        assertTrue(settings.config.value.enabled)
        // A local edit is stamped and published, and beats what was adopted.
        settings.setEnabled(false)
        assertEquals(1_000L, settings.config.value.changedAt)
        assertEquals(false, published.last().enabled)
        assertFalse(settings.adopt(theirs))
        // Setting the same value is not an edit.
        val before = published.size
        settings.setEnabled(false)
        assertEquals(before, published.size)
    }

    @Test
    fun oldOptInWithoutAServerDoesNotPropagateOrReactivate() {
        val prefs = FakeSharedPreferences()
        prefs.edit().putBoolean("relay_enabled", true).putLong("relay_changed_at", 900L).apply()
        val settings = RelaySettings(prefs)
        assertFalse(settings.config.value.enabled)
        assertEquals(0L, settings.config.value.changedAt)
        assertTrue(settings.adopt(uniffi.gossip_ffi.RelayConfig(true, "wss://my.relay.test/connect", 500L)))
        assertFalse(settings.adopt(uniffi.gossip_ffi.RelayConfig(true, null, 901L)))
        assertFalse(settings.adopt(uniffi.gossip_ffi.RelayConfig(true, "ws://insecure.test", 902L)))
        assertEquals("wss://my.relay.test", settings.config.value.customUrl)
        assertTrue(settings.config.value.enabled)
    }

    @Test
    fun requiresAServerAndDisablesRelayWhenCleared() {
        val prefs = FakeSharedPreferences()
        val settings = RelaySettings(prefs)
        settings.setEnabled(true)
        assertFalse(settings.config.value.enabled)
        settings.setCustomUrl("wss://my.relay.test")
        assertFalse(settings.config.value.enabled)
        settings.setEnabled(true)
        val reloaded = RelaySettings(prefs)
        assertTrue(reloaded.config.value.enabled)
        assertEquals("wss://my.relay.test", reloaded.config.value.customUrl)
        val edits = mutableListOf<uniffi.gossip_ffi.RelayConfig>()
        reloaded.onChange = { edits += it }
        reloaded.setCustomUrl("ws://insecure.test")
        assertEquals("wss://my.relay.test", reloaded.config.value.customUrl)
        assertTrue(reloaded.config.value.enabled)
        reloaded.setCustomUrl("")
        assertFalse(edits.single().enabled)
        assertNull(edits.single().customUrl)
        assertEquals(edits.single(), RelaySettings(prefs).config.value)
    }

    @Test
    fun anInvalidCustomAddressNeverReachesTheEngine() {
        val prefs = FakeSharedPreferences()
        prefs.edit().putBoolean("relay_enabled", true).putString("relay_custom_url", "ws://insecure.test").apply()
        val settings = RelaySettings(prefs)
        assertFalse(settings.config.value.enabled)
        assertNull(settings.config.value.customUrl)
    }

    @Test
    fun theTopicRoundTripsAndRejectsDamagedData() {
        val prefs = FakeSharedPreferences()
        val store = RelayTopicStore(prefs)
        assertNull(store.load())
        val secret = ByteArray(32) { it.toByte() }
        assertTrue(store.save(secret, 7))
        val loaded = RelayTopicStore(prefs).load()!!
        assertArrayEquals(secret, loaded.secret)
        assertEquals(7L, loaded.epoch)
        prefs.edit().putString("topic_secret", "AAAA").commit()
        assertNull("a secret of the wrong length is ignored", RelayTopicStore(prefs).load())
    }

    @Test
    fun statusLinesFollowTheEngineState() {
        fun line(enabled: Boolean = true, status: String = "joined", idle: Boolean = false, error: String? = null) =
            RelayStatusText.line(enabled, status, idle, error)
        assertEquals("Off", line(enabled = false))
        assertEquals("Connected to the relay", line())
        assertEquals("Connecting…", line(status = "connecting"))
        assertEquals("Not connected, retrying", line(status = "disconnected"))
        assertEquals("The relay needs a newer version of Mando", line(status = "disconnected", error = "upgrade_required"))
        assertTrue(line(status = "no_topic").startsWith("Waiting for a paired device"))
        assertTrue(line(status = "disabled", idle = true).startsWith("On, waiting"))
    }
}
