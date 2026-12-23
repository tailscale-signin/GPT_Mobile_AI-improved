package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The destination and public author shown when the user approves these exact report bytes. */
@Serializable
internal data class IssueReportRoute(
    val kind: Kind,
    val origin: String? = null,
    val connectionUid: String? = null,
    val accountId: String? = null,
    val accountLogin: String? = null
) {
    @Serializable
    enum class Kind { SERVICE, GITHUB }

    fun valid(): Boolean = when (kind) {
        Kind.SERVICE -> origin != null && IssueReportSubmission.configured(origin) && connectionUid == null && accountId == null && accountLogin == null
        Kind.GITHUB -> origin == null && !connectionUid.isNullOrBlank() && accountId?.matches(Regex("[1-9][0-9]{0,19}")) == true && accountLogin?.matches(Regex("[A-Za-z0-9-]{1,39}")) == true
    }
}

/** Automatic delivery is bound to the destination explicitly approved by the user. */
internal object IssueReportAutomaticPolicy {
    fun allowed(debugEnabled: Boolean, privateSession: Boolean, approved: IssueReportRoute?, available: List<IssueReportRoute>): Boolean =
        debugEnabled && !privateSession && approved != null && approved.valid() && approved in available

    /**
     * A site that needs a login or payment, a search engine that refuses a request, a phone without a
     * connection and a task that waits for the person's repository choice are ordinary outcomes. The app
     * handles them in the conversation and keeps their local diagnostics; only a person decides whether one
     * deserves a public issue. A batch that also holds a failure of the app itself is still sent whole.
     */
    fun publishable(snapshot: IssueReportBatchSnapshot): Boolean = snapshot.originals.any { !external(it) }

    fun external(report: IssueReport): Boolean {
        val context = report.context ?: return false
        if (context.requiresReconciliation == true || context.remoteAcceptance in setOf("YES", "UNKNOWN")) return false
        if (context.source == "CHAT_FAILURE") {
            return report.errorCode == "REPOSITORY_TARGET_UNVERIFIED" && context.stage == "repository_admission" && context.dispatched == false
        }
        if (context.source != "TOOL_RESULT") return false
        fun observed(key: String) = (context.diagnostics?.values?.get(key) as? JsonPrimitive)?.contentOrNull
        return when (context.operation) {
            "read_url" -> report.errorCode in setOf("NETWORK_TIMEOUT", "DNS_RESOLUTION_FAILED", "SOURCE_ACCESS_BLOCKED", "SOURCE_PAYMENT_REQUIRED")
            "web_search" -> when (observed("search_failure_observation")) {
                "UPSTREAM_CHALLENGE" -> report.errorCode == "SOURCE_ACCESS_BLOCKED"
                "NO_ENGINE_SUCCEEDED" -> report.errorCode == "SOURCE_UNAVAILABLE"
                else -> false
            }
            else -> context.operation?.startsWith("github_") == true && report.errorCode == "GITHUB_TRANSIENT_NETWORK" && observed("github_transport_kind") == "DNS"
        }
    }
}
