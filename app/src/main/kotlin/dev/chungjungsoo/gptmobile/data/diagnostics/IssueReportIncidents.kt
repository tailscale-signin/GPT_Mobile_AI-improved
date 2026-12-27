package dev.chungjungsoo.gptmobile.data.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.SharedPreferences
import android.os.Process
import android.util.AtomicFile
import dev.chungjungsoo.gptmobile.data.research.researchHash
import dev.chungjungsoo.gptmobile.data.voice.VoiceDiagnosticTrace
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Reporting may lose evidence, but must never replace an operation's outcome. */
internal fun <T> captureIssueReport(capture: () -> T): T? = try {
    DiagnosticProcessingBudget.optional { allowance -> if (allowance.constrained) null else capture() }
} catch (failure: Throwable) {
    if (failure is CancellationException || failure !is Exception && failure !is LinkageError) throw failure
    // Reporting must not re-enter its own failing formatter, storage or exception projection.
    null
}

/** Local projection for public reports. Raw messages, identifiers and OS logcat never enter it. */
internal object IssueReportIncidents {
    private const val RECENT_MILLIS = 60_000L
    private const val DUPLICATE_MILLIS = 3_000L
    private const val PENDING_LIMIT = 24
    private val lock = Any()
    private data class RecentEvent(val timeMillis: Long, val line: String, val codedWarning: Boolean)

    private val events = ArrayDeque<RecentEvent>()
    private data class FailureKey(
        val feature: ReportFeature,
        val code: String,
        val runId: String?,
        val invocationId: String?,
        val callId: String?,
        val jobId: String?,
        val activeJobId: String?,
        val stage: String?,
        val exceptionFingerprint: String?,
        val observedAttempt: String?
    )
    private data class ObservedEmitter(val cause: IssueReportIncidentCapsule.CausalIdentity, val attempt: String)
    private data class PendingPrecheck(val identity: ToolReportDiagnostics.PrecheckIdentity, val calls: MutableSet<String>)

    private val pendingPrechecks = mutableMapOf<String, PendingPrecheck>()
    private val pendingProviderOccurrences = mutableMapOf<String, MutableSet<String>>()
    private val lastFailures = mutableMapOf<FailureKey, Long>()
    private val lastCauses = mutableMapOf<ObservedEmitter, Long>()
    private val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pendingCorrelations = Channel<IssueReport>(PENDING_LIMIT)
    private val mutablePending = MutableStateFlow<List<IssueReport>>(emptyList())
    private val mutablePrivate = MutableStateFlow(false)
    val pending = mutablePending.asStateFlow()
    val privateSession = mutablePrivate.asStateFlow()

    @Volatile private var context: Context? = null

    @Volatile private var processState: SharedPreferences? = null

    @Volatile private var correlations: IssueReportCorrelationIndex? = null
    private val isPrivate: Boolean get() = mutablePrivate.value || AppLogRecorder.privateSessionActive

    init {
        persistenceScope.launch {
            for (report in pendingCorrelations) {
                try {
                    retainCorrelation(report)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Send and export retry this write and expose failure explicitly.
                }
            }
        }
    }

    fun initialize(context: Context) {
        this.context = context.applicationContext
        correlations = null
        clearDiagnosticSnapshots()
    }

    private suspend fun correlationIndex(): IssueReportCorrelationIndex = withContext(Dispatchers.IO) {
        correlations ?: run {
            val owner = checkNotNull(context) { "Issue reporting is not initialized." }
            IssueReportCorrelationIndex(File(owner.noBackupFilesDir, "issue-report-correlations.json")).also {
                if (context === owner) correlations = it
            }
        }
    }

    /** Approved Send waits for this join before delivery; retries retain the same public UUID. */
    suspend fun retainCorrelation(report: IssueReport) {
        correlationIndex().retain(report, crashCausalEvidence(report))
    }

    suspend fun correlationSnapshot(): List<JsonObject> {
        if (isPrivate) return emptyList()
        val index = correlationIndex()
        pending.value.forEach { index.retain(it, crashCausalEvidence(it)) }
        val batches = context?.let { owner ->
            withContext(Dispatchers.IO) {
                IssueReportOutbox.forContext(owner).entries().mapNotNull { it.batchSnapshot }.map { snapshot ->
                    JsonObject(mapOf("kind" to JsonPrimitive("issue_report_batch"), "snapshot" to IssueReport.json.encodeToJsonElement(IssueReportBatchSnapshot.serializer(), snapshot)))
                }
            }
        }.orEmpty()
        return (index.snapshot() + batches).takeUnless { isPrivate }.orEmpty()
    }

    fun privacyChanged(active: Boolean) = synchronized(lock) {
        mutablePrivate.value = active
        if (active) clearRecent()
        processState?.edit()?.putBoolean("private", active)?.apply()
    }

    fun clearRecent() = synchronized(lock) {
        events.clear()
        lastFailures.clear()
        lastCauses.clear()
        pendingPrechecks.clear()
        pendingProviderOccurrences.clear()
        clearDiagnosticSnapshots()
    }

    private fun clearDiagnosticSnapshots() {
        DebugSession.clear()
        ReportDiagnosticSnapshots.clear()
        VoiceDiagnosticTrace.clearAll()
    }

    /** Explicit manual selection only; automatic failures use their own producer fields. */
    fun diagnosticCaptureEnabled(): Boolean = LocalDiagnosticsPolicy.enabled && !isPrivate

    fun diagnosticSnapshot(area: String): IssueReportDiagnostics? = synchronized(lock) {
        if (!LocalDiagnosticsPolicy.enabled || isPrivate || area !in IssueReportDiagnostics.areas) return null
        if (area == "VOICE") VoiceDiagnosticTrace.manualSnapshot()?.let(ReportDiagnosticSnapshots::retain)
        ReportDiagnosticSnapshots.latest(area)
    }

    /** A later scheduler observation is available for an explicit follow-up, never appended to approved bytes. */
    fun providerRecoveryObservation(fields: Map<String, Any?>) = synchronized(lock) {
        if (!LocalDiagnosticsPolicy.enabled || isPrivate) return@synchronized
        fun hash(key: String): String? {
            val text = when (val value = fields[key]) {
                is String -> value
                is JsonPrimitive -> value.takeIf { it.isString }?.contentOrNull
                else -> null
            }
            return text?.takeIf { it.isNotBlank() && it.length <= 256 }?.let(::researchHash)
        }
        val evidence = IssueReportContext.fromFields(
            "STRUCTURED_EVENT",
            IssueReportIncidentCapsule.fields(
                ReportFeature.CHAT,
                "STRUCTURED_EVENT",
                "PROVIDER_RATE_LIMITED",
                fields + mapOf("diagnostic_area" to "PROVIDER", "profile_hash" to hash("profile_id"), "model_hash" to hash("model"))
            )
        )
        if (evidence.runIdHash != null) evidence.diagnostics?.let(ReportDiagnosticSnapshots::retain)
    }

    fun recentEvents(): List<String> = synchronized(lock) {
        if (isPrivate) return emptyList()
        val now = System.nanoTime() / 1_000_000L
        events.filter { it.timeMillis >= now - RECENT_MILLIS }.map { "-${(now - it.timeMillis).coerceAtLeast(0)}ms ${it.line}" }
    }

    fun log(tag: String, level: String, tracking: Boolean) = log(tag, level, tracking, null)

    fun log(tag: String, level: String, tracking: Boolean, code: String?, error: Throwable? = null, fields: Map<String, Any?> = emptyMap(), source: String? = null) {
        if (fatalDiagnosticInput(error)) return
        captureIssueReport { logAdmitted(tag, level, tracking, code, error, fields, source) }
    }

    private fun logAdmitted(tag: String, level: String, tracking: Boolean, code: String?, error: Throwable?, fields: Map<String, Any?>, source: String?) {
        if (!LocalDiagnosticsPolicy.enabled && !tracking || isPrivate) return
        val severity = level.firstOrNull()?.takeIf { it in "DIWEF" } ?: return
        // Only application-owned tags with known meaning. Ignore raw logcat and the reporting pipeline.
        val feature = when (tag) {
            "Application", "Startup", "Database", "Download", "PluginSettings", "Rendering" -> ReportFeature.APP
            "Send", "Combined", "CombinedRetry", "Streaming", "Provider", "Network", "Recovery" -> ReportFeature.CHAT
            "VoiceEngine", "VoiceTiming", "VoiceRecognition", "VoicePlayback" -> ReportFeature.VOICE
            "Gateway", "GatewayQueue", "GatewayObserver", "GitHub", "GitHubExecution" -> ReportFeature.GATEWAY
            "LocalModel", "LocalImport", "LocalConnection", "LocalAssist" -> ReportFeature.LOCAL
            "Tools", "Tool", "Agent", "ToolCatalog", "MCP", "Research", "ResearchExamine" -> ReportFeature.TOOLS
            else -> return
        }
        if (LocalDiagnosticsPolicy.enabled) DebugSession.count(feature, severity)
        if (severity == 'E' && LocalDiagnosticsPolicy.enabled && feature != ReportFeature.CHAT && feature != ReportFeature.VOICE) {
            val evidence = if (tag == "MCP") fields + ("operation" to "mcp") else fields
            val reportSource = source?.takeIf { it in IssueReportContext.sources } ?: "STRUCTURED_EVENT".takeIf { evidence.isNotEmpty() }
            val toolContext = if (reportSource == "TOOL_RESULT") IssueReportContext.fromFields(reportSource, evidence) else null
            val toolPrecheck = toolContext?.let { it.stage == "tool_precheck" && it.dispatched == false } == true
            val precheck = if (feature == ReportFeature.TOOLS && toolContext != null) {
                IssueReportCodes.nativeGitHubPrecheck(code, toolContext)
            } else {
                null
            }
            val reportEvidence = if (precheck?.recoveryAction != null &&
                evidence.keys.none { it in setOf("recovery_action", "next_action", "recoveryAction", "nextAction") }
            ) {
                evidence + ("recovery_action" to precheck.recoveryAction)
            } else {
                evidence
            }
            val capturedBudgetKind = toolContext?.diagnostics?.values?.get("tool_budget_kind") != null
            val sourceBudgetKind = reportSource == "TOOL_RESULT" && evidence["tool_budget_kind"] in setOf("CALLS", "RESULT_BYTES", "BOTH", "COMBINED_WORK")
            val toolBudget = toolPrecheck && (capturedBudgetKind || sourceBudgetKind)
            // Exhaustion can accompany the last admitted call's specific failure; it is not its cause.
            val fallbackCode = if (toolBudget) {
                "TOOL_BUDGET_EXHAUSTED"
            } else if (toolPrecheck) {
                "TOOL_FAILURE"
            } else {
                "APP_ERROR"
            }
            // A trusted local dependency admission can reject a tool before
            // dispatch because no call allowance remains. Generic TOOL_FAILURE
            // must not hide this distinct, actionable budget condition.
            val validatedAdmissionReasons = (evidence["dependency_admission_reasons"] as? List<*>)
                ?.takeIf { reasons ->
                    reasons.isNotEmpty() &&
                        reasons.size <= 16 &&
                        reasons.all { reason ->
                            reason is String && dev.chungjungsoo.gptmobile.data.agent.ToolDependencyDiagnostics.Admission.entries.any { it.name == reason }
                        }
                }
            val capturedCallAllowance = (toolContext?.diagnostics?.values?.get("dependency_admission_reasons") as? JsonArray)
                ?.contains(JsonPrimitive("CALL_ALLOWANCE")) == true
            val trustedSourceCallAllowance = reportSource == "TOOL_RESULT" && validatedAdmissionReasons?.contains("CALL_ALLOWANCE") == true
            val callAllowanceExhausted = toolPrecheck && (capturedCallAllowance || trustedSourceCallAllowance)
            val publicCode = if (callAllowanceExhausted && code in setOf(null, "TOOL_FAILURE", "DEPENDENCY_FAILED", "DEPENDENCY_DEFERRED")) {
                "TOOL_BUDGET_EXHAUSTED"
            } else {
                precheck?.code ?: IssueReportCodes.select(code, fallbackCode)
            }
            failure(feature, publicCode, error, reportEvidence, reportSource)
        } else {
            synchronized(lock) {
                if (!isPrivate) addEvent(severity, feature, IssueReportCodes.known(code))
            }
        }
    }

    fun failure(feature: ReportFeature, code: String) = failure(feature, code, null)

    fun failure(feature: ReportFeature, code: String, error: Throwable?, fields: Map<String, Any?> = emptyMap(), source: String? = null) =
        failureFromOrigin(feature, code, error, fields, source) { true }

    /** Recheck asynchronous producer authority under the same lock as privacy and publication. */
    internal fun failureFromOrigin(feature: ReportFeature, code: String, error: Throwable?, fields: Map<String, Any?>, source: String?, originAllowed: () -> Boolean) {
        if (fatalDiagnosticInput(error)) return
        captureIssueReport { failureFromOriginAdmitted(feature, code, error, fields, source, originAllowed) }
    }

    private fun failureFromOriginAdmitted(feature: ReportFeature, code: String, error: Throwable?, fields: Map<String, Any?>, source: String?, originAllowed: () -> Boolean) {
        if (!LocalDiagnosticsPolicy.enabled || isPrivate || context == null) return
        synchronized(lock) {
            if (!LocalDiagnosticsPolicy.enabled || isPrivate || !originAllowed()) return
            val now = System.nanoTime() / 1_000_000L
            val publicCode = IssueReportCodes.select(code, fallbackCode(feature))
            val reportSource = source ?: if (fields.isNotEmpty()) {
                "STRUCTURED_EVENT"
            } else if (error == null) {
                "CODE_ONLY"
            } else {
                "EXCEPTION"
            }
            // A trusted TOOL_RESULT failure can carry a dispatched result phase
            // even when the producer did not supply a broad failed_stage. Only
            // synthesize the constant execution boundary for source-owned phases:
            // never turn a precheck refusal or an unknown outcome into a remote failure.
            val toolDispatchPhase = when (val value = fields["tool_dispatch_phase"]) {
                is String -> value
                is JsonPrimitive -> value.contentOrNull
                else -> null
            }
            val rawPhase = fields["phase"]
            val reportFields = if (
                feature == ReportFeature.TOOLS &&
                reportSource == "TOOL_RESULT" &&
                toolDispatchPhase in setOf("READ_FAILED", "OBSERVED", "FAILED") &&
                listOf("failed_stage", "failedStage", "failurePhase", "stage").none { it in fields } &&
                (rawPhase == null || rawPhase == toolDispatchPhase || (rawPhase as? JsonPrimitive)?.contentOrNull == toolDispatchPhase)
            ) {
                fields + ("failed_stage" to "tool_execution")
            } else {
                fields
            }
            // Producer-owned exceptions are typed evidence even when the public
            // error code is generic. Retain only allowlisted cause categories as
            // hashes; do not copy messages, stack strings or a nearby run's state.
            val exceptionFields = if (error != null && "cause_types" !in reportFields) {
                reportFields + ("cause_types" to dev.chungjungsoo.gptmobile.data.network.sanitizedCauseTypes(error).take(4))
            } else {
                reportFields
            }
            val evidence = IssueReportContext.fromFields(
                reportSource,
                IssueReportIncidentCapsule.fields(feature, reportSource, publicCode, if (feature == ReportFeature.APP) exceptionFields + appDiagnosticFields(code) else exceptionFields)
            )
            // Distinct failures may share a public code and run within the debounce window.
            // Retain observed stage and a sanitized exception fingerprint in the private key;
            // neither raw exception text nor stack details are stored in this index.
            val fingerprint = evidence.exceptionFingerprint ?: error?.let(IssueReportContext::exceptionFingerprint)
            val cause = IssueReportIncidentCapsule.identity(evidence, publicCode)
            // Only a concrete current emitter can suppress another report. An original
            // operation identity is not the identity of every subsequent retry/refusal.
            val checkpointAttempt = if (fields["observed_outcome"] is JsonObject) {
                (evidence.diagnostics?.values?.get("incident_attempt_hash") as? JsonPrimitive)?.contentOrNull
            } else {
                null
            }
            val propagatedCall = if (cause?.provenance == "TOOL_CALL") {
                (fields["causal_id"] as? String)?.takeIf { it.length in 1..256 && it.none(Char::isISOControl) }
                    ?.let { IssueReportContext.identifierHash("call", it) }
            } else {
                null
            }
            val currentCall = evidence.callIdHash ?: propagatedCall
            val strongEmitter = IncidentEpisodeDiagnostics.duplicateEmitterEligible(evidence.runIdHash, currentCall, evidence.invocationIdHash) ||
                evidence.runIdHash != null &&
                checkpointAttempt != null
            val currentAttempt = checkpointAttempt ?: currentCall ?: evidence.invocationIdHash
            val emitter = if (strongEmitter && currentAttempt != null && cause != null) ObservedEmitter(cause, currentAttempt) else null
            val key = FailureKey(feature, publicCode, evidence.runIdHash, evidence.invocationIdHash, currentCall, evidence.jobIdHash, evidence.activeJobIdHash, evidence.stage, fingerprint, checkpointAttempt)
            val precheck = if (feature == ReportFeature.TOOLS && reportSource == "TOOL_RESULT" && evidence.dispatched == false && evidence.requiresReconciliation != true) {
                fields["local_precheck_identity"] as? ToolReportDiagnostics.PrecheckIdentity
            } else {
                null
            }
            if (feature == ReportFeature.TOOLS && mergePrecheck(evidence, publicCode, precheck)) return
            evidence.diagnostics?.let(ReportDiagnosticSnapshots::retain)
            addEvent('E', feature, publicCode)
            if (strongEmitter && cause == null && (lastFailures[key] ?: Long.MIN_VALUE / 2) + DUPLICATE_MILLIS > now) return
            if (emitter != null && (lastCauses[emitter] ?: Long.MIN_VALUE / 2) + DUPLICATE_MILLIS > now) return
            lastFailures.entries.removeAll { it.value < now - DUPLICATE_MILLIS }
            lastCauses.entries.removeAll { it.value < now - DUPLICATE_MILLIS }
            if (lastFailures.size >= 128) lastFailures.remove(lastFailures.minBy { it.value }.key)
            if (strongEmitter && cause == null) lastFailures[key] = now
            if (emitter != null) {
                if (lastCauses.size >= 128) lastCauses.remove(lastCauses.minBy { it.value }.key)
                lastCauses[emitter] = now
            }
            val report = IssueReport.debug(feature, publicCode, recentEvents(), error, evidence)
            addPending(if (error == null) report.withCapturedException(fields) else report, precheck)
        }
    }

    fun chatFailure(code: String?, rateLimited: Boolean) = chatFailure(code, rateLimited, null)

    fun chatFailure(code: String?, rateLimited: Boolean, error: Throwable?, fields: Map<String, Any?> = emptyMap(), invocationId: String? = null) {
        if (fatalDiagnosticInput(error)) return
        captureIssueReport { chatFailureAdmitted(code, rateLimited, error, fields, invocationId) }
    }

    /** Reporting aliases only. An observed terminal event does not prove how a provider request ended. */
    private fun agentFailureCategory(code: String?, input: IssueReportContext, fields: Map<String, Any?>): String? {
        if (input.requiresReconciliation == true || input.httpStatus != null || input.remoteAcceptance == "UNKNOWN") return null
        val boundary = IssueReportIncidentCapsule.ExceptionCaptureSite.AGENT_FAILED_EVENT.name
        if (fields["incident_capture_site"] !in setOf(boundary, JsonPrimitive(boundary)) ||
            fields["failed_event_code_present"] !in setOf(true, JsonPrimitive(true))
        ) {
            return null
        }
        val review = input.stage == "answer_review" &&
            fields["stage_owner"] in setOf("github_review", JsonPrimitive("github_review")) &&
            fields["failed_event_details_present"] in setOf(true, JsonPrimitive(true))
        return when (code) {
            "GITHUB_REVIEW_BLOCKED" -> "REVIEW_INPUT_REQUIRED".takeIf { review }
            "GITHUB_REVIEW_INVALID_VERDICT" -> "OUTPUT_PROTOCOL_INVALID".takeIf { review }
            "GITHUB_REVIEW_INDETERMINATE" -> "GITHUB_EVIDENCE_REQUIRED".takeIf { review }
            "GITHUB_REVIEW_BUDGET_EXHAUSTED" -> "BUDGET_RESTRICTED".takeIf { review }
            // Finalization can also stop on a round limit or after a partial answer.
            "FINAL_RESPONSE_REQUIRED" -> "NO_VISIBLE_ANSWER".takeIf {
                input.stage == null &&
                    fields["failed_event_answer_emitted"] in setOf(false, JsonPrimitive(false)) &&
                    fields["failed_event_details_present"] in setOf(false, JsonPrimitive(false))
            }
            "RUN_DEADLINE_REACHED" -> "RESOURCE_DEADLINE"
            "OUTPUT_CONTINUATION_DISABLED" -> "OUTPUT_CONTINUATION_UNAVAILABLE"
            "OUTPUT_CONTINUATION_BUDGET_EXHAUSTED", "COMBINED_OUTPUT_LIMIT_EXCEEDED" -> "OUTPUT_LIMIT"
            "GITHUB_EVIDENCE_ADVANCED_DURING_VERIFICATION" -> "GITHUB_EVIDENCE_REQUIRED"
            "GITHUB_EVIDENCE_RETENTION_INCOMPLETE", "GITHUB_REVIEW_REQUIRED" -> "GITHUB_TASK_INCOMPLETE"
            "COMBINED_RECORD_INCOMPLETE", "COMBINED_LENGTH_REQUIREMENT_UNMET" -> "COMBINED_REQUIREMENTS_UNMET"
            "COMBINED_WRITER_STALLED" -> "OUTPUT_CONTINUATION_NO_PROGRESS"
            "COMBINED_EMPTY_OUTPUT" -> "NO_VISIBLE_ANSWER"
            else -> null
        }
    }

    private fun chatFailureAdmitted(code: String?, rateLimited: Boolean, error: Throwable?, fields: Map<String, Any?>, invocationId: String?) {
        // A durable user choice is an ordinary paused workflow, not an error popup.
        if (code == "GITHUB_CHOICE_PENDING") return
        val input = IssueReportContext.fromFields("CHAT_FAILURE", fields)
        if (code == "REVIEW_INPUT_REQUIRED" &&
            input.stage == "review_comparison" &&
            input.dispatched == false &&
            input.recoveryAction == "SELECT_REVIEW_BASELINE" &&
            input.requiresReconciliation != true
        ) {
            // A prerequisite question is already delivered in the task. It is not a provider incident.
            return
        }
        val localRecoveryCode = IssueReportContext.localRecoveryCode(fields)
        val localRecovery = localRecoveryCode != null
        // Keep the existing public schema. The inventory observation and original
        // code digest distinguish missing definitions from an unbound executor.
        val blockedCatalog = code in setOf("REQUIRED_TOOL_EXECUTOR_UNAVAILABLE", "REQUIRED_TOOL_SCHEMA_UNAVAILABLE") &&
            fields["failure_origin"] in setOf("APPLICATION", JsonPrimitive("APPLICATION")) &&
            input.stage in setOf("tool_readiness", "tool_admission") &&
            input.dispatched == false &&
            input.remoteAcceptance !in setOf("YES", "UNKNOWN") &&
            input.requiresReconciliation != true &&
            !rateLimited &&
            !localRecovery
        val verificationReserveReached = code == "VERIFICATION_RESERVE_REACHED" &&
            input.stage == "acceptance_verification" &&
            input.dispatched != true &&
            input.requiresReconciliation != true &&
            input.remoteAcceptance !in setOf("YES", "UNKNOWN") &&
            !rateLimited
        val appendCompletionUnknown = code == "COMBINED_APPEND_REMOTE_COMPLETION_UNKNOWN" &&
            input.stage == "final_synthesis" &&
            input.requiresReconciliation == true &&
            input.retryable == false &&
            input.resumeAllowed == false &&
            input.recoveryAction == "REVIEW_SAVED_RECOVERY" &&
            fields["failure_origin"] in setOf("APPLICATION", JsonPrimitive("APPLICATION")) &&
            fields["request_replay_allowed"] in setOf(false, JsonPrimitive(false))
        val rejection = when (val category = fields["provider_rejection_category"]) {
            is String -> category
            is kotlinx.serialization.json.JsonPrimitive -> category.takeIf { it.isString }?.content
            else -> null
        }
        val routeChanged = code == "GATEWAY_EXCLUSIVE_ROUTE_CHANGED" &&
            !rateLimited &&
            input.httpStatus == null &&
            input.dispatched != true &&
            input.requiresReconciliation != true &&
            input.remoteAcceptance !in setOf("YES", "UNKNOWN")
        val specificCode = when {
            routeChanged -> "GATEWAY_CONVERSATION_READ_ONLY"
            appendCompletionUnknown -> "REMOTE_OUTCOME_UNKNOWN"
            blockedCatalog -> "REQUIRED_TOOL_CAPABILITY_UNAVAILABLE"
            verificationReserveReached || code == dev.chungjungsoo.gptmobile.data.github.GitHubAdaptiveSession.INCOMPLETE_CODE -> "GITHUB_TASK_INCOMPLETE"
            code == "BILLING_UNAVAILABLE" || rejection == "BILLING_UNAVAILABLE" && input.httpStatus in setOf(400, 402) -> "SOURCE_PAYMENT_REQUIRED"
            code == "OUTPUT_CONTINUATION_PENDING_TOOLS" && input.stage == "tool_reconciliation" && input.dispatched == false -> "RECONCILIATION_REQUIRED"
            code == "RATE_LIMIT" && input.provider != null -> "PROVIDER_RATE_LIMITED"
            code == "413" && input.httpStatus == 413 && input.provider != null -> "PROVIDER_PAYLOAD_ERROR"
            code == "FINAL_RESPONSE_REQUIRED" &&
                input.stage == "delivery" &&
                fields["reason_code"] in setOf("NO_VISIBLE_ANSWER", JsonPrimitive("NO_VISIBLE_ANSWER")) &&
                fields["failure_origin"] in setOf("APPLICATION", JsonPrimitive("APPLICATION")) -> "NO_VISIBLE_ANSWER"
            code == "TOOL_PROTOCOL_INVALID_FRAME" -> "TOOL_PROTOCOL_INVALID_FRAME"
            code == "GITHUB_REQUIRED_TOOL_CONTEXT_BUDGET" -> "GITHUB_TOOL_CONTEXT_BUDGET"
            code == "GITHUB_REVIEW_CAPACITY" -> "REVIEW_INPUT_REQUIRED"
            code in dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringPrerequisites.codes -> code
            code == "tool_use_failed" && input.provider != null -> "PROVIDER_PAYLOAD_ERROR"
            else -> IssueReportCodes.known(code)?.takeUnless { it == "CHAT_FAILED" }
        } ?: "SOURCE_UNAVAILABLE".takeIf { input.provider != null && input.httpStatus == 410 }
            ?: "GITHUB_TASK_INCOMPLETE".takeIf {
                code in setOf("GITHUB_EXTRACTION_OUTPUT_LIMIT", "GITHUB_EXTRACTION_INVALID_RESPONSE", "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED", "GITHUB_EXTRACTION_REPAIR_STATE_INVALID", "GITHUB_EXTRACTION_INPUT_LIMIT", "GITHUB_EXTRACTION_TIMEOUT", "GITHUB_EXTRACTION_UNAVAILABLE", "GITHUB_EXTRACTION_FAILED")
            }
        // A confirmed provider-side 403 is not a transient transport retry.
        // Keep the provider's observed rejection category and HTTP status, but
        // publish an actionable public issue code without response-body text.
        val observedPermissionDenial =
            !localRecovery &&
                specificCode == null &&
                input.provider != null &&
                input.stage in setOf("model_invocation", "provider_generation") &&
                input.httpStatus == 403 &&
                input.remoteAcceptance == "NO" &&
                input.requiresReconciliation != true &&
                rejection == "PERMISSION"
        val providerReceipt = input.diagnostics?.values
        // An upstream 503 can carry a cooldown without proving whether the
        // request was accepted. Keep the original dispatch and replay evidence.
        val generationFailure = input.provider != null &&
            input.requiresReconciliation != true &&
            providerReceipt?.get("provider_failure_domain") == JsonPrimitive("PROVIDER") &&
            providerReceipt["provider_failure_stage"] == JsonPrimitive("GENERATION")
        val upstreamOutage = generationFailure &&
            input.dispatched == true &&
            input.stage in setOf("model_invocation", "provider_generation", "response_stream") &&
            input.httpStatus in setOf(502, 503, 504) &&
            providerReceipt["provider_failure_code"] == JsonPrimitive("HTTP_ERROR")
        val unsentGeneration = generationFailure &&
            input.dispatched == false &&
            input.remoteAcceptance == "NO" &&
            input.httpStatus == null &&
            input.retryable == false &&
            providerReceipt["provider_failure_code"] == JsonPrimitive("UNCLASSIFIED_PROVIDER_FAILURE") &&
            providerReceipt["request_replay_allowed"] == JsonPrimitive(false)
        val rejectedProviderAttempt = !localRecovery &&
            specificCode == null &&
            input.provider != null &&
            input.dispatched == true &&
            input.remoteAcceptance == "NO" &&
            input.requiresReconciliation != true &&
            (
                input.stage in setOf("model_invocation", "provider_generation") ||
                    input.stage == "claim_extraction" &&
                    providerReceipt?.get("provider_failure_domain") == kotlinx.serialization.json.JsonPrimitive("PROVIDER") &&
                    providerReceipt["provider_failure_stage"] == kotlinx.serialization.json.JsonPrimitive("CLAIM_VERIFICATION") ||
                    providerReceipt?.get("provider_failure_domain") == kotlinx.serialization.json.JsonPrimitive("PROVIDER") &&
                    providerReceipt["provider_failure_stage"] in setOf(kotlinx.serialization.json.JsonPrimitive("GENERATION"), kotlinx.serialization.json.JsonPrimitive("CONTINUATION"))
                )
        val rejectedHttpCode = if (rejectedProviderAttempt) {
            when (input.httpStatus) {
                401 -> "AUTHENTICATION_FAILED"
                404 -> when (rejection) {
                    "MODEL_UNAVAILABLE" -> "SELECTED_MODEL_NOT_AVAILABLE"
                    "PERMISSION" -> "SOURCE_ACCESS_BLOCKED"
                    "NOT_FOUND", "UNAVAILABLE" -> "SOURCE_UNAVAILABLE"
                    else -> "SOURCE_HTTP_ERROR"
                }
                413 -> "PROVIDER_PAYLOAD_ERROR"
                400, 422 -> if (rejection in setOf("INVALID_REQUEST", "PAYLOAD_SIZE")) "PROVIDER_PAYLOAD_ERROR" else "SOURCE_HTTP_ERROR"
                else -> null
            }
        } else {
            null
        }
        val observedRateLimit = if (!localRecovery && specificCode == null && !rateLimited) {
            input.provider != null &&
                input.stage in setOf("model_invocation", "provider_generation") &&
                input.httpStatus == 429 &&
                input.remoteAcceptance == "NO" &&
                input.requiresReconciliation != true
        } else {
            false
        }
        // A rejected provider attempt may lack a resumable checkpoint. Retain its
        // observed cause without treating the report as authorization to retry.
        val agentCategory = if (!localRecovery && specificCode == null && !rateLimited) agentFailureCategory(code, input, fields) else null
        val publicCode = if (localRecovery) {
            requireNotNull(localRecoveryCode)
        } else {
            specificCode ?: when {
                observedPermissionDenial -> "SOURCE_ACCESS_BLOCKED"
                rejectedHttpCode != null -> rejectedHttpCode
                rateLimited || observedRateLimit -> "PROVIDER_RATE_LIMITED"
                upstreamOutage -> "SERVICE_UNAVAILABLE"
                unsentGeneration -> "PROVIDER_INVOCATION_FAILED"
                else -> agentCategory ?: "CHAT_FAILED"
            }
        }
        val diagnosticFields = if (routeChanged && publicCode == "GATEWAY_CONVERSATION_READ_ONLY") {
            fields + mapOf(
                "diagnostic_area" to "INCIDENT",
                "failure_origin" to "APPLICATION",
                "failed_stage" to "provider_admission",
                "original_error_code_hash" to IssueReportContext.identifierHash("chat-error-code", code),
                "retryable" to false,
                "recovery_action" to "RETRY_AFTER_CONFIGURATION_CHANGE"
            )
        } else if (appendCompletionUnknown) {
            fields + mapOf(
                "diagnostic_area" to "INCIDENT",
                "causal_failure_code" to code,
                "original_error_code_hash" to IssueReportContext.identifierHash("chat-error-code", code)
            )
        } else if (publicCode == agentCategory) {
            fields + ("original_error_code_hash" to IssueReportContext.identifierHash("chat-error-code", code))
        } else if (blockedCatalog) {
            fields + mapOf(
                "diagnostic_area" to "INCIDENT",
                "diagnostic_capture_mode" to "INCIDENT",
                "original_error_code_hash" to IssueReportContext.identifierHash("chat-error-code", code),
                "recovery_action" to (input.recoveryAction ?: "RETRY_AFTER_CONFIGURATION_CHANGE")
            )
        } else if (verificationReserveReached && publicCode == "GITHUB_TASK_INCOMPLETE") {
            fields + ("reason_code" to "VERIFICATION_RESERVE_REACHED")
        } else if (code == "GITHUB_REVIEW_CAPACITY" && publicCode == "REVIEW_INPUT_REQUIRED") {
            // Retain the owned review cause without publishing arbitrary provider
            // text or inferring whether its request reached the model.
            fields + mapOf(
                "diagnostic_area" to "INCIDENT",
                "diagnostic_capture_mode" to "INCIDENT",
                "original_error_code_hash" to IssueReportContext.identifierHash("chat-error-code", code)
            )
        } else if (publicCode == "GITHUB_TASK_INCOMPLETE" && code == dev.chungjungsoo.gptmobile.data.github.GitHubAdaptiveSession.INCOMPLETE_CODE) {
            fields + ("original_error_code_hash" to IssueReportContext.identifierHash("chat-error-code", code))
        } else if (publicCode in dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringPrerequisites.codes) {
            fields + mapOf(
                "diagnostic_area" to "GATEWAY",
                "gateway_admission_ready" to false,
                "gateway_preflight_reason" to publicCode,
                "gateway_preflight_blocker_count" to fields["prerequisite_blocker_count"],
                "gateway_validation_policy_state" to fields["validation_policy_state"],
                "gateway_http_status" to input.httpStatus,
                "gateway_failure_phase" to input.stage.takeIf { it in setOf("provider_admission", "connection_preflight") }
            )
        } else if (publicCode == "TOOL_PROTOCOL_INVALID_FRAME") {
            fields + mapOf(
                "diagnostic_area" to "PROVIDER",
                "failed_stage" to (input.stage ?: "provider_generation"),
                "provider_failure_stage" to "GENERATION",
                "provider_failure_code" to publicCode
            )
        } else if (publicCode == PrivacyFinalRequestFailureEvidence.CODE) {
            val outcome = PrivacyFinalRequestFailureEvidence.observedOutcome(code, fields)
            (fields - PrivacyFinalRequestFailureEvidence.fields - PrivacyFinalRequestFailureEvidence.identityFields - "failure_origin") + mapOf(
                "diagnostic_area" to "PROVIDER",
                "diagnostic_capture_mode" to "INCIDENT",
                "provider_failure_code" to publicCode
            ) + if (outcome != null) {
                mapOf(
                    PrivacyFinalRequestFailureEvidence.FIELD to outcome,
                    "provider_failure_stage" to "ADMISSION",
                    "provider_failure_domain" to "APPLICATION_VERIFICATION",
                    "failure_origin" to "APPLICATION"
                )
            } else {
                emptyMap()
            }
        } else if (publicCode == PrivacyFailureEvidence.CODE) {
            fields + mapOf(
                "diagnostic_area" to "PROVIDER",
                "diagnostic_capture_mode" to "INCIDENT",
                "provider_failure_code" to publicCode,
                "failure_origin" to "APPLICATION"
            ) + when (input.stage) {
                "provider_admission" -> mapOf("provider_failure_stage" to "ADMISSION")
                "provider_generation" -> mapOf("provider_failure_stage" to "GENERATION")
                else -> emptyMap()
            }
        } else if (publicCode in setOf("GITHUB_TOOL_CONTEXT_BUDGET", "GITHUB_PROFILE_LOCKED", "GITHUB_COOLDOWN_ACTIVE")) {
            fields + mapOf(
                "diagnostic_area" to "PROVIDER",
                "diagnostic_capture_mode" to "INCIDENT",
                "provider_failure_stage" to "ADMISSION",
                "provider_failure_code" to publicCode,
                "failure_origin" to "APPLICATION"
            )
        } else if (publicCode == "CHAT_FAILED" && "diagnostic_area" !in fields) {
            // This is a typed source observation, not proof of dispatch or HTTP
            // acceptance. Avoid presenting a code-less provider error as an
            // unexplained application exception.
            val codeAbsent = fields["provider_error_code_state"] in setOf("ABSENT", kotlinx.serialization.json.JsonPrimitive("ABSENT"))
            val sourceObserved = fields["provider_error_origin"] in setOf("OPENAI_COMPAT_STREAM_ERROR_VALUE", kotlinx.serialization.json.JsonPrimitive("OPENAI_COMPAT_STREAM_ERROR_VALUE"))
            fields + mapOf(
                "failure_origin" to (if (codeAbsent && sourceObserved) "PROVIDER" else fields["failure_origin"]),
                "diagnostic_area" to "INCIDENT",
                "diagnostic_capture_mode" to "INCIDENT",
                "chat_failure_code_state" to when {
                    code.isNullOrBlank() -> "ABSENT"
                    IssueReportCodes.known(code) != null -> "KNOWN"
                    else -> "UNRECOGNIZED"
                },
                "original_error_code_hash" to IssueReportContext.identifierHash("chat-error-code", code),
                "run_id_hash" to input.runIdHash,
                "invocation_id_hash" to (IssueReportContext.identifierHash("invocation", invocationId) ?: input.invocationIdHash)
            )
        } else {
            fields
        }
        val recoveryFields = if (observedPermissionDenial || rejectedHttpCode == "AUTHENTICATION_FAILED") {
            diagnosticFields + mapOf(
                "retryable" to false,
                "recovery_action" to "RETRY_AFTER_CONFIGURATION_CHANGE"
            )
        } else {
            diagnosticFields
        }
        failure(ReportFeature.CHAT, publicCode, error, recoveryFields + listOfNotNull(invocationId?.let { "invocation_id" to it }).toMap(), "CHAT_FAILURE")
    }

    /** Called by the existing uncaught exception handler before it delegates to Android. */
    fun crash(error: Throwable, episodeId: String? = null) {
        if (fatalDiagnosticInput(error)) return
        captureIssueReport { crashAdmitted(error, episodeId) }
    }

    private fun fatalDiagnosticInput(error: Throwable?): Boolean {
        if (error == null || !DiagnosticFatalFailureHandler.isFatal(error)) return false
        IntelligenceMemoryPressure.enterDiagnosticEmergency()
        return true
    }

    private fun crashAdmitted(error: Throwable, episodeId: String?) {
        if (!LocalDiagnosticsPolicy.enabled || isPrivate) return
        val crashEvidence = buildMap<String, Any?> {
            putAll(appDiagnosticFields("JVM_CRASH"))
            FrameTimingRecorder.activeReportSurface()?.let { put("crash_surface", it) }
            val frames = error.stackTrace.take(48)
            if (frames.any { it.className == "android.view.ThreadedRenderer" || it.className == "android.view.View" && it.methodName == "draw" }) {
                put("crash_boundary", "ANDROID_VIEW_DRAW")
            }
        }
        val evidence = IssueReportContext.fromFields("EXCEPTION", crashEvidence)
        evidence.diagnostics?.let(ReportDiagnosticSnapshots::retain)
        val report = IssueReport.debug(ReportFeature.APP, "JVM_CRASH", recentEvents(), error, evidence)
        persist(
            report.copy(reportId = episodeId?.takeIf { it.matches(Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")) } ?: report.reportId),
            JvmCrashCausalEvidence.capture(error, Process.myPid(), diagnosticProcessSessionId, System.currentTimeMillis())
        )
    }

    private fun appDiagnosticFields(code: String): Map<String, Any?> = mapOf(
        "diagnostic_area" to "APP",
        "original_error_code_hash" to IssueReportContext.identifierHash("error_code", code),
        "app_exit_kind" to code.takeIf { it in setOf("JVM_CRASH", "NATIVE_CRASH", "APP_NOT_RESPONDING", "STARTUP_FAILED") }
    )

    /** Called on IO as soon as the persisted Debug Mode value is available. */
    fun debugPreferenceChanged(enabled: Boolean) {
        val owner = context ?: return
        val current = processState ?: owner.getSharedPreferences("issue_report_process", Context.MODE_PRIVATE).also { saved ->
            if (enabled) {
                restoreFiles().forEach { report -> synchronized(lock) { addPending(report) } }
                runCatching { recoverProcessExit(owner, saved) }
            }
            processState = saved
        }
        if (!enabled) {
            AppLogRecorder.clearCausalCrashEnvelopes()
            synchronized(lock) {
                mutablePending.value = emptyList()
                pendingPrechecks.clear()
                pendingProviderOccurrences.clear()
                clearDiagnosticSnapshots()
                if (!AppLogRecorder.enabled.value) clearRecent()
            }
            crashDirectory()?.listFiles()?.forEach { it.delete() }
        }
        val previousStart = current.getLong("debugSince", 0L)
        val since = if (enabled && current.getInt("pid", -1) == Process.myPid() && previousStart > 0) previousStart else System.currentTimeMillis()
        current.edit().putInt("pid", Process.myPid()).putLong("debugSince", if (enabled) since else 0L)
            .putBoolean("private", mutablePrivate.value).putString("processSession", diagnosticProcessSessionId).apply()
    }

    suspend fun dismiss(reportId: String) {
        // Retain approved causal evidence before removing its crash spool, including explicit dismissal.
        pending.value.firstOrNull { it.reportId == reportId }?.let { report ->
            try {
                retainCorrelation(report)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { /* Dismissal remains available if diagnostics cannot be retained. */ }
        }
        synchronized(lock) {
            mutablePending.value = mutablePending.value.filterNot { it.reportId == reportId }
            pendingPrechecks.remove(reportId)
            pendingProviderOccurrences.remove(reportId)
        }
        withContext(Dispatchers.IO) { crashFile(reportId)?.delete() }
    }

    suspend fun dismissExact(report: IssueReport) {
        try {
            retainCorrelation(report)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { /* Dismissal remains available if diagnostics cannot be retained. */ }
        // A frozen approval must not discard a later grouped revision under the same ID.
        val removed = synchronized(lock) {
            if (mutablePending.value.none { it == report }) return@synchronized false
            mutablePending.value = mutablePending.value.filterNot { it == report }
            pendingPrechecks.remove(report.reportId)
            pendingProviderOccurrences.remove(report.reportId)
            true
        }
        if (removed) withContext(Dispatchers.IO) { crashFile(report.reportId)?.delete() }
    }

    private fun addEvent(level: Char, feature: ReportFeature, code: String? = null) {
        val line = "$level ${feature.name.lowercase()}" + (code?.let { " $it" } ?: "")
        val now = System.nanoTime() / 1_000_000L
        while (events.firstOrNull()?.let { it.timeMillis < now - RECENT_MILLIS } == true) events.removeFirst()
        if (events.size == IssueReport.EVENT_LIMIT) {
            // Keep recent activity and one instance of each recent coded warning or error.
            // A busy tool batch otherwise evicts the entire failure history with info events.
            val retained = events.indices.reversed().asSequence()
                .filter { events[it].codedWarning }
                .distinctBy { events[it].line }
                .take(IssueReport.EVENT_LIMIT / 2)
                .toSet()
            events.removeAt(events.indices.first { it !in retained })
        }
        events.addLast(RecentEvent(now, line, code != null && level in "WEF"))
    }

    private fun mergePrecheck(evidence: IssueReportContext, code: String, identity: ToolReportDiagnostics.PrecheckIdentity?): Boolean {
        val run = evidence.runIdHash ?: return false
        val fields = evidence.diagnostics?.values ?: return false
        val catalog = fields["catalog_revision_hash"]
        val missingTool = fields["missing_tool_hash"]
        val catalogMiss = catalog != null &&
            missingTool != null &&
            fields["catalog_rejection_count"] == JsonPrimitive(1) &&
            fields["tool_reason_code"] == JsonPrimitive("UNKNOWN_TOOL")
        if (identity == null && !catalogMiss) return false
        val queued = mutablePending.value
        val index = queued.indexOfFirst {
            val previousContext = it.context ?: return@indexOfFirst false
            val earlier = previousContext.diagnostics?.values.orEmpty()
            it.errorCode == code &&
                previousContext.runIdHash == run &&
                pendingPrechecks[it.reportId]?.identity == identity &&
                earlier["catalog_revision_hash"] == catalog &&
                earlier["missing_tool_hash"] == missingTool &&
                previousContext.operation == evidence.operation &&
                previousContext.checkpointBindingHash == evidence.checkpointBindingHash &&
                previousContext.recoveryAction == evidence.recoveryAction &&
                listOf("tool_name_hash", "tool_reason_code", "tool_action_hash", "tool_schema_hash", "argument_shape_hash", "round_catalog_discovery_available", "mcp_connection_hash").all { name -> earlier[name] == fields[name] }
        }
        if (index < 0) return false
        val first = queued[index]
        val context = first.context ?: return false
        val diagnostic = context.diagnostics ?: return false
        val call = evidence.callIdHash ?: return false
        val countField = if (catalogMiss) "catalog_rejection_count" else "precheck_rejection_count"
        val sampleField = if (catalogMiss) "catalog_rejected_call_hashes" else "precheck_call_hashes"
        val previous = (diagnostic.values[countField] as? JsonPrimitive)?.content?.toIntOrNull() ?: 1
        val samples = (diagnostic.values[sampleField] as? JsonArray).orEmpty()
        val seen = pendingPrechecks[first.reportId]?.calls
        if (call == context.callIdHash || call in seen.orEmpty() || JsonPrimitive(call) in samples) return true
        if (seen != null && seen.size >= 1024) return false
        val prior = (listOfNotNull(context.callIdHash?.let(::JsonPrimitive)) + samples).distinct()
        val latest = diagnostic.values.toMutableMap()
        latest[countField] = JsonPrimitive((previous + 1).coerceAtMost(100_000))
        latest["precheck_span_ms"] = JsonPrimitive((evidence.occurredAtMillis - context.occurredAtMillis).coerceIn(0, 86_400_000))
        for (field in listOf("argument_repair_attempt", "argument_repair_exhausted")) fields[field]?.let { latest[field] = it }
        // Keep the first and latest call joinable even when the diagnostic capsule is near its byte ceiling.
        val updatedDiagnostic = (minOf(prior.size, 7) downTo 1).firstNotNullOfOrNull { kept ->
            diagnostic.copy(values = latest + (sampleField to JsonArray(prior.take(kept) + JsonPrimitive(call)))).validated()
        } ?: return false
        seen?.add(call)
        val updated = first.copy(reportId = UUID.randomUUID().toString(), context = context.copy(diagnostics = updatedDiagnostic))
        pendingPrechecks.remove(first.reportId)?.let { pendingPrechecks[updated.reportId] = it }
        mutablePending.value = queued.toMutableList().also { it[index] = updated }
        ReportDiagnosticSnapshots.retain(updatedDiagnostic)
        pendingCorrelations.trySend(updated)
        return true
    }

    private fun addPending(report: IssueReport, precheck: ToolReportDiagnostics.PrecheckIdentity? = null) {
        val occurrence = ProviderQuotaIncidentGrouping.occurrence(report)
        if (occurrence != null) {
            val queued = mutablePending.value
            for ((index, first) in queued.withIndex()) {
                val seen = pendingProviderOccurrences[first.reportId] ?: continue
                val updated = ProviderQuotaIncidentGrouping.merge(first, report, seen) ?: continue
                seen.add(occurrence)
                if (updated.reportId != first.reportId) {
                    pendingProviderOccurrences.remove(first.reportId)
                    pendingProviderOccurrences[updated.reportId] = seen
                }
                mutablePending.value = queued.toMutableList().also { it[index] = updated }
                updated.context?.diagnostics?.let(ReportDiagnosticSnapshots::retain)
                pendingCorrelations.trySend(updated)
                return
            }
        }
        if (mutablePending.value.size < PENDING_LIMIT && mutablePending.value.none { it.reportId == report.reportId }) {
            val call = report.context?.callIdHash
            if (precheck != null && call != null) pendingPrechecks[report.reportId] = PendingPrecheck(precheck, mutableSetOf(call))
            if (occurrence != null && report.errorCode == "SOURCE_PAYMENT_REQUIRED") pendingProviderOccurrences[report.reportId] = linkedSetOf(occurrence)
            mutablePending.value = (mutablePending.value + report).take(PENDING_LIMIT)
            // The queue is bounded; Send/export also retain every still-pending report synchronously.
            pendingCorrelations.trySend(report)
        }
    }

    private fun crashDirectory() = context?.let { File(it.noBackupFilesDir, "pending_issue_crashes") }
    private fun crashFile(id: String) = crashDirectory()?.let { AtomicFile(File(it, "$id.json")) }

    private fun persist(report: IssueReport, causal: JsonObject? = null) {
        val file = crashFile(report.reportId) ?: return
        val base = IssueReport.json.encodeToJsonElement(IssueReport.serializer(), report) as JsonObject
        val admitted = JvmCrashCausalEvidence.validate(causal)
        val extended = admitted?.let { JsonObject(base + ("localCrashEvidence" to it)) }
        // Preserve the existing crash-spool limit. Local enrichment never expands a public report payload.
        val payload = extended?.takeIf { it.toString().encodeToByteArray().size <= 8192 } ?: base
        val bytes = payload.toString().encodeToByteArray()
        check(bytes.size <= 8192) { "Crash report exceeds its bounded spool." }
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    private fun crashCausalEvidence(report: IssueReport): JsonObject? {
        if (isPrivate || report.errorCode != "JVM_CRASH") return null
        return runCatching {
            val file = crashFile(report.reportId) ?: return@runCatching null
            file.openRead().use { input ->
                if (input.available() > 8192) return@use null
                val envelope = IssueReport.json.parseToJsonElement(input.bufferedReader().readText()) as? JsonObject ?: return@use null
                val stored = IssueReport.json.decodeFromJsonElement(IssueReport.serializer(), envelope)
                if (stored != report) return@use null
                JvmCrashCausalEvidence.validate(envelope["localCrashEvidence"] as? JsonObject)
            }
        }.getOrNull()
    }

    private fun restoreFiles(): List<IssueReport> {
        val files = crashDirectory()?.listFiles().orEmpty().filter { it.extension == "json" }.sortedByDescending { it.lastModified() }
        files.drop(8).forEach { AtomicFile(it).delete() }
        return files.take(8).mapNotNull { file ->
            runCatching {
                AtomicFile(file).openRead().use { input ->
                    if (input.available() > 8192) return@use null
                    IssueReport.json.decodeFromString(IssueReport.serializer(), input.bufferedReader().readText())
                }
            }.getOrNull()?.takeIf { it.reportId == file.nameWithoutExtension && it.source == "debug" }
        }
    }

    private fun recoverProcessExit(owner: Context, saved: SharedPreferences) {
        val oldPid = saved.getInt("pid", -1)
        val since = saved.getLong("debugSince", 0L)
        if (oldPid <= 0 || oldPid == Process.myPid() || since <= 0 || saved.getBoolean("private", false)) return
        val manager = owner.getSystemService(ActivityManager::class.java) ?: return
        val exit = manager.getHistoricalProcessExitReasons(owner.packageName, oldPid, 4).firstOrNull {
            it.pid == oldPid && it.timestamp >= since && it.processName == owner.packageName
        } ?: return
        if (exit.reason == ApplicationExitInfo.REASON_CRASH) {
            // A PID alone can be reused. Join only the saved process session and a bounded crash window.
            val session = saved.getString("processSession", null)
            restoreFiles().filter { it.errorCode == "JVM_CRASH" }.forEach { report ->
                JvmCrashCausalEvidence.joinExit(crashCausalEvidence(report), oldPid, session, exit.timestamp)?.let { joined -> persist(report, joined) }
            }
            return
        }
        val code = when (exit.reason) {
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE_CRASH"
            ApplicationExitInfo.REASON_ANR -> "APP_NOT_RESPONDING"
            else -> return
        }
        val trace = if (code == "NATIVE_CRASH") {
            try {
                nativeCrashTraceEvidence(exit.traceInputStream, expectedProcessId = exit.pid)
            } catch (_: Exception) {
                NativeCrashTraceEvidence("unavailable", "trace_access_failed")
            }
        } else {
            null
        }
        val traceFields = if (code == "APP_NOT_RESPONDING") {
            try {
                anrExitFields(exit.traceInputStream, exit.pid)
            } catch (_: Exception) {
                mapOf("anr_trace_state" to "UNAVAILABLE")
            }
        } else {
            trace?.reportFields().orEmpty()
        }
        val evidence = IssueReportContext.fromFields("PROCESS_EXIT", appDiagnosticFields(code) + traceFields, occurredAtMillis = exit.timestamp)
        evidence.diagnostics?.let(ReportDiagnosticSnapshots::retain)
        val report = IssueReport.debug(ReportFeature.APP, code, emptyList(), context = evidence)
        persist(report)
        synchronized(lock) { addPending(report) }
    }
}
