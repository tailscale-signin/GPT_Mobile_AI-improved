package dev.chungjungsoo.gptmobile.data.agent.tool

/**
 * Lets an Ultra advisor point at missing background without writing a search query.
 * The advisor only picks from topics the app already owns. Its own words never leave the turn.
 */
internal object SearchFollowUp {
    private const val MARKER = "MISSING:"
    private const val MAXIMUM = 2

    fun topics(task: String): List<String> = ProResearchPresentation.directions(task, ClaimEvidenceGraph.directions(task)).take(9)

    fun instruction(task: String): String {
        val topics = topics(task)
        if (topics.isEmpty()) return ""
        return " End with one line that starts with $MARKER followed by up to $MAXIMUM topics, copied exactly from this list, that the excerpts do not cover and a complete answer needs. " +
            "Write $MARKER NONE when nothing is missing. Topics: " + topics.joinToString("; ") + "."
    }

    /** Only exact topics from the fixed list are returned, in the list's own order. */
    fun missing(task: String, notes: Collection<String>): List<String> {
        val requested = notes.flatMap { note ->
            note.lineSequence().filter { it.trimStart('*', '-', ' ').startsWith(MARKER, ignoreCase = true) }.toList()
        }.joinToString("\n").lowercase(java.util.Locale.ROOT)
        if (requested.isBlank()) return emptyList()
        return topics(task).filter { it.lowercase(java.util.Locale.ROOT) in requested }.take(MAXIMUM)
    }
}
