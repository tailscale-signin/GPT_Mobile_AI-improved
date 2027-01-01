package dev.chungjungsoo.gptmobile.data.queue

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/** Redirect text generation within this turn. Tool rounds keep ownership until their results are available. */
class FollowUpAgentSession(
    initial: AgentProviderSession,
    private val inbox: FollowUpInbox,
    private val continuation: suspend (String, String, List<AgentToolExchange>) -> AgentProviderSession
) : AgentProviderSession {
    private var active = initial
    private var applied = 0
    private var admissionClosed = false

    // Never race a one-request repair against a new user instruction. A
    // redirected writer owns different turns and cannot reuse the original task.
    override val supportsAnswerOnlySynthesis: Boolean
        get() = admissionClosed &&
            applied == 0 &&
            !active.isSourceTranslation &&
            !active.handlesToolsInternally &&
            !active.handlesToolResultRecovery &&
            active.supportsAnswerOnlySynthesis
    override val hasPreparedSearchEvidence get() = active.hasPreparedSearchEvidence
    private val replayedCallIds = mutableSetOf<String>()
    private val answerTail = StringBuilder()
    override val handlesToolsInternally get() = active.handlesToolsInternally

    // A rendezvous channel serializes admission with output, even while a text
    // stream is stalled. Ending collection joins upstream cleanup before reopening.
    // No draft text or tool call is buffered behind the admission signal.
    private fun withAdmission(source: Flow<ProviderEvent>, appliedCount: Int): Flow<ProviderEvent?> {
        if (active.handlesToolsInternally || active.isSourceTranslation) return source
        return channelFlow<ProviderEvent?> {
            val admission = launch(start = CoroutineStart.UNDISPATCHED) {
                inbox.awaitAddition(appliedCount)
                send(null)
            }
            try {
                source.collect { send(it) }
            } finally {
                admission.cancel()
            }
        }.buffer(Channel.RENDEZVOUS)
    }

    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
        if (currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.AnswerOnlySynthesisScope] != null) {
            check(supportsAnswerOnlySynthesis && tools.isEmpty())
            active.streamRound(emptyList(), exchanges).collect { emit(it) }
            return@flow
        }
        inbox.beginDelivery()
        do {
            currentCoroutineContext().ensureActive()
            val additions = inbox.snapshot()
            if (additions.size > applied) {
                val handoff = additions.joinToString("") { addition ->
                    val label = when {
                        ConversationSteering.from(addition.text) == ConversationSteering.CORRECTION -> "Correction from user (supersedes the conflicting instruction)"
                        addition.id == additions.last().id -> "Latest user instruction"
                        else -> "Earlier user instruction"
                    }
                    "\n\n$label:\n${addition.followUpText()}"
                }
                active = continuation(handoff, answerTail.toString(), exchanges)
                replayedCallIds += exchanges.flatMap { it.calls }.map { it.callId }
                applied = additions.size
                val notice = if (ConversationSteering.from(additions.last().text) == ConversationSteering.CORRECTION) "Correction received. The next step uses your updated instruction." else "Follow-up added to the original request."
                emit(ProviderEvent.Notice(notice, persistent = false))
            }
            var completed = false
            var failed = false
            var toolCalled = false
            var usage: ProviderEvent.Usage? = null
            // Previous exchanges are retained as evidence in the handoff. A fresh
            // stateful provider must not receive orphan results for its predecessor.
            val newExchanges = exchanges.mapNotNull { exchange ->
                val calls = exchange.calls.filterNot { it.callId in replayedCallIds }
                if (calls.isEmpty()) null else AgentToolExchange(calls, exchange.results.filter { result -> calls.any { it.callId == result.callId } })
            }
            var providerFailure: Throwable? = null
            // Close the channel normally so that the last usage record reaches
            // the collector before a transport failure is rethrown.
            val source = active.streamRound(tools, newExchanges).catch { error ->
                if (error is CancellationException) throw error
                providerFailure = error
            }
            var interruptible = !active.handlesToolsInternally && !active.isSourceTranslation
            // Only an explicitly controllable, tool-free writer can be stopped
            // before its first delta. A silent tool round may already own work.
            var generating = tools.isEmpty() && active.supportsIntelligenceRunControl && !active.handlesToolResultRecovery
            var redirected = false
            withAdmission(source, applied).takeWhile { event ->
                when (event) {
                    is ProviderEvent.TextDelta, is ProviderEvent.ThinkingDelta -> generating = true
                    is ProviderEvent.RequestConfigured -> if ((event.advertisedToolCount ?: 0) > 0) generating = false
                    is ProviderEvent.ToolCall, is ProviderEvent.ToolResult, is ProviderEvent.GatewayMetadataCaptured,
                    is ProviderEvent.GatewayProgressUpdate, is ProviderEvent.Failed, ProviderEvent.Completed -> interruptible = false
                    else -> Unit
                }
                redirected = interruptible &&
                    generating &&
                    (event == null || event is ProviderEvent.TextDelta || event is ProviderEvent.ThinkingDelta) &&
                    inbox.snapshot().size > applied
                !redirected
            }.filterNotNull().collect { event ->
                if (failed && event !is ProviderEvent.Usage) return@collect
                when (event) {
                    ProviderEvent.Completed -> completed = true
                    is ProviderEvent.Failed -> {
                        failed = true
                        emit(event)
                    }
                    is ProviderEvent.ToolCall -> {
                        toolCalled = true
                        emit(event)
                    }
                    is ProviderEvent.Usage -> {
                        // Private reviews have a separate ledger. Folding them into
                        // the visible answer can inflate its usage and lose the role.
                        if (event.advisoryRole != null) {
                            emit(event)
                        } else {
                            val previous = usage
                            if (previous?.invocationId != null && event.invocationId != null && previous.invocationId != event.invocationId) {
                                emit(previous)
                                usage = event.copy(cumulative = false)
                            } else {
                                usage = event.accumulatedAfter(previous)
                            }
                        }
                    }
                    is ProviderEvent.TextDelta -> {
                        answerTail.append(event.text)
                        if (answerTail.length > 6000) answerTail.delete(0, answerTail.length - 6000)
                        emit(event)
                    }
                    else -> emit(event)
                }
            }
            usage?.let { emit(it) }
            // Keep observed usage even when the provider throws before completion,
            // then propagate the original error to AgentRunner's bounded recovery.
            providerFailure?.let { throw it }
            if (failed || (!completed && !toolCalled && !redirected)) return@flow
            if (toolCalled) {
                // Return control so pending tools execute exactly once before a handoff.
                emit(ProviderEvent.Completed)
                return@flow
            }
            if (!redirected) inbox.awaitCountdown()
            if (inbox.snapshot().size <= applied) {
                inbox.close()
                // Closing joins admission, including any transaction already committing.
                if (inbox.snapshot().size <= applied) {
                    admissionClosed = true
                    emit(ProviderEvent.Completed)
                    return@flow
                }
            }
            // A formatting-only delta would make a silent round look like an
            // answer and incorrectly disable recovery after the follow-up handoff.
            if (answerTail.isNotEmpty()) emit(ProviderEvent.TextDelta("\n\n"))
        } while (true)
    }
}

/** The runner adds physical requests. Collapse repeated samples only within one request. */
private fun ProviderEvent.Usage.accumulatedAfter(prior: ProviderEvent.Usage?): ProviderEvent.Usage {
    if (prior == null) return copy(cumulative = false)
    fun count(previous: Int?, value: Int?): Int? = when {
        value == null -> previous
        cumulative -> maxOf(previous ?: 0, value)
        else -> ((previous ?: 0).toLong() + value).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
    return copy(
        inputTokens = count(prior.inputTokens, inputTokens),
        outputTokens = count(prior.outputTokens, outputTokens),
        totalTokens = count(prior.totalTokens, totalTokens),
        cumulative = false,
        decodeTokensPerSecond = decodeTokensPerSecond ?: prior.decodeTokensPerSecond,
        finishReason = finishReason ?: prior.finishReason,
        effectiveSettingsConfirmed = effectiveSettingsConfirmed || prior.effectiveSettingsConfirmed,
        retryDurationMs = retryDurationMs ?: prior.retryDurationMs,
        retryAttempts = retryAttempts ?: prior.retryAttempts,
        inputSource = if (inputTokens == null) prior.inputSource else inputSource,
        outputSource = if (outputTokens == null) prior.outputSource else outputSource,
        actualRuntime = actualRuntime ?: prior.actualRuntime,
        reasoningTokens = count(prior.reasoningTokens, reasoningTokens),
        writerObservationKey = writerObservationKey ?: prior.writerObservationKey,
        gatewayTiming = gatewayTiming ?: prior.gatewayTiming,
        reasoningControlReceipt = reasoningControlReceipt ?: prior.reasoningControlReceipt,
        gatewayProvenance = gatewayProvenance ?: prior.gatewayProvenance,
        gatewayDeliveryTiming = gatewayDeliveryTiming ?: prior.gatewayDeliveryTiming,
        providerResponseTiming = providerResponseTiming ?: prior.providerResponseTiming,
        invocationId = invocationId ?: prior.invocationId,
        gatewayRecovery = gatewayRecovery ?: prior.gatewayRecovery,
        cachedPromptTokens = count(prior.cachedPromptTokens, cachedPromptTokens),
        reportedCharge = reportedCharge ?: prior.reportedCharge
    )
}
