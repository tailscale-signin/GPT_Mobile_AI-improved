package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse

/**
 * Engine 26 decides between three outcomes of a finished Combined answer:
 *
 * - **Delivered**: nothing is open.
 * - **Delivered with limits**: the answer stands, and what could not be checked is stated beside it.
 * - **Needs correction**: the answer breaks the request, contradicts itself or leaves contributions out.
 *
 * A missing wording link to a reply belongs to none of them. It only limits the source colours.
 */
internal object CombinedVerdict {
    const val COVERAGE = "CONTRIBUTION_COVERAGE"
    const val UNRESOLVED_POINT = "SEMANTIC_CONTRIBUTION_UNRESOLVED:"
    const val UNLINKED_DECLARATIONS = "UNESTABLISHED_FINAL_CLAIM_LINKS"
    const val UNRESOLVED_TOPIC = "REQUIRED_TOPIC_UNRESOLVED:"
    const val MISSING_PERIOD = "TASK_COVERAGE_UNMET:"
    const val MAX_CLAIM_IDS = 32
    private const val MAX_OPEN_LINES = 4

    /** Issues about attribution. They never limit or fail the answer itself. */
    private val attributionNotes = setOf(
        "UNESTABLISHED_CONTRIBUTION_LINK",
        "MISSING_CONTRIBUTION_LINK",
        "UNKNOWN_CLAIM_REFERENCE",
        "UNKNOWN_PROFILE_REFERENCE",
        "INVALID_CLAIM_DECISION",
        "LEXICAL_COVERAGE_UNRESOLVED_HINTS",
        "LEXICAL_COVERAGE_NOT_EVALUATED",
        "SOURCE_MAPPING_WORK_LIMIT",
        "PLAIN_TEXT_FALLBACK_NO_EXPLICIT_ATTRIBUTION",
        "MERGED_CITATION_AVAILABLE_IN_METADATA",
        "DUPLICATE_SENTENCES",
        "EXPECTED_COMPARISON_TABLE_MISSING"
    )

    private val explicitFormatChecks = setOf(
        "TABLE_REQUIRED",
        "BULLET_LIST_REQUIRED",
        "NUMBERED_LIST_REQUIRED",
        "ITEM_COUNT_UNMET",
        "ITEM_NUMBERING_UNMET",
        "DUPLICATE_LIST_ITEMS"
    )

    fun limits(issue: String): Boolean = issue !in attributionNotes

    enum class Gap { LENGTH, FORMAT, PERIOD, COVERAGE, TOPIC, CONFLICT, STRUCTURE, EVIDENCE, CURRENT_ARTICLE, OTHER }

    /** The first gap is the one to fix first. An empty list means the answer can be delivered. */
    fun gaps(report: CombinedQualityReport): List<Gap> = buildList {
        val failed = report.checks.filter { it.result == "FAIL" }
        if ("CURRENT_ARTICLE_EVIDENCE_UNAVAILABLE" in report.issues) add(Gap.CURRENT_ARTICLE)
        if (report.lengthCompliance == "UNMET") add(Gap.LENGTH)
        if (failed.any { it.category == "REQUEST" && it.id.substringBefore(':') in explicitFormatChecks }) add(Gap.FORMAT)
        if (failed.any { it.id.startsWith(MISSING_PERIOD) } || "HISTORICAL_PERIOD_COVERAGE_INCOMPLETE" in report.issues) add(Gap.PERIOD)
        if (failed.any { it.id == COVERAGE }) add(Gap.COVERAGE)
        if (report.checks.any { it.id.startsWith(UNRESOLVED_TOPIC) || it.category == "RESEARCH_SCOPE" && it.result != "PASS" }) add(Gap.TOPIC)
        if (failed.any { it.category in setOf("CONFLICT", "CONSISTENCY") }) add(Gap.CONFLICT)
        if (failed.any { it.category == "STRUCTURE" || it.id == "DUPLICATE_SENTENCES" }) add(Gap.STRUCTURE)
        if (failed.any { it.material && it.category in setOf("EVIDENCE", "QUALIFICATIONS", "PROVENANCE") }) add(Gap.EVIDENCE)
        if (isEmpty() && !report.complete && report.verificationNeeds.isNotEmpty()) add(Gap.EVIDENCE)
        if (isEmpty() && !report.complete) add(Gap.OTHER)
    }

    /** The first gap in the vocabulary of the public issue report. */
    fun publicGap(report: CombinedQualityReport): String = when (gaps(report).firstOrNull()) {
        Gap.CURRENT_ARTICLE -> "CURRENT_ARTICLE"
        Gap.LENGTH -> "LENGTH"
        Gap.TOPIC, Gap.PERIOD, Gap.COVERAGE -> "TOPIC"
        else -> "OTHER"
    }

    /** One plain sentence for the chat. */
    fun explanation(report: CombinedQualityReport): String {
        val gap = gaps(report).firstOrNull() ?: return "The answer passed its checks."
        fun message(predicate: (CombinedAnswerCheck) -> Boolean) = report.checks.firstOrNull { it.result != "PASS" && predicate(it) }?.message?.takeIf(String::isNotBlank)
        return when (gap) {
            Gap.LENGTH -> "The answer has ${report.wordCount} words, which is outside the length you asked for."
            Gap.FORMAT -> "The answer does not follow the format or number of items you asked for."
            Gap.PERIOD -> {
                val labels = report.checks.filter { it.result == "FAIL" && it.id.startsWith(MISSING_PERIOD) }.map { it.id.removePrefix(MISSING_PERIOD) }
                if (labels.isEmpty()) "The answer leaves out a period that the replies cover." else "The answer leaves out: ${labels.joinToString(", ")}."
            }
            Gap.COVERAGE -> message { it.id == COVERAGE } ?: "The answer leaves out too much of the replies."
            Gap.TOPIC -> {
                val topics = report.checks.filter { it.id.startsWith(UNRESOLVED_TOPIC) }.map { it.id.removePrefix(UNRESOLVED_TOPIC) }
                if (topics.isEmpty()) "A question in your request has no answer yet." else "The answer does not cover: ${topics.joinToString(", ")}."
            }
            Gap.CONFLICT -> message { it.category in setOf("CONFLICT", "CONSISTENCY") && it.message.contains(' ') } ?: "The answer states two things that contradict each other."
            Gap.STRUCTURE -> message { it.category == "STRUCTURE" } ?: "The answer repeats part of itself."
            Gap.EVIDENCE -> "Some statements still need supporting evidence."
            Gap.CURRENT_ARTICLE -> "No dated, readable article was available for this request."
            Gap.OTHER -> "The answer did not pass its final checks."
        }
    }

    /** What the person still has to know, at most a few lines. Single points stay in the inspector. */
    fun openPoints(report: CombinedQualityReport): List<String> {
        val open = report.checks.filter { it.category in setOf("RESEARCH_SCOPE", "REQUEST", "SCOPE") && it.result == "FAIL" && it.id != "ANSWER_CONTRACT" }
        val (points, others) = open.partition { it.id.startsWith(UNRESOLVED_POINT) }
        val lines = others.map { it.message.ifBlank { it.id.substringBefore(':').lowercase().replace('_', ' ') } }.distinct().take(MAX_OPEN_LINES)
        // Reports from before this engine have only the single points.
        return if (lines.isEmpty() && points.isNotEmpty()) listOf("${points.size} points from the replies have no matching passage.") else lines
    }

    fun coverageMessage(summary: CombinedCoverageSummary, sources: List<CombinedModelResponse>): String {
        val names = sources.associate { it.platformUid to it.platformName.ifBlank { "one contributor" } }
        val absent = summary.contributors.filter { it.covered == 0 }.map { names[it.profileUid] ?: "one contributor" }.distinct()
        val counts = "The answer deals with ${summary.covered} of ${summary.selected} points"
        return when {
            absent.isNotEmpty() -> "$counts and with nothing from ${absent.joinToString(", ")}."
            // Several replies make the same point, so a count would look like a loss where there is none.
            summary.sufficient -> "The answer deals with points from ${if (summary.contributors.size == 1) "the reply" else "all ${summary.contributors.size} replies"}."
            else -> "$counts from ${summary.contributors.size} replies."
        }
    }
}
