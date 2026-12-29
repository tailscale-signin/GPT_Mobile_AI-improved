package dev.chungjungsoo.gptmobile.data.openrouter

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.researchReadinessReason
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class BatchAutoRunner @Inject internal constructor(
    private val tools: BatchResearchTools,
    private val settings: SettingRepository
) {
    internal suspend fun prepare(
        text: String,
        work: BatchAcquisition,
        connectionUid: String,
        progress: suspend (BatchAcquisition, String) -> Unit
    ): PreparedBatch = withContext(Dispatchers.IO) {
        work.requireSettled()
        val plan = work.research?.restore()
        val limits = batchResearchLimits(work.level, plan)
        val level = IntelligenceEffort.entries[work.level]
        val duration = (plan?.seconds ?: 180).coerceIn(1, 7200) * 1000L
        val elapsed = System.currentTimeMillis() - work.startedAt
        if (elapsed !in 0L until duration) throw BatchPreparationIssue("The search window has expired. Reset search progress for a new run.")
        val current = work
        suspend fun checkAccess() {
            PrivacyModeStore.requireUnprotectedTransport()
            val features = settings.getFeatureSettings()
            check(features.openRouterBatchProcessing && !features.spendBudget.enforced)
            check(level != IntelligenceEffort.ULTRA || features.ultraIntelligenceEnabled)
            if (plan != null) {
                val issue = researchReadinessReason(requireNotNull(plan.selection), features, plan.profileUid, true)
                if (issue != null) throw BatchPreparationIssue(issue)
            }
        }
        checkAccess()
        val remaining = duration - (System.currentTimeMillis() - current.startedAt).coerceIn(0L, duration)
        withTimeoutOrNull(remaining) {
            val session = tools.open(
                plan?.profileUid,
                current.runId,
                limits.workers,
                limits.pages,
                plan?.selection,
                connectionUid,
                plan?.config ?: ChatMcpToolConfig(intelligenceEffort = level),
                current.usage
            )
            try {
                val prepared = acquireBatch(text, current, session) { saved, message ->
                    checkAccess()
                    withContext(Dispatchers.Main.immediate) { progress(saved, message) }
                }
                checkAccess()
                prepared
            } finally {
                withContext(NonCancellable) { withTimeoutOrNull(5000L) { session.close() } }
            }
        } ?: throw BatchPreparationIssue("Research reached its time limit. Review the plan or retry. Nothing was submitted.")
    }
}
