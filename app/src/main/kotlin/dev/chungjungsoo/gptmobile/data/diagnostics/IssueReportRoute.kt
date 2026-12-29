package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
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
    private val unreachable = setOf("CONNECTION", "CONNECT_TIMEOUT", "DNS")
    private val disabledByThePerson = setOf("ENABLE_CHAT_SEARCH_TOOL", "ENABLE_PROFILE_TOOLS", "ENABLE_APPROVED_REMOTE_TOOLS")

    fun allowed(debugEnabled: Boolean, privateSession: Boolean, approved: IssueReportRoute?, available: List<IssueReportRoute>): Boolean =
        debugEnabled && !privateSession && approved != null && approved.valid() && approved in available

    /**
     * A site that needs a login or payment, a search engine that refuses a request, a phone without a
     * connection, a model that its provider retired or that was not downloaded yet, a Gateway program that is not running, a pull request
     * that moved while it was read, a permission that GitHub or Android did not grant, a model without a known
     * price and a task that waits for the person's choice or setting are ordinary outcomes. The app
     * handles them in the conversation and keeps their local diagnostics; only a person decides whether one
     * deserves a public issue. The app's own failures are sent without them, because a public report has
     * room for few details and ordinary outcomes would use it up. Null means there is nothing to send.
     */
    fun publication(snapshot: IssueReportBatchSnapshot, observedAtMillis: Long): IssueReportBatchSnapshot? {
        val own = snapshot.originals.filterNot(::external)
        return when (own.size) {
            0 -> null
            snapshot.originals.size -> snapshot
            else -> IssueReportBatch.snapshot(own, observedAtMillis)
        }
    }

    private fun lostConnection(report: IssueReport, context: IssueReportContext, observed: (String) -> String?): Boolean =
        context.operation?.startsWith("github_") == true && report.errorCode == "GITHUB_TRANSIENT_NETWORK" && observed("github_transport_kind") == "DNS"

    /** #4346: GitHub refused one read for this account. The report names the permission, and only the person can grant it. */
    private fun refusedRead(report: IssueReport, context: IssueReportContext, observed: (String) -> String?): Boolean =
        context.operation?.startsWith("github_") == true &&
            context.httpStatus == 403 &&
            context.dispatched == true &&
            report.errorCode in setOf("GITHUB_FORBIDDEN_UNKNOWN", "GITHUB_ENDPOINT_PERMISSION_REQUIRED") &&
            observed("tool_dispatch_phase") == "READ_FAILED"

    /** #4349: Android has not granted the permission of a phone tool. The app asks for it; nothing was sent. */
    private fun ungrantedPhonePermission(report: IssueReport, context: IssueReportContext, observed: (String) -> String?): Boolean =
        report.errorCode == "PERMISSION_DENIED" &&
            context.stage == "tool_precheck" &&
            context.dispatched == false &&
            observed("tool_permission_scope")?.startsWith("ANDROID_") == true

    /**
     * #4348: the model asked for an action that the named tool does not have. The answer listed the actions it
     * has, and nothing was sent. The same mistake in the call of a tool itself stays a report.
     */
    private fun correctedToolLookup(report: IssueReport, context: IssueReportContext): Boolean {
        val values = context.diagnostics?.values ?: return false
        return report.errorCode == "INVALID_ARGUMENTS" &&
            context.stage == "tool_precheck" &&
            context.dispatched == false &&
            values["catalog_selector_state"] == JsonPrimitive("OTHER_SCHEMA_CONSTRAINT") &&
            values["catalog_selector_count"] == JsonPrimitive(1) &&
            values["invalid_field_classes"] == JsonArray(listOf(JsonPrimitive("INVALID_ENUM"))) &&
            values["validation_field_names"] == JsonArray(listOf(JsonPrimitive("action")))
    }

    private fun answeredRepeat(values: Map<String, kotlinx.serialization.json.JsonElement>): Boolean {
        fun texts(key: String) = (values[key] as? kotlinx.serialization.json.JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        val outcomes = texts("dependency_repeat_prior_outcomes")
        return texts("dependency_admission_reasons") == listOf("REPEAT_LIMIT") && outcomes.isNotEmpty() && outcomes.all { it in setOf("DISPATCHED_SUCCESS", "SHARED_RESULT") }
    }

    // An HTTP 200 can carry an explicit response.failed with no generated content.
    // This only selects automatic reports. Never infer that a request is safe to replay.
    private fun explicitQuotaRefusal(context: IssueReportContext): Boolean {
        if (context.source != "CHAT_FAILURE" || context.provider == null || context.retryable == true) return false
        val evidence = context.diagnostics?.values ?: return false
        if (evidence["provider_failure_kind"] != JsonPrimitive("BUDGET") ||
            evidence["provider_budget_kind"] != JsonPrimitive("PROVIDER_QUOTA") ||
            evidence["provider_budget_retry"] != JsonPrimitive("AFTER_CONFIGURATION_CHANGE") ||
            evidence["request_replay_allowed"] != JsonPrimitive(false)
        ) {
            return false
        }
        // A failed invocation can report zero bytes after an earlier stream already displayed text.
        // A cached denial must also agree with any transport measurements we retained.
        fun contradicts(key: String, expected: JsonPrimitive) = key in evidence && evidence[key] != expected
        if (contradicts("failed_event_provider_text_seen", JsonPrimitive(false)) ||
            contradicts("failed_event_answer_emitted", JsonPrimitive(false)) ||
            contradicts("generation_completed", JsonPrimitive(false)) ||
            contradicts("visible_output_bytes", JsonPrimitive(0)) ||
            contradicts("reasoning_output_bytes", JsonPrimitive(0)) ||
            contradicts("http_request_dispatched", JsonPrimitive(context.dispatched))
        ) {
            return false
        }
        if (context.stage == "provider_admission") return context.dispatched == false && context.remoteAcceptance == "NO"
        return context.stage == "response_stream" &&
            context.dispatched == true &&
            context.httpStatus == 200 &&
            evidence["stream_event_type"] == JsonPrimitive("response.failed") &&
            listOf("upstream_error_code", "upstream_error_type").any { evidence[it] == JsonPrimitive("insufficient_quota") } &&
            evidence["generation_completed"] == JsonPrimitive(false) &&
            evidence["visible_output_bytes"] == JsonPrimitive(0) &&
            evidence["reasoning_output_bytes"] == JsonPrimitive(0)
    }

    fun external(report: IssueReport): Boolean {
        val context = report.context ?: return false
        if (context.requiresReconciliation == true || context.remoteAcceptance == "YES") return false
        if (report.errorCode == "SOURCE_PAYMENT_REQUIRED" && explicitQuotaRefusal(context)) return true
        if (context.remoteAcceptance == "UNKNOWN") return false
        fun observed(key: String) = (context.diagnostics?.values?.get(key) as? JsonPrimitive)?.contentOrNull
        if (context.source == "CHAT_FAILURE") {
            return when (report.errorCode) {
                "REPOSITORY_TARGET_UNVERIFIED" -> context.stage == "repository_admission" && context.dispatched == false
                // #4342: nothing was searched, because the writing model has no known price. The chat asks for one.
                "RESEARCH_PARTIAL" -> context.stage == "delivery" && observed("research_delivery_criterion") == "RESEARCH_COMPLETION_PRICE_UNKNOWN" && observed("research_searches") == "0"
                // The chat names the switch. Every other readiness state can be a fault of the app.
                "TOOL_UNAVAILABLE" -> context.stage == "tool_readiness" && context.dispatched == false && observed("app_search_user_action") in disabledByThePerson
                "SOURCE_ACCESS_BLOCKED" -> context.httpStatus == 404 && context.remoteAcceptance == "NO" && observed("provider_rejection_category") == "PERMISSION"
                // The provider removed the model. The chat says so and asks for another one. OpenRouter has one
                // fixed address, so its 404 is about the model too. Any other 404 can still be a wrong address
                // of the app and stays a report.
                "SOURCE_UNAVAILABLE" ->
                    context.stage == "model_invocation" &&
                        context.remoteAcceptance == "NO" &&
                        (context.httpStatus == 410 || context.httpStatus == 404 && context.provider == "OPENROUTER")
                // The server at a custom address has no model with the name in the profile. The chat says which setting to change.
                "SELECTED_MODEL_NOT_AVAILABLE" ->
                    context.stage == "model_invocation" &&
                        context.remoteAcceptance == "NO" &&
                        context.httpStatus == 404 &&
                        observed("provider_rejection_category") == "MODEL_UNAVAILABLE"
                // The provider account has no credit left. The chat says so, and only the account can change it.
                "SOURCE_PAYMENT_REQUIRED" ->
                    context.stage == "model_invocation" &&
                        context.httpStatus in setOf(400, 402) &&
                        observed("provider_rejection_category") == "BILLING_UNAVAILABLE"
                // #4354: the profile uses a model on this phone that is not downloaded. Every other local start failure stays a report.
                "LOCAL_INITIALIZATION_FAILED" ->
                    context.stage == "backend_admission" && context.dispatched == false && observed("local_readiness_failure") == "MISSING_MODEL"
                // The app remembers a refusal that only a changed profile can end, and sends nothing.
                "PROVIDER_INVOCATION_FAILED" -> context.stage == "provider_admission" && context.dispatched == false
                // Nothing listened at the address of the Gateway, so no request left the phone.
                "GATEWAY_CAPABILITY_UNAVAILABLE" ->
                    context.stage == "connection_preflight" && context.dispatched == false && observed("gateway_capability_failure_kind") in unreachable && observed("http_request_dispatched") == "false"
                else -> false
            }
        }
        if (context.source != "TOOL_RESULT") return false
        // The app stopped the model from asking the same again after it had been answered. Nothing was sent and nothing failed.
        if (context.stage == "tool_precheck" && context.dispatched == false && answeredRepeat(context.diagnostics?.values.orEmpty())) return true
        if (refusedRead(report, context, ::observed) || ungrantedPhonePermission(report, context, ::observed) || correctedToolLookup(report, context)) return true
        return when (context.operation) {
            // A page that arrives after the answer has all the text it can hold is kept locally. The limit worked as intended.
            "read_url" ->
                report.errorCode in setOf("NETWORK_TIMEOUT", "DNS_RESOLUTION_FAILED", "SOURCE_ACCESS_BLOCKED", "SOURCE_PAYMENT_REQUIRED") ||
                    report.errorCode == "TOOL_BUDGET_EXHAUSTED" &&
                    observed("tool_budget_kind") == "RESULT_BYTES"
            "web_search" -> when (observed("search_failure_observation")) {
                "UPSTREAM_CHALLENGE" -> report.errorCode == "SOURCE_ACCESS_BLOCKED"
                "NO_ENGINE_SUCCEEDED" -> report.errorCode == "SOURCE_UNAVAILABLE"
                // #4355: the phone could not look up any address, so no search left it.
                else -> report.errorCode == "DNS_RESOLUTION_FAILED" && context.dispatched == false && context.retryable == true
            }
            // Someone pushed while the pull request was read. The task reads the new revision.
            "github_pr" -> report.errorCode == "GITHUB_PR_HEAD_CHANGED" && observed("pr_context_revision_changed") == "true" || lostConnection(report, context, ::observed)
            else -> lostConnection(report, context, ::observed)
        }
    }
}
