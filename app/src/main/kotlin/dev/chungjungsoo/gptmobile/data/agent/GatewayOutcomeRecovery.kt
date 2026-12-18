package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.transformWhile

/** A missing stream response is not proof that gateway-owned tools did not execute. */
internal object GatewayOutcomeRecovery {
    const val ERROR_CODE = "GATEWAY_OUTCOME_UNKNOWN"
    const val PARKED_RESULT_PREFIX = "GATEWAY_OUTCOME_UNKNOWN: GATEWAY_RECOVERY_EXPIRED"
    const val ISOLATED_RESULT_PREFIX = "GATEWAY_ISOLATED_RESULT_RECOVERED:"
    const val REJECTED_COMMAND_PREFIX = "GATEWAY_COMMAND_REJECTED:"
    private const val LEGACY_CATEGORY = "REMOTE_OUTCOME_UNKNOWN"

    class UnreconciledTask :
        IllegalStateException(
            "$ERROR_CODE: This task has an unreconciled gateway request that may already have performed actions. " +
                "Resume and Retry are blocked until its saved job result is reconciled. Check the gateway and remote results; no new model or tool request was sent."
        )

    /** A parked read remains recoverable; unrelated blocked/canceled work is never reopened. */
    fun canReadSavedResult(run: AgentRun): Boolean = run.status == AgentRunStatus.INTERRUPTED ||
        run.status == AgentRunStatus.BLOCKED &&
        run.terminalError?.startsWith(PARKED_RESULT_PREFIX) == true ||
        run.status in setOf(AgentRunStatus.FAILED, AgentRunStatus.PARTIAL, AgentRunStatus.EVIDENCE_MISSING) &&
        requiresReconciliation(run.terminalError.orEmpty()) &&
        !run.terminalError.orEmpty().contains("GATEWAY_SAVED_RESULT_") &&
        !run.terminalError.orEmpty().contains("GATEWAY_RECOVERED_RESULT_UNVERIFIED")

    fun requiresReconciliation(message: String, errorCode: String? = null): Boolean =
        errorCode.equals(ERROR_CODE, ignoreCase = true) ||
            errorCode.equals(LEGACY_CATEGORY, ignoreCase = true) ||
            // Persisted legacy failures start with the code. Quoted source,
            // tool documentation and provider prose can mention it incidentally.
            message.trimStart().let { text ->
                listOf(ERROR_CODE, LEGACY_CATEGORY).any { code ->
                    text.equals(code, ignoreCase = true) || text.startsWith("$code:", ignoreCase = true)
                }
            }

    /** Read persisted task identity and receipts; a Resume/Retry descriptor cannot grant replay permission. */
    fun requireTaskReconciled(chatId: Int, sourceMessageId: Int, messages: List<MessageV2>, runs: List<AgentRun>, waitingHandoff: dev.chungjungsoo.gptmobile.data.network.gateway.GatewayContinuationBinding? = null) {
        val rootWorkId = "$chatId:$sourceMessageId"
        fun List<AssistantTimelineItem>.belongsToTask(): Boolean = any { it.recovery?.rootWorkId == rootWorkId }
        fun List<AssistantTimelineItem>.hasUnknownOutcome(): Boolean = any { requiresReconciliation(it.runError.orEmpty(), it.profileFailure?.category) }
        val taskMessages = messages.filter { message ->
            message.chatId == chatId &&
                message.platformType != null &&
                (
                    message.linkedMessageId == sourceMessageId || message.timeline.belongsToTask() || message.revisions.any { it.timeline.belongsToTask() }
                    )
        }
        val taskMessageIds = taskMessages.map { it.id }.toSet()
        val taskRuns = runs.filter { it.chatId == chatId && (it.userMessageId == sourceMessageId || it.assistantMessageId in taskMessageIds) }
        fun verifiedHandoff(run: AgentRun): Boolean = run.status != AgentRunStatus.CANCELED &&
            run.providerSnapshot == "LLAMA" &&
            waitingHandoff?.matchesIdentity(run.profileUid, run.gatewayBaseUrl, run.modelSnapshot, run.gatewayJobId) == true
        fun reconciled(runId: String?, assistantMessageId: Int): Boolean = taskRuns.any { run ->
            val terminalReceipt = (
                run.status == AgentRunStatus.COMPLETED &&
                    run.terminalError.isNullOrBlank() ||
                    run.status == AgentRunStatus.EVIDENCE_MISSING &&
                    run.terminalError?.startsWith(ISOLATED_RESULT_PREFIX) == true ||
                    run.status == AgentRunStatus.BLOCKED &&
                    run.terminalError?.startsWith(REJECTED_COMMAND_PREFIX) == true
                ) &&
                run.completedAt != null &&
                (run.terminalError?.startsWith(REJECTED_COMMAND_PREFIX) == true || !run.gatewayJobId.isNullOrBlank() && !run.gatewayBaseUrl.isNullOrBlank())
            run.runId == runId &&
                run.assistantMessageId == assistantMessageId &&
                (verifiedHandoff(run) || terminalReceipt)
        }
        val unknownRun = taskRuns.any { requiresReconciliation(it.terminalError.orEmpty()) && !verifiedHandoff(it) }
        val unknownMessage = taskMessages.any { message ->
            message.timeline.hasUnknownOutcome() &&
                !reconciled(message.currentRunId, message.id) ||
                message.revisions.any { it.timeline.hasUnknownOutcome() && !reconciled(it.runId, message.id) }
        }
        if (unknownRun || unknownMessage) throw UnreconciledTask()
    }
}

/** Deliver the uncertainty receipt, then stop the same stream before a trailing error can replace it. */
internal fun Flow<ProviderEvent>.stopAtUnknownGatewayOutcome(): Flow<ProviderEvent> = transformWhile { event ->
    emit(event)
    event !is ProviderEvent.Failed || !GatewayOutcomeRecovery.requiresReconciliation(event.message, event.errorCode)
}
