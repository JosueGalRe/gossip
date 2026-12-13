package io.github.josuegalre.mando.features.find

import org.junit.Assert.*
import org.junit.Test

class LastLocationTest {
    @Test fun aLateNetworkReadingDoesNotImmediatelyReplaceTheGpsFix() {
        assertTrue(shouldUpdateLocation(2_000, 6f, 1_000, 2_000f))
        assertFalse(shouldUpdateLocation(3_000, 2_000f, 2_000, 6f))
        assertFalse(shouldUpdateLocation(1_000, 3f, 2_000, 6f))
        assertTrue(shouldUpdateLocation(902_000, 30f, 2_000, 6f))
    }

    @Test fun aFixOnlyGoesToTheSelectedMac() {
        val fix = locationEnvelope("phone", "mac", 13.7, -89.2, 1200f, 5000)!!
        assertEquals("mac", fix.recipientId)
        assertFalse(fix.broadcast)
        assertEquals(0, fix.ttl)
        assertEquals("-89200000", fix.payload["longitudeE6"].toString())
        assertNull(locationEnvelope("phone", "mac", 91.0, 0.0, 20f, 5000))
        assertNull(locationEnvelope("phone", "mac", 0.0, 0.0, Float.NaN, 5000))
    }
}
