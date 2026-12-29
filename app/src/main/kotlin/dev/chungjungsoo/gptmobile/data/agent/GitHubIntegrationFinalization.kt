package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubAcceptanceWork
import dev.chungjungsoo.gptmobile.data.github.GitHubTestChecklist
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A runner stop withholds schemas; it does not revoke the authorized catalog. */
internal object GitHubIntegrationFinalization {
    enum class Reason(val description: String) {
        USER_STOP("Stopped at the saved user decision."),
        UNAVAILABLE_CALLS("The requested calls could not execute in this response."),
        ARGUMENT_REPAIR_EXHAUSTED("The bounded argument corrections made no progress."),
        REPEATED_READS("Repeated reads produced no new evidence."),
        DISCOVERY_STALLED("Repeated discovery exposed no additional tools."),
        MODEL_TOOL_ROUND_LIMIT("The accepted execution-loop round limit was reached."),
        RUN_TIME_RESERVE("The remaining run time was reserved for checking and reporting saved results."),
        COMBINED_WORK_BUDGET_EXHAUSTED("The accepted combined work allowance was exhausted."),
        TOOL_AND_OUTPUT_BUDGET_EXHAUSTED("The shared tool-call and result-byte allowances were exhausted."),
        TOOL_CALL_LIMIT("The accepted executable tool-call allowance was exhausted."),
        TOOL_OUTPUT_BUDGET_EXHAUSTED("The accepted tool-result byte allowance was exhausted."),
        CONTEXT_LIMIT("The remaining request and receipts could not fit the resolved context allowance."),
        CONSECUTIVE_OPERATION_FAILURES("GitHub operations failed for three consecutive rounds."),
        NO_PROGRESS("The GitHub investigation stopped making progress."),
        FINAL_RESPONSE_REQUESTED("The runner stopped execution and requested a final response.")
    }

    /** Keep the answer reserve inside the original timeout, accounting for a slow preceding round. */
    fun inAnswerWindow(limitMillis: Long, elapsedMillis: Long, configuredLimitMillis: Long = limitMillis, previousRoundMillis: Long = 0): Boolean {
        if (limitMillis == Long.MAX_VALUE || elapsedMillis !in 0 until limitMillis) return false
        // Setup or resume may leave less than a minute of a long task. Preserve
        // its minimum answer window without extending the accepted deadline.
        // A reasoning model can need minutes for a long answer, so a long run keeps a tenth of its time.
        val reserve = when {
            limitMillis >= 60_000L -> minOf(limitMillis / 10, 120_000L)
            configuredLimitMillis in 60_000L until Long.MAX_VALUE -> 6_000L
            else -> return false
        }
        // Stop before a similar acquisition round would consume the answer window.
        // Cap the estimate at one reserve so a single slow read cannot end a long run early.
        return limitMillis - elapsedMillis <= reserve + previousRoundMillis.coerceIn(0L, reserve)
    }

    fun runTimeout(limitMillis: Long): ProviderEvent.Failed = ProviderEvent.Failed(
        "The run reached its time limit. Completed results are saved. Review unfinished work and check any unconfirmed operations before continuing.",
        errorCode = "RUN_DEADLINE_REACHED",
        taskOutcome = "PARTIAL",
        failureDetails = buildJsonObject {
            put("failed_stage", "task_budget")
            put("stop_reason", "RUN_DEADLINE_REACHED")
            put("run_timeout_ms", limitMillis)
            put("budget_exhausted", true)
            put("request_replay_allowed", false)
            put("retryable", false)
        }
    )

    /** The initial schema window is not a measurement of the next provider request. */
    fun contextRequiresStop(limits: AgentRunLimits, replayTokens: Long, nextAdmissionAvailable: Boolean): Boolean {
        if (limits.contextTokens == Int.MAX_VALUE) return false
        val estimatedPrompt = limits.initialContextTokens.toLong().coerceAtLeast(0) + replayTokens
        val exceeded = estimatedPrompt + limits.finalResponseReserveTokens +
            dev.chungjungsoo.gptmobile.data.context.RequestAdmission.estimateSafety(estimatedPrompt) > limits.contextTokens
        // A new action-specific admission can narrow schemas and reproject optional
        // replay before dispatch. This is not a relaxation of the wire limit.
        return exceeded && !(limits.githubTask && limits.combined == null && nextAdmissionAvailable)
    }

    fun failureForCheckpoint(failure: ProviderEvent.Failed, checkpoint: JsonObject): ProviderEvent.Failed? {
        // A completed proof can supersede an execution allowance, but cannot
        // withdraw the user's explicit decision to stop this run.
        if (failure.failureDetails?.get("stop_reason") == JsonPrimitive(Reason.USER_STOP.name)) return failure
        // A stale flat projection cannot override the current proof or an uncertain write.
        val execution = checkpoint["execution_ledger"] as? JsonObject
        if (execution?.get("unresolved_remote_outcomes")?.let { it != JsonPrimitive(0) } == true ||
            execution?.get("recovery") == JsonPrimitive("RECONCILE_REMOTE_OUTCOME") ||
            checkpoint["completion_verified"] == JsonPrimitive(false)
        ) {
            return failure
        }
        val complete = if ("acceptance_ledger" in checkpoint) {
            GitHubAcceptanceWork.verifiedComplete(checkpoint)
        } else {
            (checkpoint["requirements"] as? JsonArray)?.isNotEmpty() == true &&
                (checkpoint["remaining_requirements"] as? JsonArray)?.isEmpty() == true
        }
        return failure.takeUnless { complete }
    }

    fun failure(
        githubTask: Boolean,
        combined: Boolean,
        task: String?,
        finalResponseRequested: Boolean,
        pendingCalls: Boolean,
        reason: Reason?,
        rounds: Int,
        toolCalls: Int,
        roundLimit: Int,
        toolCallLimit: Int,
        retainedExecutionEvidence: Boolean = false
    ): ProviderEvent.Failed? {
        if (!githubTask || combined || !finalResponseRequested || pendingCalls || !GitHubTestChecklist.integration(task.orEmpty())) return null
        // A tool receipt/counter proves exhaustion more directly than the loop
        // ceiling. Reaching both on the same native checklist iteration must not
        // become an invented model final-answer failure.
        val callsExhausted = toolCallLimit < Int.MAX_VALUE && toolCalls >= toolCallLimit
        val stop = when {
            reason == Reason.USER_STOP -> reason
            reason in setOf(Reason.TOOL_AND_OUTPUT_BUDGET_EXHAUSTED, Reason.COMBINED_WORK_BUDGET_EXHAUSTED) -> requireNotNull(reason)
            callsExhausted -> Reason.TOOL_CALL_LIMIT
            else -> reason ?: Reason.FINAL_RESPONSE_REQUESTED
        }
        val secondary = listOfNotNull(
            reason?.takeIf { it != stop },
            Reason.MODEL_TOOL_ROUND_LIMIT.takeIf { rounds >= roundLimit && roundLimit < Int.MAX_VALUE && stop != it }
        ).distinct()
        val code = when (stop) {
            Reason.MODEL_TOOL_ROUND_LIMIT -> "GITHUB_EXECUTION_ROUND_LIMIT"
            Reason.TOOL_CALL_LIMIT, Reason.TOOL_AND_OUTPUT_BUDGET_EXHAUSTED -> "TOOL_BUDGET_EXHAUSTED"
            else -> "GITHUB_TASK_INCOMPLETE"
        }
        // The current loop's counter can start at zero when a saved task is
        // resumed with a fresh allowance. Use its retained receipts as the
        // durable evidence of work so a stalled continuation remains partial.
        val retainedWorkExists = (toolCalls > 0 || retainedExecutionEvidence) &&
            stop in setOf(Reason.NO_PROGRESS, Reason.CONSECUTIVE_OPERATION_FAILURES, Reason.RUN_TIME_RESERVE)
        val partialOutcome = stop in setOf(Reason.TOOL_CALL_LIMIT, Reason.TOOL_AND_OUTPUT_BUDGET_EXHAUSTED, Reason.MODEL_TOOL_ROUND_LIMIT) || retainedWorkExists
        return ProviderEvent.Failed(
            stop.description + " Saved operation receipts and unfinished checks are retained; no additional tool was dispatched for finalization.",
            errorCode = code,
            taskOutcome = if (partialOutcome) "PARTIAL" else "BLOCKED",
            failureDetails = buildJsonObject {
                put("failed_stage", "execution_boundary")
                put("stop_reason", stop.name)
                put(
                    "primary_limiting_resource",
                    when (stop) {
                        Reason.TOOL_CALL_LIMIT, Reason.TOOL_AND_OUTPUT_BUDGET_EXHAUSTED -> "TOOL_CALLS"
                        Reason.MODEL_TOOL_ROUND_LIMIT -> "EXECUTION_LOOP_ROUNDS"
                        Reason.TOOL_OUTPUT_BUDGET_EXHAUSTED -> "TOOL_RESULT_BYTES"
                        Reason.CONTEXT_LIMIT -> "CONTEXT_TOKENS"
                        else -> stop.name
                    }
                )
                put("secondary_stop_reasons", JsonArray(secondary.map { JsonPrimitive(it.name) }))
                put("retained_report_state", "PARTIAL_WITH_RECEIPTS_AND_CONTINUATIONS")
                put("loop_rounds_used", rounds)
                put("rounds_scope", "EXECUTION_LOOP_NOT_MODEL_INFERENCE")
                put("native_workflow_loop_iterations", rounds)
                put("model_rounds_used", JsonNull)
                put("model_round_count_source", "SEPARATE_INVOCATION_LEDGER")
                put("model_generation_failure_observed", false)
                put("finalization_requested", true)
                put("tools_withheld_for_finalization", true)
                put("rounds_used", rounds)
                put("round_limit", roundLimit)
                put("tool_calls_used", toolCalls)
                put("tool_call_limit", toolCallLimit)
                put("retained_execution_evidence", retainedExecutionEvidence)
                put("tool_calls_used_scope", "CURRENT_LOOP_ALLOWANCE")
                put("dispatched", false)
                put("retryable", false)
                put("permission_bypass_allowed", false)
            }
        )
    }
}
