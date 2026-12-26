package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.github.GatewayInputRejectionDetails
import dev.chungjungsoo.gptmobile.data.github.GitHubTaskLifecycle
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Small same-run projections; a large acceptance checklist is not needed to explain a failure. */
internal data class DiagnosticFailureEvidence(val recordId: String, val source: String, val payload: JsonObject)

private val terminalRecoveryCodePattern = Regex("^(?:An unexpected error occurred: )?(PROVIDER_WAIT_CHECKPOINT_CHANGED|RESEARCH_RECOVERY_ACTION_CHANGED|LOCAL_MEMORY_RESUME_BLOCKED)(?=$|[:;])")

/** Only the structured failure of the run-owned assistant message is eligible. */
internal fun diagnosticMessageFailureEvidence(messageId: Long, timeline: JsonElement): DiagnosticFailureEvidence? {
    val failure = (timeline as? JsonArray).orEmpty().asReversed().firstNotNullOfOrNull { item ->
        val notice = item as? JsonObject ?: return@firstNotNullOfOrNull null
        (notice["profileFailure"] as? JsonObject)?.takeIf {
            notice["type"] == JsonPrimitive("NOTICE") && notice["modelAuthored"] != JsonPrimitive(true)
        }
    } ?: return null
    fun text(key: String, pattern: Regex): String? = (failure[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { pattern.matches(it) }
    val category = text("category", Regex("[A-Z][A-Z0-9_]{2,95}")) ?: return null
    val payload = buildJsonObject {
        put("failure_code", category)
        text("phase", Regex("[a-z][a-z0-9_]{1,63}"))?.let { put("failed_stage", it) }
        text("invocationId", Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}"))?.let { put("invocation_id", it) }
        for ((stored, projected) in listOf("dispatched" to "dispatched", "httpRequestDispatched" to "http_request_dispatched", "upstreamInferenceDispatched" to "upstream_inference_dispatched", "retryAllowed" to "retryable", "requestReplayAllowed" to "request_replay_allowed", "generationCompleted" to "generation_completed")) {
            (failure[stored] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull?.let { put(projected, it) }
        }
        text("remoteAcceptance", Regex("YES|NO|UNKNOWN"))?.let { put("remote_acceptance", it) }
        text("dispatchState", Regex("NOT_DISPATCHED|PRECHECK_REJECTED|DISPATCHED|FAILED|COMPLETED|UNKNOWN"))?.let { put("dispatch_state", it) }
        text("dispatchScope", Regex("HTTP_REQUEST|UPSTREAM_INFERENCE"))?.let { put("dispatch_scope", it) }
        val recovery = (failure["recoveryActions"] as? JsonArray)?.singleOrNull() as? JsonPrimitive
        recovery?.takeIf { it.isString && it.content.matches(Regex("[A-Z][A-Z0-9_]{2,95}")) }?.let { put("recovery_action", it) }
        if (category == "ENGINEERING_STATE_OR_INPUT_CHANGED") {
            GatewayInputRejectionDetails.retained(failure["engineeringRejection"] as? JsonObject)?.let { details ->
                details["reasonCode"]?.let { put("reason_code", it) }
                details["invalid_fields"]?.let { put("invalid_fields", it) }
            }
        }
        val typedDetails = buildJsonObject {
            listOf("outputProgress", "persistenceFailure", "providerFailure", "recoveryDetails", "toolReconciliation").forEach { key ->
                (failure[key] as? JsonObject)?.forEach { (field, value) -> put(field, value) }
            }
        }
        ExecutionCompletionDiagnostics.compact(category, typedDetails).forEach { (key, value) -> put(key, value) }
        if (category in setOf("WORKSPACE_EVIDENCE_CONFLICT", "OUTPUT_CONTINUATION_NO_PROGRESS")) put("task_outcome", "BLOCKED")
        dev.chungjungsoo.gptmobile.data.agent.ProviderRecoveryFailure.retainedDetails(failure["recoveryDetails"] as? JsonObject)?.let { details ->
            dev.chungjungsoo.gptmobile.data.agent.ProviderRecoveryFailure.retainedInterruptions(details)?.forEach { (key, value) -> put(key, value) }
            // A saved cause chain alone cannot turn the current continuation
            // failure into a lifecycle refusal or replace its terminal verdict.
            val recoveryCode = (details["recovery_code"] as? JsonPrimitive)?.contentOrNull
            if (recoveryCode !in dev.chungjungsoo.gptmobile.data.agent.ProviderRecoveryFailure.CODES) return@let
            put(
                "latest_recovery_failure",
                JsonObject(
                    details + buildJsonObject {
                        put("code", category)
                        put("failed_stage", "lifecycle")
                        put("task_outcome", "BLOCKED")
                        for ((stored, projected) in listOf("dispatched" to "dispatched", "httpRequestDispatched" to "http_request_dispatched", "upstreamInferenceDispatched" to "upstream_inference_dispatched", "dispatchScope" to "dispatch_scope", "retryAllowed" to "retryable", "requestReplayAllowed" to "request_replay_allowed", "remoteAcceptance" to "remote_acceptance", "dispatchState" to "dispatch_state")) failure[stored]?.let { put(projected, it) }
                    }
                )
            )
        }
    }
    return DiagnosticFailureEvidence("messages_v2:$messageId:profileFailure", "MESSAGE_PROFILE_FAILURE", payload)
}

internal fun unresolvedGitHubReviewFailure(payload: JsonObject): Boolean =
    payload["state"] in setOf(JsonPrimitive("BLOCKED"), JsonPrimitive("PENDING")) &&
        payload["review_state"] in setOf(JsonPrimitive("FAILED"), JsonPrimitive("INDETERMINATE")) &&
        payload["delivery_state"] == JsonPrimitive("WITHHELD") &&
        (payload["failure_code"] as? JsonPrimitive)?.contentOrNull?.isNotBlank() == true

internal fun diagnosticFailureSummary(
    runId: String?,
    runStatus: String?,
    terminalError: String?,
    appVersion: String,
    appBuild: Int,
    appCommit: String,
    evidence: List<DiagnosticFailureEvidence>,
    limitations: List<JsonObject> = emptyList(),
    capturedAtMillis: Long = System.currentTimeMillis()
): JsonObject {
    // These application-owned guards stop a local resume, after the provider
    // interruption has already been checkpointed. That older HTTP failure must
    // not become the current verdict or lend its invocation to the failed resume.
    val legacyTerminalRecoveryCode = if (runStatus in setOf("FAILED", "PARTIAL", "BLOCKED", "INTERRUPTED")) {
        terminalRecoveryCodePattern.find(terminalError.orEmpty().trim())?.groupValues?.get(1)
    } else {
        null
    }
    val verification = evidence.firstOrNull { it.source == "VERIFICATION_CURRENT" } ?: evidence.firstOrNull { it.source == "VERIFICATION_EVENT" }
    val memoryWait = evidence.firstOrNull { it.source == "LOCAL_MEMORY_WAIT" && runStatus == "WAITING_MEMORY" }
    val memoryRecovery = evidence.firstOrNull { it.source == "LOCAL_MEMORY_RECOVERY" && runStatus == "BLOCKED" }
    val memoryObservation = memoryWait ?: memoryRecovery
    val reviewResolved = runStatus == "COMPLETED" || memoryObservation == null && legacyTerminalRecoveryCode != "LOCAL_MEMORY_RESUME_BLOCKED" && verification?.payload?.get("completion_verified") == JsonPrimitive(true)
    val recovery = evidence.takeUnless { reviewResolved || memoryObservation != null }.orEmpty().mapNotNull { item ->
        (item.payload["latest_recovery_failure"] as? JsonObject)?.takeIf { it["failure_origin"] == JsonPrimitive("local_recovery") }
            ?.let { DiagnosticFailureEvidence(item.recordId, "RECOVERY_CHECKPOINT", it) }
    }
    val terminalRecoveryCode = legacyTerminalRecoveryCode.takeIf { recovery.isEmpty() && memoryObservation == null && !reviewResolved }
    val retained = (recovery + evidence).filter {
        if (reviewResolved && it.payload["latest_recovery_failure"] != null) return@filter false
        when (it.source) {
            "REVIEW_CHECKPOINT" -> !reviewResolved && unresolvedGitHubReviewFailure(it.payload)
            "MESSAGE_PROFILE_FAILURE" -> !reviewResolved
            else -> true
        }
    }
        .sortedBy {
            when (it.source) {
                "LOCAL_MEMORY_WAIT", "LOCAL_MEMORY_RECOVERY" -> 0
                "RECOVERY_CHECKPOINT" -> 1
                "REVIEW_CHECKPOINT" -> 2
                else -> 3
            }
        }
    // Review failure owns its causal invocation. Missing reviewer evidence cannot
    // be filled with the ID/stage/recovery of a successful earlier generation.
    val causalCandidates = listOfNotNull(memoryObservation).ifEmpty { retained.filter { it.source == "RECOVERY_CHECKPOINT" }.ifEmpty { if (terminalRecoveryCode != null) emptyList() else retained.filter { it.source == "REVIEW_CHECKPOINT" }.ifEmpty { retained } } }
    fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
    data class Value(val value: String, val source: String, val recordId: String? = null)
    fun readFrom(items: List<DiagnosticFailureEvidence>, vararg keys: String): Value? {
        for (item in items) {
            val objects = listOfNotNull(
                item.payload["verification_failure"] as? JsonObject,
                item.payload["failure_details"] as? JsonObject,
                item.payload["failure_outcome"] as? JsonObject,
                item.payload,
                item.payload["acceptance_ledger"] as? JsonObject
            )
            for (key in keys) {
                for (value in objects) {
                    value.text(key)?.let { return Value(it, item.source, item.recordId) }
                }
            }
        }
        return null
    }
    fun read(vararg keys: String): Value? = readFrom(retained, *keys)
    val sources = linkedMapOf<String, JsonElement>()
    fun record(key: String, value: Value?): JsonElement {
        if (value != null) sources[key] = JsonPrimitive(value.source)
        return value?.value?.let(::JsonPrimitive) ?: JsonNull
    }
    val terminalCode = Regex("\\bcode=([A-Za-z][A-Za-z0-9_]{2,95})\\b").find(terminalError.orEmpty())?.groupValues?.get(1)
        ?: Regex("\\b(?:GITHUB_[A-Z0-9_]+|GATEWAY_[A-Z0-9_]+|LOCAL_MEMORY_RESUME_BLOCKED|CLIENT_TOOL_RESULTS_REQUIRED|CONVERSATION_CONFLICT|EXECUTION_SELECTION_INVALID|WAITING_FOR_APPROVAL|PARTIAL_EVIDENCE)\\b").find(terminalError.orEmpty())?.value
    val retainedFailure = read("code", "verification_failure", "failure_code", "stop_code")
        ?: retained.firstNotNullOfOrNull { item -> (item.payload["stop_reason"] as? JsonObject)?.text("code")?.let { Value(it, item.source, item.recordId) } }
        ?: terminalCode?.let { Value(it, "TERMINAL_ERROR") }
    val failure = terminalRecoveryCode?.let { Value(it, "TERMINAL_ERROR") } ?: retainedFailure
    val outputLimit = verification?.takeIf {
        !reviewResolved && runStatus == "BLOCKED" && failure?.value == OutputContinuationDiagnosis.FAILURE && it.recordId == failure.recordId
    }?.let { current ->
        OutputContinuationDiagnosis.project(current.payload)?.let { current.copy(payload = it) }
    }
    val causal = if (outputLimit != null) {
        // An exhausted final synthesis is a local decision. The last provider
        // checkpoint may describe a different attempt, even within this run.
        listOf(outputLimit)
    } else {
        // An older allocation refusal must not lend its stage or wait action to a
        // different current failure, even when both observations belong to this run.
        causalCandidates.filter { item ->
            item.recordId == failure?.recordId ||
                listOfNotNull(item.payload["verification_failure"] as? JsonObject, item.payload["failure_details"] as? JsonObject, item.payload)
                    .none { it["failure_origin"] == JsonPrimitive("LOCAL_RESOURCE") }
        }
    }
    val retainedTaskState = read("task_state")
    val terminalRunState = runStatus?.takeIf { it in AgentRunStatus.terminal }
    val staleTaskProgress = terminalRunState != null &&
        retainedTaskState?.value in setOf(
            GitHubTaskLifecycle.State.PLANNED.name,
            GitHubTaskLifecycle.State.RUNNING.name
        )
    val taskState = when {
        terminalRecoveryCode != null || recovery.isNotEmpty() -> Value(runStatus ?: "BLOCKED", "AGENT_RUN")
        staleTaskProgress -> Value(requireNotNull(terminalRunState), "AGENT_RUN")
        else -> retainedTaskState
    }
    val taskOutcome = read("task_outcome")
    val approvalState = read("approval_state")
    val stopCode = when {
        terminalRecoveryCode != null -> failure
        outputLimit != null -> Value(OutputContinuationDiagnosis.STOP, outputLimit.source)
        else -> read("stop_code") ?: failure
    }
    val failedStage = terminalRecoveryCode?.let { Value(if (it == "LOCAL_MEMORY_RESUME_BLOCKED") "memory_recovery" else "lifecycle", "FAILURE_CODE_POLICY") } ?: readFrom(causal, "failed_stage")
        ?: outputLimit?.let { Value(OutputContinuationDiagnosis.STAGE, "FAILURE_CODE_POLICY") }
        ?: readFrom(causal, "phase")?.takeIf { it.value.matches(Regex("[a-z][a-z0-9_]{1,63}")) }
        ?: Regex(";\\s*([a-z][a-z0-9_]{2,63})\\)").find(terminalError.orEmpty())?.groupValues?.get(1)?.let { Value(it, "TERMINAL_ERROR") }
    val recoveryAction = readFrom(causal, "recovery_action", "next_action") ?: when (failure?.value) {
        "PROVIDER_WAIT_CHECKPOINT_CHANGED", "RESEARCH_RECOVERY_ACTION_CHANGED", "LOCAL_MEMORY_RESUME_BLOCKED" -> "REVIEW_SAVED_RECOVERY"
        "conversation_conflict", "CONVERSATION_CONFLICT" -> "RECONCILE_ACTIVE_GATEWAY_JOB"
        "tool_results_required", "GATEWAY_TOOL_RESULTS_REQUIRED", "CLIENT_TOOL_RESULTS_REQUIRED" -> "RESUME_WITH_RETAINED_TOOL_RESULTS"
        OutputContinuationDiagnosis.FAILURE -> OutputContinuationDiagnosis.ACTION.takeIf { outputLimit != null }
        "EXECUTION_SELECTION_INVALID" -> "REFRESH_SELECTED_PROFILE_AND_GATEWAY_READINESS"
        else -> null
    }?.let { Value(it, "FAILURE_CODE_POLICY") }
    val failed = retained.firstNotNullOfOrNull { item ->
        val acceptance = item.payload["acceptance_ledger"] as? JsonObject
        val requirements = listOf(
            acceptance?.get("requirements"),
            item.payload["remaining_requirements"],
            item.payload["requirements"],
            item.payload["acceptance_criteria"]
        ).asSequence().flatMap { (it as? JsonArray).orEmpty().asSequence() }.filterIsInstance<JsonObject>()
        requirements.firstOrNull { requirement ->
            val state = requirement.text("acceptance_state") ?: requirement.text("state") ?: requirement.text("status")
            state != null && state !in setOf("PASS", "VERIFIED", "COMPLETED", "NOT_APPLICABLE", "OUT_OF_SCOPE")
        }?.let { it to item.source }
    }
    val receiptIds = failed?.first?.let { criterion ->
        listOf("receipt_ids", "missing_evidence_ids", "evidence_receipt_ids", "receipt_id").asSequence().flatMap { key ->
            when (val value = criterion[key]) {
                is JsonArray -> value.asSequence().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                is JsonPrimitive -> listOfNotNull(value.contentOrNull).asSequence()
                else -> emptySequence()
            }
        }.distinct().take(12).toList()
    }.orEmpty()
    val testedSha = listOf("tested_sha")
        .firstNotNullOfOrNull { key -> read(key)?.takeIf { it.value.matches(Regex("(?i)[a-f0-9]{40}")) } }
    val observedSha = listOf("head_sha", "expected_head_sha", "source_head_sha", "commit_sha")
        .firstNotNullOfOrNull { key -> read(key)?.takeIf { it.value.matches(Regex("(?i)[a-f0-9]{40}")) } }
    val verdict = when {
        memoryWait != null -> "WAITING_MEMORY"
        memoryRecovery != null -> failure?.value ?: "LOCAL_MEMORY_RESUME_BLOCKED"
        terminalRecoveryCode != null -> terminalRecoveryCode
        taskState?.value == "WAITING_FOR_APPROVAL" || approvalState?.value == "WAITING_FOR_APPROVAL" -> "WAITING_FOR_APPROVAL"
        verification?.payload?.get("completion_verified") == JsonPrimitive(true) || retained.firstOrNull()?.payload?.get("completion_verified") == JsonPrimitive(true) -> "VERIFIED"
        failure != null -> failure.value
        staleTaskProgress -> requireNotNull(terminalRunState)
        taskOutcome != null -> taskOutcome.value
        else -> runStatus ?: "NOT_RETAINED"
    }
    return buildJsonObject {
        put("kind", "compact_failure_summary")
        put("run_id", runId?.let(::JsonPrimitive) ?: JsonNull)
        put("run_status", runStatus?.let(::JsonPrimitive) ?: JsonNull)
        put("app_version", appVersion)
        put("app_build", appBuild)
        put("app_commit", appCommit)
        put("latest_verdict", verdict)
        put("task_state", record("task_state", taskState))
        if (staleTaskProgress) put("last_recorded_task_state", record("last_recorded_task_state", retainedTaskState))
        put("task_outcome", record("task_outcome", taskOutcome))
        put("stop_code", record("stop_code", stopCode))
        put("approval_state", record("approval_state", approvalState))
        val criterion = failed?.first?.let { it.text("requirement") ?: it.text("label") ?: it.text("id") }
        put("failed_criterion", record("failed_criterion", criterion?.take(360)?.let { Value(it, requireNotNull(failed).second) }))
        put("causal_receipt_ids", JsonArray(receiptIds.map(::JsonPrimitive)))
        if (!reviewResolved) {
            val pending = (verification?.payload?.get("execution_ledger") as? JsonObject)?.get("pending_graph_index") as? JsonObject
            if (pending?.get("operation") == JsonPrimitive("repository_graph:index")) {
                put("pending_operation", "repository_graph:index")
                pending.text("attempt_hash")?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }?.let { put("graph_index_attempt_hash", it) }
            }
            for (key in listOf("handoff_tool_binding_hash", "handoff_saved_tool_binding_hash")) {
                readFrom(causal, key)?.takeIf { it.value.matches(Regex("[a-f0-9]{64}")) }?.let { put(key, record(key, it)) }
            }
        }
        if (receiptIds.isNotEmpty()) sources["causal_receipt_ids"] = JsonPrimitive(requireNotNull(failed).second)
        put("invocation_id", record("invocation_id", readFrom(causal, "invocation_id")))
        put("failed_stage", record("failed_stage", failedStage))
        put("failure_code", record("failure_code", failure))
        if (failure?.value == "ENGINEERING_STATE_OR_INPUT_CHANGED") {
            causal.firstNotNullOfOrNull { item ->
                val reason = item.payload["reason_code"] ?: return@firstNotNullOfOrNull null
                val safe = GatewayInputRejectionDetails.retained(JsonObject(item.payload + ("reasonCode" to reason))) ?: return@firstNotNullOfOrNull null
                item to safe
            }?.let { (item, safe) ->
                put("reason_code", safe.getValue("reasonCode"))
                put("invalid_fields", safe.getValue("invalid_fields"))
                sources["reason_code"] = JsonPrimitive(item.source)
                sources["invalid_fields"] = JsonPrimitive(item.source)
            }
        }
        if (terminalRecoveryCode != null && retainedFailure != null && retainedFailure.value != terminalRecoveryCode) {
            put("prior_interruption_code", record("prior_interruption_code", retainedFailure))
        }
        put("recovery_action", record("recovery_action", recoveryAction))
        if (outputLimit != null) {
            for (key in listOf("continuations_used", "continuation_limit", "failed_stage_dispatched")) {
                outputLimit.payload[key]?.let {
                    put(key, it)
                    sources[key] = JsonPrimitive(outputLimit.source)
                }
            }
        }
        // This bounded envelope survives when large workspace/log stages are
        // deferred. Keep the actual cause's phase and safe stack identity, never
        // an exception message or a successful earlier invocation's failure.
        for (key in listOf("verification_phase", "continuation_cause", "continuation_trigger", "continuation_saved_characters", "continuation_attempt_count", "continuation_output_cap", "checkpoint_mismatch_reason", "observed_checkpoint_state")) {
            causal.firstNotNullOfOrNull { item ->
                listOfNotNull(item.payload["verification_failure"] as? JsonObject, item.payload["failure_details"] as? JsonObject, item.payload)
                    .firstNotNullOfOrNull { row -> row[key]?.let { IssueReportIncidentCapsule.validValue(key, it) } }
                    ?.let { item.source to it }
            }?.let { (source, value) ->
                put(key, value)
                sources[key] = JsonPrimitive(source)
            }
        }
        if (!reviewResolved) {
            val typed = causal.filter { it.recordId == failure?.recordId }.firstNotNullOfOrNull { item ->
                listOfNotNull(item.payload["verification_failure"] as? JsonObject, item.payload["failure_details"] as? JsonObject, item.payload)
                    .map { row -> ExecutionCompletionDiagnostics.compact(failure?.value.orEmpty(), row) }
                    .firstOrNull { it.isNotEmpty() }?.let { item.source to it }
            }
            typed?.let { (source, details) ->
                details.forEach { (key, value) ->
                    put(key, value)
                    sources[key] = JsonPrimitive(source)
                }
            }
        }
        causal.firstNotNullOfOrNull { item ->
            listOfNotNull(item.payload["verification_failure"] as? JsonObject, item.payload["failure_details"] as? JsonObject, item.payload)
                .firstNotNullOfOrNull { row ->
                    dev.chungjungsoo.gptmobile.data.github.GitHubConformanceAdmissionDiagnostics.retained(row["conformance_admission"] as? JsonObject)
                        ?: dev.chungjungsoo.gptmobile.data.github.GitHubConformanceAdmissionDiagnostics.project(
                            (row["stop_reason"] as? JsonObject)?.get("admission_snapshot") as? JsonObject
                        )?.let(dev.chungjungsoo.gptmobile.data.github.GitHubConformanceAdmissionDiagnostics::retained)
                }?.let { item.source to it }
        }?.let { (source, admission) ->
            put("conformance_admission", admission)
            sources["conformance_admission"] = JsonPrimitive(source)
        }
        for (key in listOf("exception_fingerprint", "observed_checkpoint_digest")) {
            readFrom(causal, key)?.takeIf { it.value.matches(Regex("[a-f0-9]{64}")) }?.let { put(key, record(key, it)) }
        }
        causal.firstNotNullOfOrNull { item ->
            listOfNotNull(item.payload["verification_failure"] as? JsonObject, item.payload["failure_details"] as? JsonObject, item.payload)
                .firstNotNullOfOrNull { row -> row["cause_types"] as? JsonArray }
                ?.let { item.source to it }
        }?.let { (source, types) ->
            val safe = types.take(16).filter { it is JsonPrimitive && it.isString && it.content.matches(Regex("[A-Za-z0-9_.$]{1,160}")) }
            if (safe.isNotEmpty()) {
                put("cause_types", JsonArray(safe))
                sources["cause_types"] = JsonPrimitive(source)
            }
        }
        // Only an explicit same-cause local admission observation supplies memory
        // numbers. Process-wide capture samples cannot reconstruct this earlier wait.
        if (!reviewResolved) {
            causal.filter { it.recordId == failure?.recordId }.firstNotNullOfOrNull { item ->
                listOfNotNull(item.payload["verification_failure"] as? JsonObject, item.payload["failure_details"] as? JsonObject, item.payload)
                    .firstOrNull { it["failure_origin"] == JsonPrimitive("LOCAL_RESOURCE") }
                    ?.let { item.source to it }
            }?.let { (source, resource) ->
                put("failure_origin", "LOCAL_RESOURCE")
                sources["failure_origin"] = JsonPrimitive(source)
                (resource["memory_resume_reason"] as? JsonPrimitive)?.takeIf { it.isString && it.content.matches(Regex("[A-Z][A-Z0-9_]{1,95}")) }?.let {
                    put("memory_resume_reason", it)
                    sources["memory_resume_reason"] = JsonPrimitive(source)
                }
                // Do not attach an older cache observation to a blocked resume or
                // another local failure. The compact export must preserve the same
                // validated scalar measurement as its selected admission cause.
                if (failure?.value == "JAVA_HEAP_WORK_DEFERRED" &&
                    (resource["code"] ?: resource["failure_code"]) == JsonPrimitive("JAVA_HEAP_WORK_DEFERRED")
                ) {
                    DiagnosticMemoryWait.retainedEviction(resource["optional_cache_eviction"] as? JsonObject)?.let {
                        put("optional_cache_eviction", it)
                        sources["optional_cache_eviction"] = JsonPrimitive(source)
                    }
                }
                for (key in listOf("required_headroom_bytes", "estimated_allocation_bytes", "observed_headroom_bytes", "reserved_bytes", "memory_wait_created_at_millis", "memory_wait_deadline_millis", "memory_wait_attempts")) {
                    val value = (resource[key] as? JsonPrimitive)?.takeUnless { it.isString }?.contentOrNull?.toLongOrNull()?.takeIf { it >= 0 }
                    if (value != null) {
                        put(key, value)
                        sources[key] = JsonPrimitive(source)
                    }
                }
            }
        }
        if (!reviewResolved) {
            causal.filter { it.recordId == failure?.recordId }.firstNotNullOfOrNull { item ->
                listOfNotNull(item.payload["verification_failure"] as? JsonObject, item.payload["failure_details"] as? JsonObject, item.payload)
                    .firstNotNullOfOrNull(dev.chungjungsoo.gptmobile.data.agent.ProviderRecoveryFailure::retainedInterruptions)
                    ?.let { item.source to it }
            }?.let { (source, interruptions) ->
                interruptions.forEach { (key, value) ->
                    put(key, value)
                    sources[key] = JsonPrimitive(source)
                }
            }
        }
        // Keep the dispatch tuple from one observation; a transport receipt from
        // another stage must not turn an admission refusal into inference work.
        val dispatchFields = listOf("dispatched", "remote_acceptance", "dispatch_state") + DispatchStageDiagnostics.fields
        causal.firstOrNull { item -> dispatchFields.any { item.payload[it] != null && item.payload[it] != JsonNull } }?.let { item ->
            for (key in dispatchFields) {
                item.payload[key]?.takeUnless { it == JsonNull }?.let { value ->
                    val retained = if (key in DispatchStageDiagnostics.fields) DispatchStageDiagnostics.validValue(key, value) else value
                    if (retained != null) {
                        put(key, retained)
                        sources[key] = JsonPrimitive(item.source)
                    }
                }
            }
        }
        for (key in listOf("retryable", "request_replay_allowed", "generation_completed")) {
            causal.firstOrNull { (key != "generation_completed" || it.recordId == failure?.recordId) && it.payload[key] != null && it.payload[key] != JsonNull }?.let { item ->
                put(key, item.payload.getValue(key))
                sources[key] = JsonPrimitive(item.source)
            }
        }
        put("tested_sha", record("tested_sha", testedSha))
        put("tested_sha_status", if (testedSha == null) "NOT_RETAINED" else "EXACT_SHA_RETAINED")
        put("observed_head_sha", record("observed_head_sha", observedSha))
        put("observed_head_scope", "Observed or expected revision only; no test execution implied")
        put("field_sources", JsonObject(sources))
        put("source_record_ids", JsonArray(retained.map { JsonPrimitive(it.recordId) }.distinct()))
        put("projection_limitations", JsonArray(limitations))
        put("scope", "SAME_RUN_RETAINED_EVIDENCE; failure-code recovery is a recommended action, not an observed recovery")
        put("captured_at_millis", capturedAtMillis)
    }
}
