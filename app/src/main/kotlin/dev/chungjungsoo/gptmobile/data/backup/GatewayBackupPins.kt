package dev.chungjungsoo.gptmobile.data.backup

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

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

/** Repair already-restored drafts. A missing or ambiguous owner is never a reason to unlock history. */
internal suspend fun repairedGatewayDraftSettings(
    raw: String,
    unboundStandardDraftIds: suspend (List<Int>) -> List<Int>
): String? {
    if ("gatewayExclusiveChats" !in raw) return null
    val root = Json.parseToJsonElement(raw) as? JsonObject ?: return null
    val pins = root["gatewayExclusiveChats"] as? JsonObject ?: return null
    if (pins.isEmpty()) return null
    val candidates = pins.keys.mapNotNull(String::toIntOrNull).filterTo(mutableSetOf()) { it > 0 }
    if ("conversationGateway" in root) {
        val selections = root["conversationGateway"] as? JsonObject ?: return null
        selections.keys.forEach { candidates.remove(it.toIntOrNull() ?: return null) }
    }
    if ("gatewayEngineeringJobs" in root) {
        val jobs = root["gatewayEngineeringJobs"] as? JsonArray ?: return null
        for (entry in jobs) {
            val binding = entry as? JsonObject ?: return null
            val local = binding["localChatId"]
            val owner = if (local == null || local == kotlinx.serialization.json.JsonNull) {
                (binding["request"] as? JsonObject)?.get("chat_id")
            } else {
                local
            }
            candidates.remove((owner as? JsonPrimitive)?.intOrNull ?: return null)
        }
    }
    // Query only pinned IDs, below SQLite's variable limit and outside any DataStore edit.
    val stale = candidates.chunked(400).flatMap { unboundStandardDraftIds(it) }.mapTo(mutableSetOf()) { it.toString() }
    if (stale.isEmpty()) return null
    return JsonObject(root + ("gatewayExclusiveChats" to JsonObject(pins - stale))).toString()
}
