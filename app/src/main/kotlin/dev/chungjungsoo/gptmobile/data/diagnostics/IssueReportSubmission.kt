package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.data.github.GitHubAcceptancePublicationEvidence
import dev.chungjungsoo.gptmobile.data.network.RequestByteBudget
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Fixed-origin native delivery. An uncertain receipt is retried with the original report ID and bytes. */
internal class IssueReportSubmission(
    private val origin: String,
    private val client: OkHttpClient = defaultClient,
    private val now: () -> Long = System::currentTimeMillis
) {
    sealed interface Outcome
    data class Confirmed(val number: Int) : Outcome
    data class Failure(
        val code: String,
        val retryable: Boolean,
        val httpStatus: Int? = null,
        val retryNotBeforeMillis: Long? = null,
        val automaticRetry: Boolean = retryable,
        val creationRejected: Boolean = false
    ) : Outcome

    fun send(reportId: String, payload: String, beforeDispatch: () -> Unit = {}): Outcome {
        if (!configured(origin)) return Failure("REPORT_SERVICE_UNCONFIGURED", retryable = true, automaticRetry = false)
        if (payload.encodeToByteArray().size > IssueReport.MAX_PAYLOAD_BYTES) return Failure("REPORT_TOO_LARGE", retryable = false)
        val parsed = runCatching { IssueReport.json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
            ?: return Failure("REPORT_PAYLOAD_INVALID", retryable = false)
        if (parsed["reportId"] != JsonPrimitive(reportId)) return Failure("REPORT_PAYLOAD_INVALID", retryable = false)
        if (!IssueReportContext.validDiagnosticsIn(parsed["context"])) return Failure("REPORT_PAYLOAD_INVALID", retryable = false)
        val decoded = runCatching { IssueReport.json.decodeFromJsonElement(IssueReport.serializer(), parsed).also { it.approvedPayload() } }.getOrNull()
            ?: return Failure("REPORT_PAYLOAD_INVALID", retryable = false)
        val records = listOf(parsed) + decoded.batch?.incidents.orEmpty().map { member ->
            IssueReport.json.encodeToJsonElement(IssueReport.serializer(), IssueReportBatch.reconstruct(decoded, member)) as JsonObject
        }
        val requiredVersions = mutableSetOf<Int>()
        val requiredFeatures = mutableSetOf<String>()
        var minimumReporterVersion = 0
        if (decoded.batch != null) {
            contextSupport(emptySet(), setOf(IssueReportBatch.FEATURE), 2)?.let { return it }
            minimumReporterVersion = 2
        }
        for (record in records) {
            val childContext = record["context"] as? JsonObject
            if (childContext != null) {
                val version = (childContext["schemaVersion"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return Failure("INVALID_REPORT", retryable = false)
                val stage = (childContext["stage"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                val action = (childContext["recoveryAction"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                requiredVersions += IssueReportContext.requiredServiceVersions(version, stage, action)
            }
            val diagnostics = IssueReportDiagnostics.fromJson(childContext?.get("diagnostics"))
            requiredFeatures += diagnostics?.requiredServiceFeatures().orEmpty() + requiredCodeFeatures(record, childContext, diagnostics)
            minimumReporterVersion = maxOf(minimumReporterVersion, diagnostics?.requiredReporterVersion() ?: 0)
            val extendedFrames = (record["frames"] as? JsonArray).orEmpty().any { value ->
                (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(IssueReport::requiresExtendedFrameSupport) == true
            }
            if (extendedFrames) {
                requiredFeatures += IssueReport.FRAMEWORK_EXCEPTION_FRAMES_FEATURE
                minimumReporterVersion = maxOf(2, minimumReporterVersion)
            }
        }
        // Keep the existing extended response within its 4 KiB wire limit.
        // A legacy response to an unknown query cannot confirm these features.
        for (feature in DEDICATED_READINESS_QUERIES.keys) {
            if (requiredFeatures.remove(feature)) {
                contextSupport(requiredVersions, setOf(feature), maxOf(2, minimumReporterVersion))?.let { return it }
            }
        }
        if (requiredVersions.isNotEmpty() || requiredFeatures.isNotEmpty()) {
            contextSupport(requiredVersions, requiredFeatures, minimumReporterVersion)?.let { return it }
        }
        val request = Request.Builder().url("${origin.trimEnd('/')}/v1/issue-reports")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE)).build()
        beforeDispatch()
        return try {
            client.newCall(request).execute().use { response ->
                val transient = response.code in 500..599 || response.code in setOf(408, 425, 429)
                val retryAt = retryAfter(response.header("Retry-After"), now())
                val body = response.body
                val bounded = body != null && !body.source().request(MAX_RECEIPT_BYTES + 1)
                val text = if (bounded) body!!.string() else null
                if (!response.isSuccessful) {
                    val code = text?.let { raw ->
                        runCatching { ((IssueReport.json.parseToJsonElement(raw) as? JsonObject)?.get("error") as? JsonPrimitive)?.contentOrNull }.getOrNull()
                    }?.takeIf { it in ERROR_CODES } ?: "REPORT_HTTP_${response.code}"
                    return@use Failure(code, transient, response.code, retryAt)
                }
                if (text == null) return@use Failure("REPORT_RECEIPT_UNAVAILABLE", retryable = true, httpStatus = response.code)
                val receipt = IssueReport.json.parseToJsonElement(text) as? JsonObject ?: return@use Failure("REPORT_RECEIPT_INVALID", retryable = true, httpStatus = response.code)
                val identity = receipt["reportId"] as? JsonPrimitive
                val number = (receipt["number"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                val requiresBoundReceipt = records.any { "context" in it } || decoded.batch != null || "reportId" in receipt
                when {
                    requiresBoundReceipt && (identity?.isString != true || identity.content != reportId) -> Failure("REPORT_RECEIPT_MISMATCH", retryable = true, httpStatus = response.code)
                    number == null || number <= 0 -> Failure("REPORT_RECEIPT_INVALID", retryable = true, httpStatus = response.code)
                    else -> Confirmed(number)
                }
            }
        } catch (_: IOException) {
            Failure("REPORT_CONNECTION_FAILED", retryable = true)
        } catch (_: SerializationException) {
            Failure("REPORT_RECEIPT_INVALID", retryable = true)
        }
    }

    private fun contextSupport(requiredVersions: Set<Int>, requiredFeatures: Set<String>, minimumReporterVersion: Int): Failure? = try {
        val extended = requiredFeatures.any { it in EXTENDED_READINESS_FEATURES }
        val readinessLimit = if (extended) MAX_READINESS_BYTES else MAX_LEGACY_READINESS_BYTES
        val readinessQuery = requiredFeatures.singleOrNull()?.let(DEDICATED_READINESS_QUERIES::get) ?: when {
            requiredFeatures == setOf(IssueReportBatch.FEATURE) -> "?capabilities=incident-batch"
            extended -> "?capabilities=extended"
            else -> ""
        }
        client.newCall(Request.Builder().url("${origin.trimEnd('/')}/health/ready$readinessQuery").get().build()).execute().use { response ->
            if (!response.isSuccessful) {
                val retry = response.code in 500..599 || response.code in setOf(408, 425, 429)
                return@use Failure(if (retry) "REPORT_SERVICE_UNAVAILABLE" else "REPORT_SERVICE_UPDATE_REQUIRED", retryable = true, httpStatus = response.code, retryNotBeforeMillis = retryAfter(response.header("Retry-After"), now()), automaticRetry = retry)
            }
            val body = response.body
            if (body == null || body.source().request(readinessLimit + 1)) return@use Failure("REPORT_SERVICE_UNAVAILABLE", retryable = true)
            val ready = IssueReport.json.parseToJsonElement(body.string()) as? JsonObject ?: return@use Failure("REPORT_SERVICE_UNAVAILABLE", retryable = true)
            if (ready["service"] != JsonPrimitive("gpt-mobile-issue-reporter")) return@use Failure("REPORT_SERVICE_UNAVAILABLE", retryable = true)
            val versions = (ready["reportContextVersions"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeUnless { version -> version.isString }?.intOrNull }
            val features = (ready["reportDiagnosticFeatures"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { feature -> feature.isString }?.content }
            val reporterVersion = (ready["version"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            val supportsReporterVersion = minimumReporterVersion == 0 || reporterVersion != null && reporterVersion >= minimumReporterVersion
            if (supportsReporterVersion && versions.containsAll(requiredVersions) && features.containsAll(requiredFeatures)) null else Failure("REPORT_SERVICE_UPDATE_REQUIRED", retryable = true, automaticRetry = false)
        }
    } catch (_: IOException) {
        Failure("REPORT_SERVICE_UNAVAILABLE", retryable = true)
    } catch (_: SerializationException) {
        Failure("REPORT_SERVICE_UNAVAILABLE", retryable = true)
    }

    companion object {
        private const val MAX_RECEIPT_BYTES = 1024L
        private const val MAX_LEGACY_READINESS_BYTES = 1024L
        private const val MAX_READINESS_BYTES = 4096L
        private val DEDICATED_READINESS_QUERIES = mapOf(
            IssueReportDiagnostics.RESEARCH_DELIVERY_FEATURE to "?capabilities=research-delivery",
            IssueReportDiagnostics.VOICE_FOCUS_FIVE_ATTEMPTS_FEATURE to "?capabilities=voice-focus",
            IssueReportDiagnostics.WEB_SEARCH_POLICY_FEATURE to "?capabilities=web-search-policy"
        )
        private const val PROVIDER_TERMINAL_CAUSES_FEATURE = "PROVIDER_TERMINAL_CAUSES_V1"
        private const val TERMINAL_DELIVERY_CODES_FEATURE = "TERMINAL_DELIVERY_CODES_V1"
        private val EXTENDED_READINESS_FEATURES = setOf(
            IssueReportBatch.FEATURE,
            IssueReportCodes.CAUSAL_IDENTITY_FEATURE,
            IssueReportIncidentCapsule.ACCEPTANCE_PROOF_FEATURE,
            "ACCEPTANCE_SCOPE_EVIDENCE_V2",
            IssueReportIncidentCapsule.ARGUMENT_VALIDATOR_TYPE_FEATURE,
            IssueReportIncidentCapsule.PROVENANCE_FEATURE,
            IssueReportDiagnostics.GITHUB_VALIDATION_CONTEXT_FEATURE,
            IssueReportIncidentCapsule.CLAIM_REPAIR_FEATURE,
            IssueReportCodes.APPLICATION_FAILURE_CAUSES_FEATURE,
            IssueReportCodes.ANSWER_VALIDATION_CAUSES_FEATURE,
            RepositoryOperationReportContract.FEATURE,
            RepositoryOperationReportContract.TASK_SOURCE_FEATURE,
            IssueReport.FRAMEWORK_EXCEPTION_FRAMES_FEATURE,
            ExecutionCompletionDiagnostics.FEATURE,
            GitHubRunActivity.FEATURE,
            ExecutionCompletionDiagnostics.PROVIDER_LIMIT_CAUSE_FEATURE,
            IssueReportDiagnostics.SAVED_PAGE_REPLAY_FEATURE,
            "REPLAY_BUDGET_EVIDENCE_V1",
            "GRAPH_TRANSPORT_EVIDENCE_V1",
            "GRAPH_LOCAL_CONTEXT_FAILURE_V1",
            "TASK_AND_TOOL_FAILURE_DETAILS_V1",
            "READER_AND_RUN_FAILURE_DETAILS_V1",
            ExecutionCompletionDiagnostics.VISIBLE_OUTPUT_RECOVERY_FEATURE,
            IssueReportDiagnostics.COMBINED_SINGLE_PASS_FEATURE,
            VoiceExecutionDiagnostics.FEATURE,
            VoiceExecutionDiagnostics.RECOGNITION_LIFECYCLE_FEATURE,
            VoiceExecutionDiagnostics.MICROPHONE_OBSERVATION_FEATURE,
            VoiceExecutionDiagnostics.CAPTURE_RECOVERY_FEATURE,
            IncidentEpisodeDiagnostics.FEATURE,
            VoiceExecutionDiagnostics.FALLBACK_CAUSES_FEATURE,
            DispatchStageDiagnostics.FEATURE,
            VoiceExecutionDiagnostics.STREAMING_BACKEND_FEATURE,
            VoiceExecutionDiagnostics.STREAMING_NPU_FEATURE,
            VoiceExecutionDiagnostics.STREAMING_PACK_FEATURE,
            IssueReportDiagnostics.VOICE_STREAMING_INSTALL_FEATURE,
            IssueReportDiagnostics.VOICE_LARGE_MODEL_INSTALL_FEATURE,
            IssueReportDiagnostics.VOICE_ALIGNMENT_INSTALL_FEATURE,
            IssueReportDiagnostics.VOICE_INSTALL_WORKER_FEATURE,
            IssueReportIncidentCapsule.CONVERSATION_RECOVERY_FEATURE,
            IssueReportIncidentCapsule.TLS_TRANSPORT_PHASE_FEATURE,
            IssueReportDiagnostics.GITHUB_READ_REVISION_FEATURE,
            RequestByteBudget.FEATURE,
            IssueReportDiagnostics.SELECTED_MODEL_ADMISSION_FEATURE, IssueReportDiagnostics.REVIEW_CATALOG_FEATURE, IssueReportDiagnostics.ACTION_ONLY_FEATURE,
            IssueReportDiagnostics.REPEAT_PRIOR_CAUSE_FEATURE, IssueReportDiagnostics.PROFILE_BEHAVIOR_FEATURE,
            IssueReportDiagnostics.REPEAT_DNS_CAUSE_FEATURE, IssueReportDiagnostics.LOCAL_MODEL_SELECTION_FEATURE,
            IssueReportDiagnostics.SEARCH_READINESS_FEATURE, IssueReportDiagnostics.SILENCED_INPUT_FEATURE,
            IssueReportDiagnostics.INCIDENT_DETAIL_FEATURE,
            IssueReportDiagnostics.RECOVERY_REPORT_FEATURE,
            IssueReportDiagnostics.MISSING_TOOL_IDENTITY_FEATURE,
            IssueReportDiagnostics.PRECHECK_GROUP_FEATURE,
            IssueReportDiagnostics.POLICY_SELECTION_FEATURE,
            IssueReportDiagnostics.DEVICE_PRIVACY_POLICY_FEATURE,
            IssueReportDiagnostics.CRAWLER_POLICY_FEATURE,
            "AUDIO_FOCUS_MODE_V1",
            IssueReportDiagnostics.VOICE_FOCUS_RETRIES_FEATURE,
            IssueReportDiagnostics.VOICE_FOCUS_FOUR_ATTEMPTS_FEATURE,
            IssueReportIncidentCapsule.FAILED_EVENT_OUTPUT_FEATURE,
            "CLAIM_EXTRACTION_SCHEMA_HASH_V1",
            GitHubAcceptancePublicationEvidence.FEATURE,
            dev.chungjungsoo.gptmobile.data.github.GitHubAcceptanceExplanation.FEATURE,
            GitHubAcceptancePublicationEvidence.OBSERVATION_FEATURE,
            GitHubAcceptancePublicationEvidence.ISSUE_INTAKE_FEATURE,
            IssueReportIncidentCapsule.REPEAT_ADMISSION_FEATURE,
            IssueReportIncidentCapsule.REPEAT_HISTORY_FEATURE,
            IssueReportIncidentCapsule.GITHUB_CI_SEMANTIC_FEATURE,
            IssueReportIncidentCapsule.GITHUB_SEARCH_VALIDATION_FEATURE,
            IssueReportIncidentCapsule.GITHUB_SEARCH_ARGUMENT_FEATURE,
            IssueReportIncidentCapsule.TOOL_INVENTORY_PAGINATION_FEATURE,
            IssueReportIncidentCapsule.TOOL_EVENT_PERSISTENCE_FEATURE,
            IssueReportIncidentCapsule.SQLITE_CONSTRAINT_FEATURE,
            IssueReportIncidentCapsule.URL_READER_AVAILABILITY_FEATURE,
            IssueReportIncidentCapsule.GITHUB_POLICY_RESPONSE_FEATURE,
            "REPORT_TEXT_ATTACHMENT_V1",
            TERMINAL_DELIVERY_CODES_FEATURE,
            PROVIDER_TERMINAL_CAUSES_FEATURE,
            IssueReportDiagnostics.PAGINATION_AND_PROVIDER_LIMIT_FEATURE,
            IssueReportIncidentCapsule.GITHUB_PR_CONTEXT_RACE_FEATURE,
            "TOOL_PROTOCOL_FRAME_DIAGNOSTICS_V1",
            PrivacyFailureEvidence.FEATURE,
            PrivacyFinalRequestFailureEvidence.FEATURE,
            dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCapabilityFailureEvidence.FEATURE,
            IssueReportCodes.TYPED_ACCEPTANCE_FEATURE
        )
        private val REVIEW_CODES = setOf("REVIEW_INPUT_REQUIRED", "GITHUB_REVIEW_COMPARISON_REQUIRED")
        private val RECOVERY_CODES = setOf(
            "TOOL_BUDGET_EXHAUSTED",
            "VALIDATION_POLICY_REQUIRED", "VALIDATION_CHECKS_REQUIRED", "VALIDATION_CHECK_UNSUPPORTED",
            "ACCEPTANCE_CONTRACT_REQUIRED", "ACCEPTANCE_PRODUCER_REQUIRED",
            "SOURCE_REVISION_REQUIRED", "SOURCE_REVISION_CHANGED",
            "VALIDATION_REVISION_UNAVAILABLE", "VALIDATION_RUNTIME_UNAVAILABLE", "ENGINEERING_REPOSITORY_ACCESS_REQUIRED"
        )
        private val REPORT_EVENT = Regex("-[0-9]{1,5}ms [DIWEF] (?:app|chat|voice|gateway|local|tools) ([A-Z][A-Z0-9_]{0,63})")
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
        private val defaultClient = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(40, TimeUnit.SECONDS).build()
        private val ERROR_CODES = setOf("HTTPS_ORIGIN_REQUIRED", "JSON_REQUIRED", "REPORT_TOO_LARGE", "INVALID_REPORT", "GITHUB_REJECTED", "REPORT_ID_CONFLICT", "RATE_LIMITED", "GITHUB_UNAVAILABLE", "RETRY_LATER", "AWAITING_GITHUB_RECEIPT", "REPORT_STORE_UNAVAILABLE")

        private fun requiredCodeFeatures(report: JsonObject, context: JsonObject?, diagnostics: IssueReportDiagnostics?): Set<String> {
            fun code(value: kotlinx.serialization.json.JsonElement?) = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
            val codes = listOfNotNull(code(report["errorCode"]), code(context?.get("originalFailureCode"))) +
                // Only validated code fields can extend the hosted service contract.
                // A nested cause needs the same capability as a top-level failure.
                listOf("provider_failure_code", "causal_failure_code", "voice_chat_failure_code").mapNotNull { code(diagnostics?.values?.get(it)) } +
                (report["events"] as? JsonArray).orEmpty().take(IssueReport.EVENT_LIMIT).mapNotNull { event ->
                    code(event)?.let(REPORT_EVENT::matchEntire)?.groupValues?.get(1)
                }
            return buildSet {
                if (VoiceExecutionDiagnostics.RELEASE_UNCONFIRMED_CODE in codes) add(VoiceExecutionDiagnostics.CAPTURE_RECOVERY_FEATURE)
                if (code(context?.get("reasonCode")) in IssueReportIncidentCapsule.claimRepairCodes ||
                    code(context?.get("recoveryAction")) in IssueReportIncidentCapsule.claimRepairActions
                ) {
                    add(IssueReportIncidentCapsule.CLAIM_REPAIR_FEATURE)
                }
                if (codes.any { it in IssueReportCodes.applicationFailureCauses } ||
                    code(diagnostics?.values?.get("provider_failure_code")) in ProviderFailureReceipt.REQUIRED_TOOL_CODES
                ) {
                    add(IssueReportCodes.APPLICATION_FAILURE_CAUSES_FEATURE)
                }
                if (codes.any { it in IssueReportCodes.answerValidationCauses }) add(IssueReportCodes.ANSWER_VALIDATION_CAUSES_FEATURE)
                // READ_DEADLINE already belongs to the top-level, context and event contract.
                // Its new tool diagnostic projection still negotiates through requiredServiceFeatures().
                if (codes.any { it != "READ_DEADLINE" && it in RepositoryOperationReportContract.errorCodes }) add(RepositoryOperationReportContract.FEATURE)
                if (codes.any { it in RepositoryOperationReportContract.taskSourceErrorCodes }) add(RepositoryOperationReportContract.TASK_SOURCE_FEATURE)
                if (codes.any { it in ExecutionCompletionDiagnostics.codes } ||
                    code(context?.get("recoveryAction")) in ExecutionCompletionDiagnostics.actions ||
                    code(context?.get("reasonCode")) == "GITHUB_SEARCH_FUZZY_QUERY_INVALID" ||
                    code(context?.get("stage")) == "application_persistence"
                ) {
                    add(ExecutionCompletionDiagnostics.FEATURE)
                }
                if (code(context?.get("recoveryAction")) == ExecutionCompletionDiagnostics.INSPECT_SAVED_PROVIDER_ATTEMPT) {
                    add(ExecutionCompletionDiagnostics.VISIBLE_OUTPUT_RECOVERY_FEATURE)
                }
                if (RequestByteBudget.CODE in codes) add(RequestByteBudget.FEATURE)
                if ("GITHUB_VERIFICATION_INTERNAL_ERROR" in codes ||
                    codes.any { it in dev.chungjungsoo.gptmobile.data.agent.ProviderRecoveryFailure.CODES } ||
                    code(context?.get("recoveryAction")) in setOf("INSPECT_VERIFICATION_FAILURE", "INSPECT_CONTINUATION_FAILURE", "REPLAN_REQUEST_BUDGET", "SEND_ORIGINAL_REQUEST")
                ) {
                    add(IssueReportIncidentCapsule.CONVERSATION_RECOVERY_FEATURE)
                }
                if (PrivacyFailureEvidence.CODE in codes) add(PrivacyFailureEvidence.FEATURE)
                if (PrivacyFinalRequestFailureEvidence.CODE in codes) add(PrivacyFinalRequestFailureEvidence.FEATURE)
                if ("OUTPUT_CONTINUATION_NO_PROGRESS" in codes ||
                    "PROVIDER_INVOCATION_FAILED" in codes ||
                    code(diagnostics?.values?.get("provider_failure_code")) == "BUDGET_RESTRICTED"
                ) {
                    add(PROVIDER_TERMINAL_CAUSES_FEATURE)
                }
                if ("GITHUB_RUN_INTERRUPTED" in codes || "OUTPUT_CONTINUATION_UNAVAILABLE" in codes) add(TERMINAL_DELIVERY_CODES_FEATURE)
                if ("attachment" in report) add("REPORT_TEXT_ATTACHMENT_V1")
                if (codes.any { it in REVIEW_CODES }) add("REVIEW_COMPARISON_V1")
                if (codes.any { it in RECOVERY_CODES }) add("ISSUE_RECOVERY_CODES_V1")
                if (codes.any { it in IssueReportCodes.typedAcceptanceCodes }) add(IssueReportCodes.TYPED_ACCEPTANCE_FEATURE)
                if (codes.any { it in IssueReportCodes.silencedCaptureCodes }) add(IssueReportCodes.CAUSAL_IDENTITY_FEATURE)
                if ("REPLAY_EVIDENCE_REQUIRED" in codes) add("REPLAY_BUDGET_EVIDENCE_V1")
                if ("GITHUB_TOOL_CONTEXT_BUDGET" in codes) add("GITHUB_SCHEMA_BUDGET_EVIDENCE_V1")
                if ("GITHUB_PROFILE_LOCKED" in codes) add("PROFILE_SELECTION_EVIDENCE_V1")
                if ("GITHUB_COOLDOWN_ACTIVE" in codes || code(diagnostics?.values?.get("tool_error_code")) == "GITHUB_COOLDOWN_ACTIVE") add("GH_COOLDOWN_V1")
                if ("TOOL_PROTOCOL_INVALID_FRAME" in codes) add("COMPLETION_EVIDENCE_V1")
                if ("COMBINED_REQUIREMENTS_UNMET" in codes) add("EXECUTION_OUTCOME_DIAGNOSTICS_V1")
            }
        }

        fun configured(origin: String): Boolean {
            val url = origin.toHttpUrlOrNull() ?: return false
            return url.scheme == "https" && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() && url.encodedPath == "/" && url.query == null && url.fragment == null
        }

        internal fun retryAfter(value: String?, now: Long): Long? {
            value ?: return null
            val seconds = value.trim().toLongOrNull()
            if (seconds != null && seconds >= 0) return runCatching { Math.addExact(now, Math.multiplyExact(seconds, 1000L)) }.getOrElse { Long.MAX_VALUE }
            return runCatching { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli().coerceAtLeast(now) }.getOrNull()
        }
    }
}

/** Durable state transitions are shared by the worker and its restart/retry regressions. */
internal object IssueReportDelivery {
    const val MAX_AUTOMATIC_ATTEMPTS = 5
    enum class Result { CONFIRMED, RETRY, FAILED }

    suspend fun attempt(outbox: IssueReportOutbox, reportId: String, send: suspend (String, String) -> IssueReportSubmission.Outcome, now: Long = System.currentTimeMillis(), onSending: suspend () -> Unit = {}): Result {
        val approved = checkNotNull(outbox.load(reportId)) { "Approved report is unavailable" }
        if (approved.state == IssueReportOutbox.State.SENT) return Result.CONFIRMED
        if (approved.state == IssueReportOutbox.State.FAILED) return Result.FAILED
        if (approved.automaticAttempts >= MAX_AUTOMATIC_ATTEMPTS) {
            outbox.failed(reportId, IssueReportSubmission.Failure(approved.failureCode ?: "REPORT_CONFIRMATION_PENDING", retryable = true, httpStatus = approved.httpStatus, retryNotBeforeMillis = approved.retryNotBeforeMillis, automaticRetry = false), automaticRetry = false)
            return Result.FAILED
        }
        if (approved.retryNotBeforeMillis > now) return Result.RETRY
        val sending = outbox.sending(reportId)
        onSending()
        return when (val outcome = send(reportId, sending.payload)) {
            is IssueReportSubmission.Confirmed -> {
                outbox.sent(reportId, outcome.number)
                Result.CONFIRMED
            }
            is IssueReportSubmission.Failure -> {
                val retry = outcome.retryable && outcome.automaticRetry && sending.automaticAttempts < MAX_AUTOMATIC_ATTEMPTS
                outbox.failed(reportId, outcome, retry)
                if (retry) Result.RETRY else Result.FAILED
            }
        }
    }
}
