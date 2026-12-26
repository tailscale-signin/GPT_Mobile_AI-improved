package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceExecutionPolicy
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.StatusAnswerPolicy
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchFailureRecovery
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow

internal enum class TaskRecoveryDecision {
    REUSE_FRESH_EVIDENCE,
    READ_RETAINED_SOURCE,
    TRY_AUTHORIZED_ALTERNATIVE,
    RETRY_WHEN_ELIGIBLE,
    QUALIFIED_ANSWER,
    PARTIAL_COMPLETION,
    RECONCILIATION_REQUIRED,
    TERMINAL_BLOCK
}

/** A search receipt can prohibit replay without prohibiting qualified synthesis. */
internal object SearchTaskRecovery {
    private const val MAX_STATUS_CHARACTERS = 2048
    private const val LIMITATION = "I couldn’t verify this person’s status from the available search results. Please retry live search or check a recent official statement."

    /** No source passage means no basis for claiming survival. Hold only this narrow fallback until completion. */
    fun protectStatus(delegate: AgentProviderSession, task: String, search: AppSearchContext?, ordinaryPrimary: Boolean): AgentProviderSession {
        if (!ordinaryPrimary || search == null || !IntelligenceExecutionPolicy.atomicLookup(task)) return delegate
        val noSource = search.searchFailureFallback && search.sourceCount == 0
        val discoveryOnly = search.preparedSources.isNotEmpty() && search.preparedSources.all { it.kind == "DISCOVERY_ONLY" }
        if (!noSource && !discoveryOnly) return delegate
        val historical = noSource && search.historicalStatusFallbackAllowed
        val policy = StatusAnswerPolicy(System.currentTimeMillis())
        return object : AgentProviderSession by delegate {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                val held = StringBuilder()
                var owner: OutputLineage? = null
                var blocked = false
                var unusable = false
                delegate.streamRound(tools, exchanges).collect { event ->
                    when (event) {
                        is ProviderEvent.TextDelta -> {
                            if (blocked || unusable) return@collect
                            if (owner != null && owner != event.lineage || event.text.length > MAX_STATUS_CHARACTERS - held.length) {
                                unusable = true
                            } else {
                                held.append(event.text)
                                owner = event.lineage
                            }
                            return@collect
                        }
                        is ProviderEvent.Failed, is ProviderEvent.ToolCall, is ProviderEvent.ToolResult -> blocked = true
                        ProviderEvent.Completed -> {
                            if (!blocked && (unusable || held.isNotBlank())) {
                                val answer = held.toString()
                                if (!unusable && historical && policy.qualifiedHistoricalAnswer(answer)) {
                                    emit(ProviderEvent.TextDelta(answer, requireNotNull(owner)))
                                } else {
                                    emit(ProviderEvent.TextDelta(LIMITATION, OutputLineage(OutputOrigin.APPLICATION_REPORT)))
                                }
                            }
                            blocked = true
                        }
                        else -> Unit
                    }
                    emit(event)
                }
            }
        }
    }

    fun decide(result: AgentToolResult): TaskRecoveryDecision =
        if (SearchFailureRecovery.requiresReconciliation(result)) {
            TaskRecoveryDecision.RECONCILIATION_REQUIRED
        } else {
            // The aggregate owns authorized provider substitution. This boundary never replays a tool.
            TaskRecoveryDecision.QUALIFIED_ANSWER
        }

    /** The same contract is used by the evidence packet and writer prompt. */
    fun noSourceInstruction(allowHistoricalStatus: Boolean): String =
        if (allowHistoricalStatus) {
            "If no independent evidence is available, you may give a qualified answer only about a confidently known, widely documented historical death of a public figure. Keep it to a short paragraph. Include the event date only if known. Explicitly say live verification failed and that the statement is from existing knowledge. Never infer that someone is alive from missing evidence, guess a death, invent a date or cite unseen sources. If uncertain, explain the limitation and a practical retry step."
        } else {
            "If no independent evidence is available, explain that the answer could not be verified, state the observed search limitation, and give a practical retry step. Do not answer the requested factual or current question from memory or invent sources."
        }
}
