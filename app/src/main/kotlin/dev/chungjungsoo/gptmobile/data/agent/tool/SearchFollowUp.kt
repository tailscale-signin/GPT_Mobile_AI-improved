package dev.chungjungsoo.gptmobile.data.agent.tool

/**
 * Lets an Ultra advisor point at missing background without writing a search query.
 * The advisor only picks from topics the app already owns. Its own words never leave the turn.
 */
internal object SearchFollowUp {
    private const val MARKER = "MISSING:"
    private const val MAXIMUM = 2

    fun topics(task: String): List<String> =
        SearchTopicPlan.researchTopics(task, ProResearchPresentation.directions(task, ClaimEvidenceGraph.directions(task))).take(12)

    fun instruction(task: String, covered: Set<String> = emptySet()): String {
        val topics = SearchTopicPlan.unsearched(topics(task), covered)
        if (topics.isEmpty()) return ""
        return " End with one line that starts with $MARKER followed by up to $MAXIMUM topics, separated by semicolons and copied exactly from this list, that the excerpts do not cover and a complete answer needs. " +
            "Write $MARKER NONE when nothing is missing. Topics: " + topics.joinToString("; ") + "."
    }

    /** Prioritize gaps flagged by multiple reviewers. Break ties in app order. */
    fun missing(task: String, notes: Collection<String>, covered: Set<String> = emptySet()): List<String> {
        val votes = notes.flatMap { note ->
            note.lineSequence().map { it.trimStart('*', '-', ' ') }
                .filter { it.startsWith(MARKER, ignoreCase = true) }
                .flatMap { it.drop(MARKER.length).split(';') }
                .map { it.trim(' ', '*', '.', '\t').lowercase(java.util.Locale.ROOT) }
                .toSet()
        }.groupingBy { it }.eachCount()
        return SearchTopicPlan.unsearched(topics(task), covered)
            .filter { it.lowercase(java.util.Locale.ROOT) in votes }
            .sortedByDescending { votes[it.lowercase(java.util.Locale.ROOT)] }
            .take(MAXIMUM)
    }
}
