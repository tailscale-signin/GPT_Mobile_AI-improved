package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Fold split rows without changing any requirement, role or receipt identity. */
internal object GitHubAcceptanceRows {
    fun normalize(rows: JsonArray, allowed: Set<String>, limit: Int): JsonObject {
        val result = linkedMapOf<String, MutableMap<String, MutableSet<String>>>()
        for (element in rows) {
            val row = requireNotNull(element as? JsonObject)
            val id = literal(row["requirement_id"])
            require(id in allowed)
            val roles = result.getOrPut(id) { linkedMapOf() }
            for (item in requireNotNull(row["groups"] as? JsonArray)) {
                val group = requireNotNull(item as? JsonObject)
                val receipts = roles.getOrPut(literal(group["role"])) { linkedSetOf() }
                val ids = requireNotNull(group["receipt_ids"] as? JsonArray)
                require(ids.size <= limit)
                for (receipt in ids) {
                    receipts.add(literal(receipt))
                    require(receipts.size <= limit)
                }
            }
        }
        return JsonObject(
            result.mapValues { (_, roles) ->
                JsonObject(roles.mapValues { (_, ids) -> JsonArray(ids.map(::JsonPrimitive)) })
            }
        )
    }

    private fun literal(value: JsonElement?): String =
        requireNotNull((value as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content)
}
