package io.github.josuegalre.mando.features.handoff

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HandoffRulesTest {
    @Test
    fun `only http and https links with a host pass`() {
        assertEquals("https://github.com/zen-browser/www/issues/1113", HandoffRules.url(" https://github.com/zen-browser/www/issues/1113 "))
        assertEquals("http://example.com", HandoffRules.url("http://example.com"))
        assertNull(HandoffRules.url("intent://scan/#Intent;scheme=zxing;end"))
        assertNull(HandoffRules.url("file:///sdcard/secret.txt"))
        assertNull(HandoffRules.url("javascript:alert(1)"))
        assertNull(HandoffRules.url("https://"))
        assertNull(HandoffRules.url("https://a.com/x y"))
        assertNull(HandoffRules.url("https://" + "a".repeat(2050)))
        assertNull(HandoffRules.url(null))
    }

    @Test
    fun `numbers keep digits, plus and codes`() {
        assertEquals("+50377778888", HandoffRules.number("+503 7777-8888"))
        assertEquals("*611#", HandoffRules.number("*611#"))
        assertEquals("5551234", HandoffRules.number("(555) 1234"))
        assertNull(HandoffRules.number("tel:5551234"))
        assertNull(HandoffRules.number("1"))
        assertNull(HandoffRules.number("555;rm -rf"))
    }
}
