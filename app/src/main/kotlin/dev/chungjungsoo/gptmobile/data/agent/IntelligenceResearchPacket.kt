package dev.chungjungsoo.gptmobile.data.agent

import java.net.URI
import java.util.Locale

/**
 * Selects a bounded review packet for ordinary PRO research. Source hosts are a
 * diversity hint only. Claims still require evidence validation by their owner.
 */
internal object IntelligenceResearchPacket {
    data class Observation(val text: String, val successful: Boolean)

    private val words = Regex("[\\p{L}\\p{N}]{3,}")
    private val urls = Regex("""https?://[^\s"<>]+""", RegexOption.IGNORE_CASE)
    private val stop = setOf("the", "and", "for", "with", "that", "this", "from", "what", "which", "about", "please")

    private fun terms(text: String): Set<String> = words.findAll(text.take(12_000).lowercase(Locale.ROOT))
        .map { it.value }.filterNot { it in stop }.take(512).toSet()

    private fun hosts(text: String): Set<String> = urls.findAll(text.take(12_000)).mapNotNull {
        runCatching { URI(it.value.trimEnd('.', ',', ')', ']', '}')).host?.lowercase(Locale.ROOT)?.removePrefix("www.") }.getOrNull()
    }.take(16).toSet()

    /** Return indices in priority order. Input order is newest first. */
    fun select(task: String, observations: List<Observation>, limit: Int = 12): List<Int> {
        if (limit <= 0 || observations.isEmpty()) return emptyList()
        val query = terms(task)
        val candidates = observations.take(96).mapIndexed { index, item ->
            Triple(index, terms(item.text).intersect(query), hosts(item.text))
        }
        val chosen = mutableListOf<Int>()
        val covered = mutableSetOf<String>()
        val seenHosts = mutableSetOf<String>()
        fun add(index: Int) {
            val candidate = candidates[index]
            chosen += index
            covered += candidate.second
            seenHosts += candidate.third
        }
        // Preserve recent failures so a review cannot mistake missing acquisition for evidence.
        candidates.filter { !observations[it.first].successful }.take(minOf(2, limit)).forEach { add(it.first) }
        while (chosen.size < minOf(limit, candidates.size)) {
            val next = candidates.asSequence().filter { it.first !in chosen }.maxWithOrNull(
                compareBy<Triple<Int, Set<String>, Set<String>>> {
                    val newTerms = it.second.count { term -> term !in covered }
                    val newHosts = it.third.count { host -> host !in seenHosts }
                    newTerms * 4 + it.second.size * 2 + minOf(newHosts, 2) * 3
                }.thenBy { -it.first }
            ) ?: break
            add(next.first)
        }
        return chosen
    }
}
