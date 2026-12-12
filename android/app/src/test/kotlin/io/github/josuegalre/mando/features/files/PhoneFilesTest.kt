package io.github.josuegalre.mando.features.files

import io.github.josuegalre.mando.protocol.Envelope
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneFilesTest {
    private val root: File = Files.createTempDirectory("phone").toFile().apply {
        File(this, "DCIM").mkdir()
        File(this, "DCIM/a.jpg").writeBytes(ByteArray(3000) { (it % 251).toByte() })
    }
    private val sent = mutableListOf<Pair<Envelope, ByteArray?>>()
    private var enabled = true
    private val bridge = PhoneFilesBridge("phone", CoroutineScope(Dispatchers.Unconfined), { e, raw -> sent += e to raw },
        isEnabled = { enabled }, hasAccess = { true }, root = { root })

    private fun ask(type: String, path: String, offset: Long? = null) = runBlocking {
        bridge.handle(Envelope(type = type, senderId = "mac", recipientId = "phone", payload = buildJsonObject {
            put("requestId", "r1"); put("path", path); offset?.let { put("offset", it); put("length", 100) }
        }))
        sent.removeAt(sent.lastIndex)
    }

    @Test fun pathsStayInsideTheRoot() {
        assertEquals(File(root, "DCIM").canonicalFile, PhoneFilesRules.resolve(root, "/DCIM"))
        assertEquals(root.canonicalFile, PhoneFilesRules.resolve(root, "/"))
        assertNull(PhoneFilesRules.resolve(root, "/DCIM/../../etc"))
        assertNull(PhoneFilesRules.resolve(root, "DCIM"))
        assertNull(PhoneFilesRules.resolve(root, null))
    }

    @Test fun listsAFolderAsARawFrame() {
        val (envelope, raw) = ask("fs.list", "/DCIM")
        assertEquals("fs.listing", envelope.type)
        assertTrue(envelope.hasRawFollowup)
        val listing = Json.parseToJsonElement(String(raw!!)).jsonObject
        assertEquals("DCIM", listing["item"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        val entry = (listing["entries"] as JsonArray).single().jsonObject
        assertEquals(JsonPrimitive("a.jpg"), entry["name"])
        assertEquals(JsonPrimitive(3000), entry["size"])
    }

    @Test fun readsARangeAndAnEmptyEnd() {
        val (envelope, raw) = ask("fs.read", "/DCIM/a.jpg", offset = 100)
        assertEquals("fs.data", envelope.type)
        assertArrayEquals(ByteArray(100) { ((it + 100) % 251).toByte() }, raw)
        val (end, none) = ask("fs.read", "/DCIM/a.jpg", offset = 3000)
        assertFalse(end.hasRawFollowup)
        assertNull(none)
        assertEquals(JsonPrimitive(0), end.payload["size"])
    }

    @Test fun refusesWithAReason() {
        assertEquals(JsonPrimitive("not_found"), ask("fs.list", "/nope").first.payload["reason"])
        assertEquals(JsonPrimitive("not_found"), ask("fs.list", "/../x").first.payload["reason"])
        enabled = false
        val (refusal, raw) = ask("fs.list", "/DCIM")
        assertEquals(JsonPrimitive("disabled"), refusal.payload["reason"])
        assertNull(raw)
        assertEquals("mac", refusal.recipientId)
    }
}
