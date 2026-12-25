package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Pack adjacent text from one saved value without changing its UTF-16 offsets or cursor. */
internal object GitHubSavedFragments {
    private val textKeys = setOf("pointer", "value", "offset", "total_characters")
    private val sourceKeys = setOf("kind", "value", "offset", "total_characters", "sha256")

    fun combine(previous: JsonObject?, next: JsonObject): JsonObject? {
        if (previous == null || previous.keys != next.keys) return null
        val source = previous.keys == sourceKeys
        if (!source && previous.keys != textKeys) return null
        val identity = if (source) "kind" else "pointer"
        val pointer = previous[identity] as? JsonPrimitive ?: return null
        if (!pointer.isString || pointer != next[identity]) return null
        val first = previous["value"] as? JsonPrimitive ?: return null
        val second = next["value"] as? JsonPrimitive ?: return null
        if (!first.isString || !second.isString) return null
        val start = (previous["offset"] as? JsonPrimitive)?.intOrNull ?: return null
        val following = (next["offset"] as? JsonPrimitive)?.intOrNull ?: return null
        val total = (previous["total_characters"] as? JsonPrimitive)?.intOrNull ?: return null
        if (start < 0 ||
            total < 0 ||
            previous["total_characters"] != next["total_characters"] ||
            start.toLong() + first.content.length != following.toLong() ||
            following.toLong() + second.content.length > total.toLong()
        ) {
            return null
        }
        val value = first.content + second.content
        // A digest covers the text it is delivered with. One digest per page replaces one per 48 characters.
        val digest = if (source) mapOf("sha256" to JsonPrimitive(GitHubRepositoryStateStore.digest(value))) else emptyMap()
        return JsonObject(previous + ("value" to JsonPrimitive(value)) + digest)
    }
}
