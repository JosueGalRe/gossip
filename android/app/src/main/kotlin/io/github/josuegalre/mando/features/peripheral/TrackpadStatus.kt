// Modified for Mando from vmd1/gossip.
package io.github.josuegalre.mando.features.peripheral

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Turns the Mac's `trackpad.status` slot (see `schema/message-types.md`) into what to tell the user, or `null` if all is well. */
object TrackpadStatus {
    const val SLOT = "trackpad.status"

    fun problem(macName: String, connected: Boolean, status: JsonElement?): String? {
        if (!connected) return "$macName isn't connected. Check that Mando is running on it and on the same network."
        val s = status as? JsonObject
            ?: return "Can't tell whether $macName accepts trackpad input. Update Mando on the Mac."
        if (s["enabled"]?.jsonPrimitive?.booleanOrNull == false) {
            return "“Phone as trackpad & keyboard” is turned off on $macName. Turn it on in Mando → Settings on the Mac."
        }
        if (s["accessibility"]?.jsonPrimitive?.booleanOrNull == false) {
            return "On $macName, allow Mando in System Settings → Privacy & Security → Device Control and Data Access. " +
                "On macOS 27.3+, use System & App Protection Override. On macOS 26 or earlier, use Accessibility."
        }
        return null
    }
}
