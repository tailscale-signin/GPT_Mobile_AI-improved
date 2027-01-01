package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceExecutionPolicy
import java.util.Locale
import kotlinx.serialization.json.JsonObject

/**
 * Turns one request into several searches that should not return the same pages.
 * Queries contain only the user's request and app-owned topics. Source text and model output never enter them.
 */
internal object SearchTopicPlan {
    /** Follow-up searches a level runs before agreeing previews may end discovery. */
    fun target(effort: IntelligenceEffort?): Int = when (effort) {
        IntelligenceEffort.DEEP -> 3
        IntelligenceEffort.PRO -> 6
        IntelligenceEffort.ULTRA -> 8
        else -> 0
    }

    /** Topics sent side by side. Each one asks two engines, so a burst stays small for free engines. */
    fun width(effort: IntelligenceEffort?): Int = when (effort) {
        IntelligenceEffort.ULTRA -> 4
        IntelligenceEffort.PRO, IntelligenceEffort.DEEP -> 3
        else -> 1
    }

    // Higher levels must include earlier topics so that retained searches count
    // toward the same target. Keep the report query in the first parallel wave.
    private val status = listOf(
        "official confirmation date timeline",
        "independent news report primary statement",
        "family representative statement"
    )
    private val proStatus = status.take(2) + "death investigation official police report filetype:pdf" + status.drop(2) + listOf(
        "official medical examiner report cause findings",
        "later investigation findings corrections"
    )
    private val ultraStatus = proStatus.take(3) + "local community reporting firsthand accounts investigation" +
        proStatus.drop(3) + "police department report files final case summary"
    private val fact = listOf(
        "primary source official record",
        "independent reference confirmation",
        "corrections conflicting figures",
        "background history details",
        "latest update date"
    )

    /** A short status question deserves several angles, not several spellings of itself. */
    fun statusTopics(effort: IntelligenceEffort?): List<String> =
        when (effort) {
            IntelligenceEffort.ULTRA -> ultraStatus
            IntelligenceEffort.PRO -> proStatus
            else -> status.take(target(effort).coerceAtLeast(1))
        }

    private val perspectives = Regex("""(?i)\b(?:fans?|opinions?|community|reviews?|legacy|biography|public reaction|reception|experiences)\b""")

    fun editorialTopics(task: String, topics: List<String>): List<String> {
        if (Regex("""(?i)\b(?:rumou?rs?|speculation|theor(?:y|ies)|unconfirmed)\b""").containsMatchIn(task)) {
            return unsearched(
                topics.take(2) + listOf("original public statements interviews", "fact check corrections counterevidence", "community reactions firsthand accounts") + topics.drop(2),
                emptySet()
            )
        }
        if (!perspectives.containsMatchIn(task)) return topics
        return unsearched(
            topics.take(2) + listOf("community discussion firsthand experiences", "independent reporting interviews criticism") + topics.drop(2),
            emptySet()
        )
    }

    private val general = listOf(
        "primary source details",
        "expert analysis review",
        "statistics data figures",
        "latest updates changes",
        "criticism limitations problems",
        "real world experience examples",
        "history background timeline",
        "official documentation guidance",
        "independent comparison alternatives"
    )
    private val translated = listOf(
        "sources primaires" to listOf("avis d'experts analyse", "statistiques chiffres officiels", "contexte historique", "critiques et problèmes"),
        "fuentes primarias" to listOf("análisis de expertos", "estadísticas cifras oficiales", "contexto histórico", "críticas y problemas"),
        "fontes primárias" to listOf("análise de especialistas", "estatísticas números oficiais", "contexto histórico", "críticas e problemas")
    )

    // English topics only help a request that is written in English.
    private val english = Regex("""(?i)\b(?:the|is|are|was|were|and|for|of|with|best|top|which|what|who|why|how|when|where|does|did|should|can|latest|review|vs|versus)\b""")

    /** Recognized topics first, then general ones, so an unusual request still gets different searches. */
    fun researchTopics(task: String, recognized: List<String>): List<String> {
        if (!ClaimEvidenceGraph.researchable(task)) return recognized
        val more = translated.firstOrNull { (first, _) -> first in recognized }?.second ?: general.takeIf { english.containsMatchIn(task) }.orEmpty()
        return unsearched(recognized + more, emptySet())
    }

    fun factTopics(effort: IntelligenceEffort?): List<String> = fact.take(
        when (effort) {
            IntelligenceEffort.ULTRA -> 5
            IntelligenceEffort.PRO -> 3
            IntelligenceEffort.DEEP -> 2
            else -> 1
        }
    )

    /**
     * Repeating the whole question makes engines answer the question again. For a status question,
     * search the subject and the topic. Other requests keep their wording, constraints included.
     */
    fun query(task: String, topic: String): String {
        val subject = IntelligenceExecutionPolicy.statusSubject(task) ?: return task.take(1300) + " " + topic
        return "$subject $topic"
    }

    private val word = Regex("""\p{L}{3,}""")

    private fun words(topic: String) = word.findAll(topic.lowercase(Locale.ROOT)).map { it.value }.toSet()

    /** Topics that were not searched yet, without near-copies of one another or of an earlier search. */
    fun unsearched(topics: List<String>, searched: Set<String>): List<String> {
        val seen = searched.mapTo(mutableListOf(), ::words)
        return topics.filter { topic ->
            if (topic in searched) return@filter false
            val current = words(topic)
            val repeated = seen.any { earlier ->
                val union = (earlier + current).size
                union > 0 && earlier.intersect(current).size * 4 >= union * 3
            }
            if (!repeated) seen += current
            !repeated
        }
    }

    /** Publishers that already fill the list. Later searches leave them out to make room for new ones. */
    fun crowded(sources: List<JsonObject>, minimum: Int = 3, maximum: Int = 6): List<String> = sources
        .mapNotNull(SearchEvidenceContract::publisher)
        .groupingBy { it }.eachCount()
        .filterValues { it >= minimum }
        .entries.sortedByDescending { it.value }.take(maximum).map { it.key }
}
