package dev.chungjungsoo.gptmobile.data.backup

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Numeric room IDs belong to one database. A pin must never reserve a future room ID. */
internal fun restoreGatewayPins(
    current: JsonObject,
    incoming: JsonObject,
    restoringChats: Boolean,
    existingChatIds: Set<Int>,
    sourceIdentity: Map<String, String>,
    targetByIdentity: Map<String?, String>
): JsonObject {
    val owners = if (restoringChats) incoming else current
    val pins = (owners["gatewayExclusiveChats"] as? JsonObject).orEmpty()
        .filterKeys { it.toIntOrNull() in existingChatIds }.toMutableMap()

    // A conversations-only archive can omit preferences. Retain a local restriction
    // only when the restored transcript has the same stable identity.
    val other = if (restoringChats) current else incoming
    val localIdentities = current["conversationIdentities"] as? JsonObject
    (other["gatewayExclusiveChats"] as? JsonObject).orEmpty().forEach { (id, pin) ->
        val identity = if (restoringChats) (localIdentities?.get(id) as? JsonPrimitive)?.contentOrNull else sourceIdentity[id]
        if (identity.isNullOrBlank()) return@forEach
        val target = targetByIdentity[identity] ?: return@forEach
        if (target.toIntOrNull() in existingChatIds) pins.putIfAbsent(target, pin)
    }
    return JsonObject(pins)
}
