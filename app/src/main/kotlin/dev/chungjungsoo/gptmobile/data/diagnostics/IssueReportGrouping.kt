package dev.chungjungsoo.gptmobile.data.diagnostics

import java.text.Normalizer
import java.util.Locale

/** High-confidence topic matching within the approved direct-report receipt history. */
internal object IssueReportGrouping {
    private val aliases = mapOf(
        "crashes" to "crash", "crashed" to "crash", "crashing" to "crash",
        "fails" to "fail", "failed" to "fail", "failing" to "fail", "failure" to "fail",
        "stopped" to "stop", "stops" to "stop", "stopping" to "stop",
        "requests" to "request", "errors" to "error"
    )
    private val stop = setOf("a", "an", "the", "please", "my", "this", "some")
    private val generic = setOf("app", "bug", "issue", "problem", "error", "fail", "crash", "request", "feature", "fix", "add")
    private val genericCodes = setOf("APP_ERROR", "CHAT_FAILED", "TOOL_PRECHECK_FAILED")
    private val discriminators = setOf(
        "gateway_capability_failure_kind", "read_handle_kind", "acceptance_mismatch",
        "review_comparison_state", "pending_tool_receipt_state", "tool_budget_kind",
        "tool_protocol_recovery_outcome", "catalog_selector_state", "tool_reason_code", "incident_phase",
        "github_prerequisite_observation", "original_error_code_hash"
    )

    private fun words(text: String): List<String> =
        Regex("[\\p{L}\\p{N}]+").findAll(Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT))
            .map { it.value }.filterNot { it in stop }.map { aliases[it] ?: it }.toList()

    private data class Topic(
        val source: String,
        val parts: List<String?>,
        val details: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap()
    )

    private fun topic(report: IssueReport): Topic? = when (report.source) {
        "manual" -> {
            val title = words(report.title.orEmpty())
            val description = if ((title.toSet() - generic).size < 3) words(report.description.orEmpty()) else null
            if (title.isEmpty() || description != null && description.size < 3) {
                null
            } else {
                Topic("manual", listOf(title.joinToString(" "), description?.joinToString(" ")))
            }
        }
        "debug" -> {
            val context = report.context
            val frames = report.frames.take(3).map { it.substringBeforeLast(':') }
            val details = context?.diagnostics?.values.orEmpty().filterKeys { it in discriminators }
            if (report.errorCode in genericCodes && context?.originalFailureCode == null && context?.exceptionFingerprint == null && frames.isEmpty() && details.isEmpty()) {
                null
            } else {
                // A rejected preflight and an operation awaiting remote reconciliation
                // can have the same public error. Never merge across that boundary.
                // Attempt and profile identifiers do not define the cause.
                Topic(
                    "debug",
                    listOf(
                        report.feature, report.errorCode, context?.originalFailureCode, report.errorType, context?.exceptionFingerprint,
                        context?.stage, context?.operation, context?.reasonCode, context?.dispatched?.toString(),
                        context?.remoteAcceptance, context?.requiresReconciliation?.toString()
                    ) + frames,
                    details
                )
            }
        }
        else -> null // Preserve mixed reviewed batches intact.
    }

    private fun report(entry: IssueReportOutbox.Entry): IssueReport? =
        runCatching { IssueReport.json.decodeFromString(IssueReport.serializer(), entry.payload) }.getOrNull()

    fun sameTopic(first: IssueReport, second: IssueReport): Boolean {
        val key = topic(first) ?: return false
        if (key == topic(second)) return true
        if (first.source != "manual" || second.source != "manual") return false
        val a = words(first.title.orEmpty()).toSet() - generic
        val b = words(second.title.orEmpty()).toSet() - generic

        // Require substantial shared content and identical numeric/negative qualifiers.
        fun qualifiers(words: Set<String>) = words.filter { word -> word.any(Char::isDigit) || word in setOf("no", "not", "never", "without", "disable", "enable") }.toSet()
        val shared = a intersect b
        return shared.size >= 4 &&
            qualifiers(a) == qualifiers(b) &&
            shared.size.toDouble() / (a union b).size >= 0.8
    }

    fun searchTerms(report: IssueReport): List<String> = when (report.source) {
        "debug" -> listOfNotNull(report.errorCode?.takeIf { it.matches(Regex("[A-Z][A-Z0-9_]{3,80}")) })
        "manual" -> words(report.title.orEmpty()).filter { it.length >= 4 && it !in generic }.distinct().take(4)
        else -> emptyList()
    }

    data class Match(val target: IssueReportOutbox.GroupTarget? = null, val awaitingCanonical: Boolean = false)

    fun find(entry: IssueReportOutbox.Entry, history: List<IssueReportOutbox.Entry>): Match {
        val current = report(entry) ?: return Match()
        if (topic(current) == null) return Match()
        val matching = history.filter {
            it.reportId != entry.reportId && it.route == entry.route && report(it)?.let { other -> sameTopic(current, other) } == true
        }
        matching.filter { it.state == IssueReportOutbox.State.SENT }.sortedByDescending { it.updatedAtMillis }.firstNotNullOfOrNull {
            it.groupTarget ?: it.issueNumber?.takeIf { number -> number > 0 }?.let { number -> IssueReportOutbox.GroupTarget(number, it.reportId) }
        }?.let { return Match(it) }
        // A canonical create with an uncertain receipt must settle before another
        // matching report can create an issue. Never use an unconfirmed number.
        return Match(awaitingCanonical = matching.any { it.mayHaveBeenSubmitted && it.state != IssueReportOutbox.State.SENT })
    }
}
