package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.dao.AgentPersistenceDao
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import kotlinx.coroutines.CancellationException

internal class CombinedStageSettlement(
    private val persistence: AgentPersistenceDao,
    private val budgets: CombinedTurnBudgetStore
) {
    /** Publication commits first. Budget completion may release reservations but never alters answer ownership. */
    suspend fun settle(runId: String, message: MessageV2, status: String, terminalError: String?) {
        val run = persistence.recoveryRun(runId) ?: return
        val accepted = CombinedAcceptedTurn.context(run.synthesisSnapshot)?.takeIf { it.plan != null } ?: return
        try {
            val finalization = run.synthesisKey != null
            val report = message.timeline.lastOrNull { it.combinedQuality != null }?.combinedQuality
            val delivered = report?.let {
                it.complete &&
                    !it.correctionRequired &&
                    it.deliveredScopeStatus in setOf("COMPLETED", "COMPLETED_WITH_LIMITS") &&
                    it.answerDigest == dev.chungjungsoo.gptmobile.data.research.researchHash(message.content)
            } == true
            val outcome = when {
                status == AgentRunStatus.CANCELED -> "CANCELLED"
                finalization && status == AgentRunStatus.COMPLETED && !delivered -> "PARTIAL"
                run.profileUid in accepted.plan!!.blockedParticipantUids -> "BUDGET_BLOCKED"
                else -> status
            }
            val budget = budgets.open(accepted.copy(chatId = message.chatId))
            budget.finishStage(if (finalization) "finalization" else "contributor:${run.profileUid}", outcome, terminalError ?: report?.repairSkippedReason)
            if (!finalization) {
                val snapshot = budget.snapshot()
                CombinedResearchStages.names.forEach { stage ->
                    val id = CombinedResearchStages.id(accepted, run.profileUid, stage)
                    if (!CombinedResearchStages.isTaskStage(id) && id in snapshot.pendingWork) budget.finishStage(id, if (outcome == "COMPLETED") "PARTIAL" else outcome, "CONTRIBUTOR_TERMINAL_BEFORE_STAGE_COMPLETED")
                }
            }
            if (finalization && status == AgentRunStatus.COMPLETED && delivered) budget.close("COMPLETED", report?.deliveredScopeStatus)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            AppLogRecorder.record("Combined", "TERMINAL_BUDGET_PENDING · runId=$runId · reason=${failure.javaClass.simpleName}", "W")
        }
    }
}
