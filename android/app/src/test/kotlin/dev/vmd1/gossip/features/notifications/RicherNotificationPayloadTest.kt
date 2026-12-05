package dev.vmd1.gossip.features.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class RicherNotificationPayloadTest {
    private fun base() = NotificationPostedPayload(
        id = "k", appPackage = "p", appName = "App", title = "t", body = "b", hasReplyAction = false, timestamp = 1L
    )

    @Test fun aPlainNotificationCarriesNoNewFields() {
        val p = base().toEnvelope("phone").payload
        for (k in listOf("avatarBase64", "pictureBase64", "actions", "smartReplies", "live", "links")) assertFalse(k, p.containsKey(k))
    }

    @Test fun linksAreEncodedWhenPresent() {
        val p = base().copy(links = listOf("https://github.com/a/b/issues/1")).toEnvelope("phone").payload
        assertEquals("[\"https://github.com/a/b/issues/1\"]", p["links"].toString())
    }

    @Test fun linksWrittenOutLoseTheSentencesPunctuation() {
        assertEquals(
            listOf("https://example.com/a", "http://en.wikipedia.org/wiki/Foo_(bar)", "https://x.io/p?q=1"),
            NotificationRichContent.linksInText(
                "See https://example.com/a. Also (http://en.wikipedia.org/wiki/Foo_(bar)), or https://x.io/p?q=1!"
            )
        )
    }

    @Test fun onlyWebLinksEachOnceAtMostThree() {
        assertEquals(
            listOf("https://a.io", "HTTP://b.io", "https://c.io"),
            NotificationRichContent.webLinks(listOf("mailto:x@y.z", "https://a.io", "HTTP://b.io", "https://a.io", "javascript:alert(1)",
                "https://c.io", "https://d.io"))
        )
        assertEquals(null, NotificationRichContent.webLinks(listOf("tel:123", "https://" + "a".repeat(2050))))
    }

    @Test fun richFieldsAreEncodedWhenPresent() {
        val p = base().copy(
            avatarBase64 = "AA==", actions = listOf(NotificationActionInfo(1, "Archive")), smartReplies = listOf("Ok", "No"),
            live = NotificationLive("progress", progress = 3, max = 10)
        ).toEnvelope("phone").payload
        assertEquals("AA==", p["avatarBase64"]!!.jsonPrimitive.content)
        assertEquals("Archive", p["actions"]!!.toString().let { Regex("\"title\":\"(.*?)\"").find(it)!!.groupValues[1] })
        assertEquals("progress", p["live"]!!.jsonObject["kind"]!!.jsonPrimitive.content)
        assertFalse(p["live"]!!.jsonObject.containsKey("indeterminate"))
    }

    @Test fun anActionAttemptIsHandledOnce() {
        val r = RecentAttempts(limit = 2)
        assertTrue(r.firstTime("a")); assertFalse(r.firstTime("a"))
        assertTrue(r.firstTime("b")); assertTrue(r.firstTime("c"))
        assertTrue("evicted entries may repeat, the cache is bounded", r.firstTime("a"))
    }
}
