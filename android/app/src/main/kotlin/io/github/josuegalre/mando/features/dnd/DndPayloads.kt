// Modified for Mando from vmd1/gossip.
package io.github.josuegalre.mando.features.dnd

import io.github.josuegalre.mando.protocol.Envelope
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** Payload for `dnd.set`: requests the recipient change its own DND state. */
@Serializable
data class DndSetPayload(
    val enabled: Boolean
) {
    fun toJsonObject(): JsonObject = Envelope.json.encodeToJsonElement(serializer(), this) as JsonObject

    companion object {
        fun fromJsonObject(obj: JsonObject): DndSetPayload = Envelope.json.decodeFromJsonElement(serializer(), obj)
    }
}
