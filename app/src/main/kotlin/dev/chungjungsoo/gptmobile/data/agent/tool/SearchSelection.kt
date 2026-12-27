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
        if (limit <= 0 || perEngine <= 0) return emptyList()
        val used = mutableMapOf<Int, Int>()
        val ranked = when (order) {
            SearchResultOrder.BALANCED -> candidates
            SearchResultOrder.NEWEST -> candidates.map { it to published(row(it)) }.sortedByDescending { it.second }.map { it.first }
            SearchResultOrder.PASSAGES -> candidates.sortedByDescending { hasPassage(row(it)) }
            SearchResultOrder.VARIED_HOSTS -> {
                // A candidate discarded by an engine quota cannot consume a host's first slot.
                var pending = candidates.map { it to host(row(it)) }
                val selected = mutableListOf<T>()
                while (pending.isNotEmpty()) {
                    val hosts = mutableSetOf<String>()
                    val deferred = mutableListOf<Pair<T, String>>()
                    for (entry in pending) {
                        val (candidate, key) = entry
                        val engine = row(candidate).ownerIndex
                        val count = used.getOrDefault(engine, 0)
                        if (count >= perEngine) continue
                        if (!hosts.add(key)) {
                            deferred += entry
                            continue
                        }
                        used[engine] = count + 1
                        selected += candidate
                        if (selected.size == limit) return selected
                    }
                    pending = deferred
                }
                return selected
            }
        }
        return ranked.asSequence().filter {
            val engine = row(it).ownerIndex
            val count = used.getOrDefault(engine, 0)
            if (count < perEngine) used[engine] = count + 1
            count < perEngine
        }.take(limit).toList()
    }
}
