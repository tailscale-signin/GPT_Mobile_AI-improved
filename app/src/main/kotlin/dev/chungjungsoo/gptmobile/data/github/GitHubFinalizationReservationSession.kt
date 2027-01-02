package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.accounting.InvocationReplayBudget
import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Resolve the protected allowance when the round runs, after its accepted contract is installed. */
internal class GitHubFinalizationReservationSession(
    delegate: AgentProviderSession,
    private val totalLimit: Int,
    private val role: String,
    private val inputEstimate: Int,
    private val outputLimit: Int,
    private val contract: () -> JsonObject?,
    private val reserve: () -> Int,
    private val committed: suspend () -> Long,
    private val metered: (Int) -> AgentProviderSession
) : AgentProviderSession by delegate {
    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
        val accepted = contract()
        val protected = if (totalLimit != Int.MAX_VALUE && GitHubVerificationExecution.policy(accepted) != null) reserve().coerceAtLeast(0) else 0
        val ceiling = GitHubVerificationExecution.accountingCeiling(totalLimit, accepted, role, protected)
        if (ceiling < totalLimit) {
            val request = inputEstimate.coerceAtLeast(0).toLong() + outputLimit.coerceAtLeast(0) + InvocationReplayBudget.estimate(exchanges)
            if (committed().coerceAtLeast(0) + request > ceiling) {
                emit(
                    ProviderEvent.Failed(
                        "The remaining token allowance is reserved for verifying and delivering the saved findings. Optional generation was not dispatched.",
                        errorCode = "GITHUB_FINALIZATION_RESERVE_REACHED",
                        taskOutcome = "PARTIAL",
                        failureDetails = buildJsonObject {
                            put("failed_stage", "evidence_acquisition")
                            put("stop_reason", "VERIFICATION_AND_OUTPUT_RESERVED")
                            put("dispatched", false)
                            put("retryable", false)
                            put("request_replay_allowed", false)
                            put("protected_finalization_tokens", protected)
                            put("optional_token_ceiling", ceiling)
                            put("accepted_token_ceiling", totalLimit)
                        }
                    )
                )
                return@flow
            }
        }
        // The ledger's transaction rechecks this smaller ceiling against all
        // committed and concurrently reserved requests before physical dispatch.
        emitAll(metered(ceiling).streamRound(tools, exchanges))
    }
}
