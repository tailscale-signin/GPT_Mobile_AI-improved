package dev.chungjungsoo.gptmobile.data.research

/**
 * Separates what a request is about from the review wording around it. A search for "where do
 * sources disagree" finds papers about disagreement, so that wording must never reach a search
 * service or make an unrelated paper look relevant.
 */
internal object ResearchSubject {
    private const val SEPARATOR = " — "

    private data class Search(val general: String, val scientific: String = general)

    /** Suggested review questions and the terms that find evidence for them. */
    private val searches = mapOf(
        "What does the strongest evidence show?" to Search("", "randomized controlled trial"),
        "Where do sources disagree?" to Search("conflicting findings", "systematic review"),
        "Which limits or gaps could change the conclusion?" to Search("limitations", "safety adverse effects"),
        "Which criteria matter most?" to Search("evaluation criteria"),
        "How do the options compare on those criteria?" to Search("comparison"),
        "When would the recommendation change?" to Search("tradeoffs"),
        "What observations explain the problem?" to Search("root cause"),
        "Which alternative causes fit the evidence?" to Search("possible causes"),
        "What test would distinguish them?" to Search("diagnosis"),
        "What costs and usage limits are documented?" to Search("pricing limits"),
        "Which restrictions or exceptions apply?" to Search("restrictions"),
        "What changes the total cost under the requested conditions?" to Search("total cost"),
        "Which measurements match the requested conditions?" to Search("benchmark"),
        "How were the results measured?" to Search("benchmark methodology"),
        "What bottlenecks or conflicting results affect the conclusion?" to Search("bottleneck")
    )
    private val opening = Regex("(?i)^(?:(?:what|which) are\\s+)?(?:the\\s+)?(?:benefits?|effects?|advantages?|uses|evidence|research|studies)\\s+(?:of|for|on|about|behind)\\s+")
    private val biomedical = Regex(
        "(?i)cancer|clinical|patient|medicine|medical|health|biolog|therap|treatment|disease|syndrome|symptom|inhal|surg|dos(?:e|age|ing)\\b|drug|" +
            "physiolog|vaccin|infect|toxic|mortality|vitamin|supplement|nutrition|placebo|\\btrials?\\b|\\bsleep\\b|\\bpain\\b"
    )

    /** Routing hint only. It never widens the sources a request may use. */
    fun isBiomedical(text: String): Boolean = biomedical.containsMatchIn(text)

    /** A suggested question reduced to its subject. Questions a person wrote stay as they are. */
    fun of(question: String): String = split(question)?.first ?: question.trim()

    /** The suggested part alone, for lists where every row repeats the same subject. */
    fun angle(question: String): String = split(question)?.second ?: question.trim()

    /** Terms for a search service. Written questions are sent unchanged. */
    fun searchText(question: String): String {
        val (subject, angle) = split(question) ?: return question.trim()
        val search = searches.getValue(angle)
        val terms = if (isBiomedical(subject)) search.scientific else search.general
        if (terms.isEmpty()) return subject
        val topic = subject.replace(opening, "").ifBlank { subject }
        return "$topic $terms".takeIf { it.length <= 500 } ?: subject
    }

    private fun split(question: String): Pair<String, String>? {
        val text = question.trim()
        val at = text.lastIndexOf(SEPARATOR)
        if (at <= 0) return null
        val angle = text.substring(at + SEPARATOR.length)
        return if (angle in searches) text.substring(0, at).trim() to angle else null
    }
}
