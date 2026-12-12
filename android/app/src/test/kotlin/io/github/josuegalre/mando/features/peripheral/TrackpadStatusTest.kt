// Modified for Mando from vmd1/gossip.
package io.github.josuegalre.mando.features.peripheral

import kotlinx.serialization.json.Json
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackpadStatusTest {
    private fun status(json: String) = Json.parseToJsonElement(json)

    @Test fun `all good gives no problem`() {
        assertNull(TrackpadStatus.problem("Mac", true, status("""{"enabled":true,"accessibility":true}""")))
    }

    @Test fun `feature off and missing permission are explained`() {
        assertTrue(TrackpadStatus.problem("Mac", true, status("""{"enabled":false,"accessibility":true}"""))!!.contains("turned off"))
        val prompt = TrackpadStatus.problem("Mac", true, status("""{"enabled":true,"accessibility":false}"""))!!
        assertTrue(prompt.contains("Privacy & Security → Device Control and Data Access"))
    }

    @Test fun `not connected and unknown status are explained`() {
        assertTrue(TrackpadStatus.problem("Mac", false, null)!!.contains("isn't connected"))
        assertTrue(TrackpadStatus.problem("Mac", true, null)!!.contains("Update Mando"))
    }
}
