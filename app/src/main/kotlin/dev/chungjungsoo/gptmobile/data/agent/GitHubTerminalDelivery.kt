package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.diagnostics.GitHubRunActivity
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidentCapsule
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One terminal delivery attempt per run collection; a later user resume gets a new wrapper. */
internal fun AgentProviderSession.withSingleRetainedFailureResponse(): AgentProviderSession {
    val attempted = AtomicBoolean(false)
    return object : AgentProviderSession by this {
        override fun retainedFailureResponse(failure: ProviderEvent.Failed): Flow<ProviderEvent> = flow {
            if (!attempted.compareAndSet(false, true) || !failure.mayRequestRetainedReport()) {
                emit(failure)
                return@flow
            }
            emitAll(this@withSingleRetainedFailureResponse.retainedFailureResponse(failure))
        }
    }
}

/** A terminal delivery boundary, after recovery; it never invokes a model or a tool. */
internal fun Flow<AgentRunEvent>.withGitHubTerminalDelivery(enabled: Boolean, retainedResponse: ((ProviderEvent.Failed) -> Flow<ProviderEvent>)? = null): Flow<AgentRunEvent> {
    if (!enabled) return this
    val upstream = this
    return flow {
        var visible = false
        var terminal = false
        var restoredResults = 0
        val activity = GitHubRunActivity()
        val receipts = linkedSetOf<String>()
        val observations = linkedMapOf<String, kotlinx.serialization.json.JsonObject>()
        suspend fun finish(originalFailure: ProviderEvent.Failed) {
            if (terminal) return
            var failure = if (originalFailure.errorCode == "GITHUB_RUN_INTERRUPTED") {
                originalFailure.copy(failureDetails = JsonObject(activity.snapshot(GitHubRunActivity.Stop.FAILED_EVENT) + originalFailure.failureDetails.orEmpty()))
            } else {
                originalFailure
            }
            if (!visible && retainedResponse != null && failure.mayRequestRetainedReport()) {
                // Raw runner exits (including failed connectivity waits) still have
                // the accepted session's authorized saved report available. Ask that
                // receipt-only boundary before replacing it with a generic message.
                flow { emitAll(retainedResponse(failure)) }.catch { error ->
                    // Catch only the report producer, including a synchronous
                    // preparation failure. Collector failures and cancellations
                    // must not be turned into another answer.
                    if (error !is Exception || error.mustReachRecoveryCoordinator()) throw error
                    val classified = dev.chungjungsoo.gptmobile.data.network.error.ErrorClassification.classify(error)
                    val detail = dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(error, partialOutput = visible)
                    val reportFailure = ProviderEvent.Failed(
                        detail?.message ?: classified.userMessage,
                        errorCode = detail?.code ?: classified.errorCode,
                        providerLimit = detail?.providerLimit,
                        failureDetails = detail?.failureDetails
                    )
                    // A secondary read must not weaken authority or an uncertain
                    // outcome fence. Leave these to the existing coordinator.
                    if (reportFailure.blocksPublication() ||
                        reportFailure.hasUncertainOutcome() ||
                        reportFailure.providerLimit?.mayWait == true ||
                        classified.category.name in setOf(
                            "POLICY_STALE",
                            "PROVIDER_PRIVACY_RESTRICTED",
                            "SAVED_POLICY_UNAVAILABLE",
                            "MEMORY_STALE",
                            "PERMISSION_REQUIRED",
                            "AUTHENTICATION_FAILED",
                            "ACCESS_FORBIDDEN",
                            "REMOTE_OUTCOME_UNKNOWN"
                        )
                    ) {
                        throw error
                    }
                    // Preserve the original task error and all delivered text.
                    // A failed optional report is not authority to repeat tools.
                    failure = failure.copy(
                        failureDetails = JsonObject(
                            failure.failureDetails.orEmpty() + (
                                "retained_report_failure" to buildJsonObject {
                                    put("code", reportFailure.errorCode?.takeIf { it.matches(Regex("[A-Z0-9_]{1,96}")) } ?: "REPORT_UNAVAILABLE")
                                    IssueReportIncidentCapsule.exceptionFields(error, IssueReportIncidentCapsule.ExceptionCaptureSite.AGENT_FAILED_EVENT).forEach { (key, value) -> put(key, value) }
                                }
                            )
                        )
                    )
                }.collect { event ->
                    when (event) {
                        is ProviderEvent.TextDelta -> {
                            visible = visible || event.text.isNotBlank()
                            emit(AgentRunEvent.Provider(event))
                        }
                        is ProviderEvent.Failed -> failure = event
                        is ProviderEvent.Completed -> if (visible) {
                            terminal = true
                            emit(AgentRunEvent.Provider(event))
                        }
                        is ProviderEvent.ToolCall, is ProviderEvent.ToolResult -> error("Terminal retained delivery cannot dispatch operations")
                        else -> emit(AgentRunEvent.Provider(event))
                    }
                }
                if (terminal) return
            }
            // A typed rejection can be saved for the existing provider wait. Do not
            // turn a no-output attempt into an answer before its durable safety check.
            if (!visible && failure.providerLimit?.mayWait != true) {
                val reason = failure.errorCode?.takeIf { it.matches(Regex("[A-Z][A-Z0-9_]{0,95}")) } ?: "GITHUB_RUN_INTERRUPTED"
                val evidence = when {
                    restoredResults > 0 -> "This run restored $restoredResults saved tool ${if (restoredResults == 1) "result" else "results"} before it stopped."
                    receipts.isNotEmpty() -> "${receipts.size} tool ${if (receipts.size == 1) "result was" else "results were"} recorded before this run stopped."
                    else -> "No tool result was delivered for this attempt."
                }
                val established = if (failure.blocksPublication()) "" else dev.chungjungsoo.gptmobile.data.github.GitHubPartialReport.render(observations.values)
                val stage = (failure.failureDetails?.get("failed_stage") as? kotlinx.serialization.json.JsonPrimitive)?.content
                    ?.takeIf { it.matches(Regex("[a-z_]{1,64}")) }
                val nextAction = (failure.failureDetails?.get("next_action") as? kotlinx.serialization.json.JsonPrimitive)?.content
                    ?.takeIf { it.matches(Regex("[A-Z_]{1,96}")) }
                // A successful read is retained evidence, not a completed task.
                // Only an explicit task result may establish a partial outcome.
                val blocked = failure.taskOutcome == "BLOCKED" || failure.errorCode in ProviderRecoveryFailure.CODES || failure.errorCode in setOf("OUTPUT_CONTINUATION_NO_PROGRESS", "WORKSPACE_EVIDENCE_CONFLICT")
                val executionStatus = if (!blocked && failure.taskOutcome == "PARTIAL") "PARTIAL" else "BLOCKED"
                val rateLimitMessage = failure.rateLimitDeliveryMessage()
                val text = if (rateLimitMessage != null) {
                    val progress = established.ifEmpty { if (restoredResults > 0 || receipts.isNotEmpty()) evidence else "" }
                    rateLimitMessage + progress.takeIf(String::isNotEmpty)?.let { "\n\n$it" }.orEmpty()
                } else {
                    val explanation = dev.chungjungsoo.gptmobile.data.github.GitHubFailurePresentation.explain(
                        reason,
                        failure.failureDetails,
                        authorityChanged = failure.blocksPublication(),
                        uncertainOutcome = failure.hasUncertainOutcome()
                    )
                    explanation.text() + "\n\n" +
                        (if (established.isEmpty()) "$evidence\n\n" else "$established\n\n") +
                        "Details · Status: $executionStatus. Recorded failure: `$reason`. " +
                        stage?.let { "Stopped during `$it`. " }.orEmpty() + nextAction?.let { "Recorded next step: `$it`." }.orEmpty()
                }
                emit(
                    AgentRunEvent.Provider(
                        ProviderEvent.TextDelta(
                            text,
                            dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.SYSTEM_ERROR, failure.invocationId)
                        )
                    )
                )
                visible = true
            }
            terminal = true
            emit(AgentRunEvent.Provider(failure))
        }
        upstream.catch { error ->
            // Flow.catch only handles upstream errors. Never recover collector
            // cancellation or process-fatal errors by emitting another response.
            if (error !is Exception || error.mustReachRecoveryCoordinator()) throw error
            val classified = dev.chungjungsoo.gptmobile.data.network.error.ErrorClassification.classify(error)
            if (GatewayOutcomeRecovery.requiresReconciliation(error.message.orEmpty(), classified.errorCode)) {
                emit(AgentRunEvent.Provider(ProviderEvent.Failed(classified.userMessage, errorCode = GatewayOutcomeRecovery.ERROR_CODE)))
            } else {
                val detail = dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(error, partialOutput = visible)
                emit(
                    AgentRunEvent.Provider(
                        if (detail != null) {
                            ProviderEvent.Failed(detail.message, errorCode = detail.code, providerLimit = detail.providerLimit, failureDetails = detail.failureDetails)
                        } else {
                            ProviderEvent.Failed(
                                "The GitHub workflow was interrupted. Saved receipts remain available for inspection.",
                                errorCode = "GITHUB_RUN_INTERRUPTED",
                                failureDetails = JsonObject(
                                    IssueReportIncidentCapsule.exceptionFields(error, IssueReportIncidentCapsule.ExceptionCaptureSite.AGENT_FAILED_EVENT) +
                                        activity.snapshot(GitHubRunActivity.Stop.UPSTREAM_EXCEPTION)
                                )
                            )
                        }
                    )
                )
            }
        }.collect { event ->
            if (terminal) {
                if (event is AgentRunEvent.Provider && event.event is ProviderEvent.Usage) emit(event)
                return@collect
            }
            when (event) {
                is AgentRunEvent.ToolResultsRestored -> {
                    activity.resultsRestored(event.count)
                    restoredResults = event.count
                    emit(event)
                }
                is AgentRunEvent.ToolStarted -> {
                    activity.toolStarted()
                    emit(event)
                }
                is AgentRunEvent.ToolFinished -> {
                    activity.toolFinished()
                    receipts += event.call.callId
                    dev.chungjungsoo.gptmobile.data.github.GitHubPartialReport.observe(event.call, event.result)?.let { summary ->
                        observations[event.call.callId] = summary
                        while (observations.size > 128) observations.remove(observations.keys.first())
                    }
                    emit(event)
                }
                is AgentRunEvent.Provider -> when (val value = event.event) {
                    is ProviderEvent.Failed -> finish(value)
                    is ProviderEvent.Completed -> if (visible) {
                        terminal = true
                        emit(event)
                    } else {
                        finish(ProviderEvent.Failed("The workflow ended without a visible verified answer.", errorCode = "FINAL_RESPONSE_REQUIRED", transportComplete = true))
                    }
                    is ProviderEvent.TextDelta -> {
                        activity.providerEvent()
                        visible = visible || value.text.isNotBlank()
                        emit(event)
                    }
                    is ProviderEvent.CombinedAnswer -> {
                        activity.providerEvent()
                        visible = visible || value.text.isNotBlank()
                        emit(event)
                    }
                    else -> {
                        activity.providerEvent()
                        emit(event)
                    }
                }
                else -> emit(event)
            }
        }
        if (!terminal) {
            finish(
                ProviderEvent.Failed(
                    "The workflow ended before a terminal result was delivered.",
                    errorCode = "GITHUB_RUN_INTERRUPTED",
                    failureDetails = JsonObject(buildJsonObject { put("failed_stage", "delivery") } + activity.snapshot(GitHubRunActivity.Stop.MISSING_TERMINAL))
                )
            )
        }
    }
}

private fun Exception.mustReachRecoveryCoordinator(): Boolean =
    dev.chungjungsoo.gptmobile.data.agent.memoryDeferred(this) != null ||
        this is CancellationException ||
        this is dev.chungjungsoo.gptmobile.data.research.ResearchProviderDeferred ||
        this is SavedEvidenceAccessDenied ||
        this is ProviderRecoveryFailure ||
        this is dev.chungjungsoo.gptmobile.data.context.ProviderWaitAuthorityChanged ||
        (this is IllegalStateException && message?.startsWith("DISPATCH_POLICY_CHANGED:") == true)

private fun ProviderEvent.Failed.blocksPublication(): Boolean =
    taskOutcome == "CONFIGURATION_INVALIDATED" ||
        errorCode in ToolFailureMetadata.authorityStopCodes ||
        (errorCode == null && message.substringBefore(':') in ToolFailureMetadata.authorityStopCodes) ||
        ToolResultEnvelope.isAuthorizationRejection(errorCode) ||
        (failureDetails?.get("authority_invalidation_code") as? JsonPrimitive)?.content in ToolFailureMetadata.authorityStopCodes

/** The runner has already stopped these cases. A retained-report callback is a new session entry. */
private fun ProviderEvent.Failed.mayRequestRetainedReport(): Boolean =
    providerLimit?.mayWait != true &&
        !blocksPublication() &&
        errorCode != "OUTPUT_CONTINUATION_PENDING_TOOLS" &&
        !hasUncertainOutcome()

private fun ProviderEvent.Failed.hasUncertainOutcome(): Boolean =
    errorCode in ToolResultEnvelope.unknownOutcomeCodes ||
        errorCode == "EXECUTION_OPERATION_UNKNOWN_OUTCOME" ||
        GatewayOutcomeRecovery.requiresReconciliation(message, errorCode) ||
        listOf("requires_reconciliation", "unknown_outcome", "command_outcome_unknown", "remote_outcome_unknown").any { failureDetails?.get(it) == JsonPrimitive(true) }

private fun ProviderEvent.Failed.rateLimitDeliveryMessage(): String? {
    val classified = ProfileFailureRecord.fromProvider(message, errorCode, failureDetails)
    if (classified.category in setOf(GatewayOutcomeRecovery.ERROR_CODE, "TOOL_OUTCOME_UNKNOWN")) return null
    val status = (failureDetails?.get("http_status") as? kotlinx.serialization.json.JsonPrimitive)?.content
    val rateLimited = classified.category == "RATE_LIMIT" ||
        errorCode in setOf("429", "RATE_LIMIT", "RATE_LIMIT_EXCEEDED", "PROVIDER_RATE_LIMITED") ||
        errorCode in setOf(null, "HTTP_ERROR") &&
        status == "429"
    if (!rateLimited) return null
    val service = if (errorCode?.let(dev.chungjungsoo.gptmobile.data.github.GitHubFailurePolicy::isRateLimited) == true) "GitHub" else "The AI provider"
    return "$service reached its request limit. Wait for the cooldown, then resume."
}
