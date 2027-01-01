package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.tool.SearchEvidenceContract
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Progress built only from recorded results. It counts what was found and never describes a finding. */
internal object SearchProgressText {
    private const val NAMES = 4

    fun searched(searches: Int, sources: List<JsonObject>): String {
        val links = sources.mapNotNull { (it["url"] as? JsonPrimitive)?.content }.distinct().size
        val publishers = sources.mapNotNull(SearchEvidenceContract::publisher).distinct().size
        return "Searched $searches more ${if (searches == 1) "angle" else "angles"} · $links sources from ${count(publishers, "publisher")} so far."
    }

    fun read(pages: List<JsonObject>): String {
        val names = pages.mapNotNull(SearchEvidenceContract::publisher).distinct()
        val shown = names.take(NAMES).joinToString(", ") + if (names.size > NAMES) " and ${names.size - NAMES} more" else ""
        return "Read ${count(pages.size, "page")} so far" + if (shown.isEmpty()) "." else ": $shown."
    }

    /** Engines whose own service refused the saved key. */
    fun rejectedKeys(payload: JsonElement?): List<String> {
        val engines = engines(payload) ?: return emptyList()
        return engines.mapNotNull { item ->
            val engine = item as? JsonObject ?: return@mapNotNull null
            if (engine["outcome"] != JsonPrimitive("authentication_failed")) return@mapNotNull null
            (engine["engine"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.take(60)?.takeIf(String::isNotBlank)
        }.distinct()
    }

    fun keyNotice(engines: List<String>): String = engines.joinToString(" and ") +
        (if (engines.size == 1) " could not search. It needs" else " could not search. They need") +
        " a working API key. Check it in Settings › Plugins & Tools."

    private fun count(value: Int, noun: String) = "$value $noun" + if (value == 1) "" else "s"

    private fun engines(payload: JsonElement?): JsonArray? {
        val root = payload as? JsonObject ?: return null
        (root["engines"] as? JsonArray)?.let { return it }
        return listOf("acquisitionMetadata", "payload").firstNotNullOfOrNull { engines(root[it]) }
    }
}
