package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.model.SearchResultOrder
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** No additional requests. Preserve provider order on ties and never synthesize publication dates. */
internal object SearchSelection {
    private fun published(row: SearchCandidate): Instant? {
        val date = (row.source["publishedDate"] as? JsonPrimitive)?.contentOrNull?.trim() ?: return null
        if (date.length !in 10..64) return null
        return runCatching {
            if (date.length == 10) LocalDate.parse(date).atStartOfDay().toInstant(ZoneOffset.UTC) else Instant.parse(date)
        }.getOrNull()
    }

    private fun hasPassage(row: SearchCandidate): Boolean =
        listOf("snippet", "pageText").any { !(row.source[it] as? JsonPrimitive)?.contentOrNull.isNullOrBlank() }

    // Give each host one slot before repeat visits. A hostname is not a publisher identity.
    private fun host(row: SearchCandidate): String =
        URI(row.url.key).host?.trimEnd('.')?.removePrefix("www.") ?: row.url.key

    fun <T> select(
        candidates: List<T>,
        order: SearchResultOrder,
        perEngine: Int,
        limit: Int,
        row: (T) -> SearchCandidate
    ): List<T> {
        val ranked = when (order) {
            SearchResultOrder.BALANCED -> candidates
            SearchResultOrder.NEWEST -> candidates.map { it to published(row(it)) }.sortedByDescending { it.second }.map { it.first }
            SearchResultOrder.PASSAGES -> candidates.sortedByDescending { hasPassage(row(it)) }
            SearchResultOrder.VARIED_HOSTS -> {
                val counts = mutableMapOf<String, Int>()
                candidates.map {
                    val key = host(row(it))
                    val rank = counts.getOrDefault(key, 0)
                    counts[key] = rank + 1
                    it to rank
                }.sortedBy { it.second }.map { it.first }
            }
        }
        val used = mutableMapOf<Int, Int>()
        return ranked.asSequence().filter {
            val engine = row(it).ownerIndex
            val count = used.getOrDefault(engine, 0)
            if (count < perEngine) used[engine] = count + 1
            count < perEngine
        }.take(limit).toList()
    }
}
