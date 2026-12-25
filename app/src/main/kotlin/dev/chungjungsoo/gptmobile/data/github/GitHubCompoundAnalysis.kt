package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.context.ConversationContextCoverage
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Independent native conversation observations cannot satisfy repository comparison criteria. */
internal object GitHubCompoundAnalysis {
    private const val MAX_NATIVE_CHARACTERS = 32 * 1024
    private const val MAX_ANSWER_CHARACTERS = 1_048_576
    enum class SourceAvailability { AVAILABLE, EMPTY, UNAVAILABLE }

    class Report internal constructor(
        val runId: String,
        val chatId: Int,
        val requestSha256: String,
        val nativeReport: String,
        val sourceRunIds: List<String>,
        val reportSha256: String,
        val sourceAvailability: SourceAvailability = if (sourceRunIds.isEmpty()) SourceAvailability.EMPTY else SourceAvailability.AVAILABLE
    ) {
        internal fun matches(runId: String, chatId: Int, request: String): Boolean = this.runId == runId &&
            this.chatId == chatId &&
            requestSha256 == GitHubEvidenceBook.digest(request) &&
            reportSha256 == GitHubEvidenceBook.digest(nativeReport)
    }

    data class Composition(val text: String, val report: JsonObject)

    fun requested(request: String): Boolean = ConversationContextCoverage.requiresHistoryDiagnostics(request) && GitHubReviewComparison.matches(request)

    /** Caller supplies only the application-rendered audit, never a model draft or retrieved prose. */
    fun capture(runId: String, chatId: Int, request: String, nativeReport: String, sourceRunIds: List<String>, sourceAvailability: SourceAvailability? = null): Report? {
        if (!requested(request) ||
            chatId <= 0 ||
            !identifier(runId) ||
            nativeReport.isBlank() ||
            nativeReport.length > MAX_NATIVE_CHARACTERS ||
            sourceRunIds.size > 32 ||
            sourceRunIds.distinct().size != sourceRunIds.size ||
            sourceRunIds.any { !identifier(it) || it == runId }
        ) {
            return null
        }
        val availability = sourceAvailability ?: if (sourceRunIds.isEmpty()) SourceAvailability.EMPTY else SourceAvailability.AVAILABLE
        if (availability == SourceAvailability.EMPTY && sourceRunIds.isNotEmpty() || availability == SourceAvailability.AVAILABLE && sourceRunIds.isEmpty()) return null
        return Report(runId, chatId, GitHubEvidenceBook.digest(request), nativeReport, java.util.Collections.unmodifiableList(sourceRunIds.toList()), GitHubEvidenceBook.digest(nativeReport), availability)
    }

    /** Only presentation is composed. Acceptance, authority, receipts and recovery stay with their owners. */
    fun compose(canonical: String, verdict: JsonObject, native: Report?, reservedSuffixCharacters: Int = 0): Composition {
        if (native == null || native.reportSha256 != GitHubEvidenceBook.digest(native.nativeReport)) return Composition(canonical, verdict)
        val prefix = buildString {
            append("## Conversation observations\n\n")
            append(native.nativeReport)
            append("\n\n")
            append(
                when (native.sourceAvailability) {
                    SourceAvailability.AVAILABLE -> "These are observations from the retained session records. They are a partial contribution to the conversation analysis; they do not establish a complete semantic analysis or a reproduced cause."
                    SourceAvailability.EMPTY -> "No retained session runs were found in this bounded audit. A full conversation analysis remains incomplete."
                    SourceAvailability.UNAVAILABLE -> "The retained session records were unavailable for this attempt. No conversation diagnosis has been established."
                }
            )
            append("\n\n")
            append("## Repository comparison and remaining work\n\n")
        }
        val alreadyComposed = canonical.startsWith(prefix)
        val fits = canonical.length.toLong() + (if (alreadyComposed) 0 else prefix.length) + reservedSuffixCharacters.coerceAtLeast(0) <= MAX_ANSWER_CHARACTERS
        val text = if (alreadyComposed || !fits) canonical else prefix + canonical
        val comparison = verdict["review_state"] as? JsonObject
        val comparisonVerified = comparison?.get("comparison_verified") == JsonPrimitive(true)
        val blocked = verdict["task_outcome"] == JsonPrimitive("BLOCKED") || comparison?.get("state") == JsonPrimitive("BASELINE_REQUIRED")
        val deliverables = buildJsonObject {
            put("schema", "github.compound-deliverables.v1")
            put("request_sha256", native.requestSha256)
            put("complete", false)
            put("composed_text_sha256", GitHubEvidenceBook.digest(text))
            put(
                "conversation_observations",
                buildJsonObject {
                    put(
                        "state",
                        if (!fits) {
                            "BLOCKED_RESULT_ALLOWANCE"
                        } else if (native.sourceAvailability == SourceAvailability.UNAVAILABLE) {
                            "SOURCE_UNAVAILABLE"
                        } else if (native.sourceAvailability == SourceAvailability.EMPTY) {
                            "NO_RETAINED_SESSION_RUNS"
                        } else {
                            "NATIVE_OBSERVATIONS_DELIVERABLE"
                        }
                    )
                    put("source_availability", native.sourceAvailability.name)
                    put("source_kind", "APPLICATION_SESSION_AUDIT")
                    put("source_report_sha256", native.reportSha256)
                    put("source_run_ids", JsonArray(native.sourceRunIds.map(::JsonPrimitive)))
                    put("included_in_prepared_answer", alreadyComposed || fits)
                    put("semantic_analysis_complete", false)
                    put("repository_acceptance_credit", false)
                }
            )
            put(
                "repository_comparison",
                buildJsonObject {
                    put(
                        "state",
                        if (comparisonVerified) {
                            "COMPARISON_EVIDENCE_VERIFIED"
                        } else if (blocked) {
                            "BLOCKED"
                        } else {
                            "INCOMPLETE_OR_UNASSESSED"
                        }
                    )
                    put("completion_source", "EXISTING_REPOSITORY_ACCEPTANCE")
                }
            )
        }
        return Composition(text, JsonObject(verdict + ("compound_deliverables" to deliverables)))
    }

    private fun identifier(value: String): Boolean = value.length in 1..256 && value.none(Char::isISOControl)
}

/** A child run cannot inherit the parent's native audit by merely sharing coroutine context. */
internal class GitHubCompoundAnalysisContext(private val report: GitHubCompoundAnalysis.Report) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<GitHubCompoundAnalysisContext>

    fun forTask(runId: String, chatId: Int, request: String): GitHubCompoundAnalysis.Report? = report.takeIf { it.matches(runId, chatId, request) }
}
