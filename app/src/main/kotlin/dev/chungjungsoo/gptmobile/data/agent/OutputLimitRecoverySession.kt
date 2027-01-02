package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal enum class ContinuationTrigger { PROVIDER_OUTPUT_LIMIT, REQUESTED_LENGTH, STREAM_INTERRUPTED, RESTORED_DRAFT, NO_PROGRESS, REPETITIVE_OUTPUT, TOOL_REJECTION }

/** Bounded text-only continuations. Completed actions are evidence, never replayed. */
internal class OutputLimitRecoverySession(
    private var active: AgentProviderSession,
    private val maxContinuations: Int = 1,
    private val targetWords: Int? = null,
    private val recoverTransientFailures: Boolean = false,
    initialDraft: String = "",
    private val allowInternalToolRecovery: Boolean = false,
    private val continueEmptyOutput: Boolean = true,
    private var effectiveOutputCap: Int? = null,
    private val maxAnswerCharacters: Int = 1_048_576,
    private val combined: CombinedExecutionContext? = null,
    private val adaptToObservedOutput: Boolean = false,
    private val requestedRepetitionCharacters: Int = 0,
    private val saveProgress: suspend (draft: String, index: Int, outputCap: Int?, reason: String) -> Unit = { _, _, _, _ -> },
    private val onBoundary: (offset: Int, added: Int, usefulBytes: Int, elapsedMillis: Long?) -> Unit = { _, _, _, _ -> },
    private val onContinuationTrigger: (ContinuationTrigger) -> Unit = {},
    private val instantBudget: InstantAnswerBudget? = null,
    private val recoverReasoningOnly: Boolean = false,
    private val recoverRejectedSearchAnswer: Boolean = false,
    private val activeControlOwner: Boolean = true,
    private val continuation: suspend (String, List<AgentToolExchange>) -> AgentProviderSession
) : AgentProviderSession {
    private val initialControlSession = active
    private val controlEligibleAtEntry = initialDraft.isBlank() && combined == null && targetWords == null
    private var continuations = 0
    private var transientRetries = 0
    private var noProgressRetries = 0
    private var lowYieldLimitRounds = 0
    private val answer = StringBuilder(initialDraft)
    private val retainedCharacterLimit = maxAnswerCharacters.takeIf { it > 0 } ?: Int.MAX_VALUE
    private var continuationLimit = maxContinuations.coerceAtLeast(0)
    private var observedWordYield: Int? = null
    private var completedAnswerLength: Int? = null

    private fun visibleWords(): Int = if (combined == null) LongResponsePolicy.countWords(answer.toString()) else CombinedWordCounter.count(answer.toString())

    init {
        require(initialDraft.length <= retainedCharacterLimit) { "Saved answer exceeds the configured retention allowance; it was not truncated." }
    }

    private val restoredDraft = initialDraft.isNotBlank()
    private var resumePending = restoredDraft
    override val handlesToolsInternally: Boolean get() = active.handlesToolsInternally
    override val supportsIntelligenceRunControl: Boolean get() = controlEligibleAtEntry && initialControlSession.supportsIntelligenceRunControl && !handlesToolsInternally
    override val supportsAnswerOnlySynthesis: Boolean get() = controlEligibleAtEntry && initialControlSession.supportsAnswerOnlySynthesis && !handlesToolsInternally
    override val allowsControlJsonText: Boolean get() = active.allowsControlJsonText
    override val hasPreparedSearchEvidence: Boolean get() = active.hasPreparedSearchEvidence
    override val isSourceTranslation: Boolean get() = active.isSourceTranslation

    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
        if (kotlinx.coroutines.currentCoroutineContext()[AnswerOnlySynthesisScope] != null) {
            check(supportsAnswerOnlySynthesis && tools.isEmpty()) { "ANSWER_ONLY_SYNTHESIS_NOT_SUPPORTED" }
            emitAll(initialControlSession.streamRound(emptyList(), exchanges))
            return@flow
        }
        val control = kotlinx.coroutines.currentCoroutineContext()[IntelligenceRunRequestScope]
        if (activeControlOwner && control != null) {
            check(supportsIntelligenceRunControl && tools.isEmpty()) { "Active finalization requires the original supported no-tools route." }
            val prefix = answer.toString() + control.separator
            val remaining = retainedCharacterLimit - prefix.length
            if (remaining <= 0) {
                emit(ProviderEvent.Failed("The retained answer already occupies the accepted response buffer.", errorCode = "INTELLIGENCE_REVIEW_CAPACITY"))
                return@flow
            }
            // Reuse production continuation guards with zero further continuations.
            // The original primary session still owns accounting, authorization and transport.
            val bounded = OutputLimitRecoverySession(
                initialControlSession,
                maxContinuations = 0,
                recoverTransientFailures = false,
                continueEmptyOutput = false,
                effectiveOutputCap = effectiveOutputCap,
                maxAnswerCharacters = remaining,
                requestedRepetitionCharacters = requestedRepetitionCharacters,
                // The outer answer validator owns this revision's checkpoint. A failed
                // optional review cannot downgrade or overwrite the earlier valid answer.
                activeControlOwner = false
            ) { _, _ -> error("An active review cannot open an optional continuation.") }
            emitAll(bounded.streamRound(emptyList(), exchanges))
            return@flow
        }
        if (handlesToolsInternally && !allowInternalToolRecovery) {
            emitAll(guardInternalToolStream(tools, exchanges))
            return@flow
        }
        val evidence = exchanges // Re-admission decides fit; recovery must not silently replace completed evidence with snippets.
        if (resumePending) {
            resumePending = false
            emit(ProviderEvent.TextDelta(answer.toString(), dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.RETAINED_CONTENT)))
            if (continuationLimit == 0 || instantBudget?.acquire() == false) {
                saveProgress(answer.toString(), continuations, effectiveOutputCap, "PARTIAL")
                emit(ProviderEvent.Failed("OUTPUT_CONTINUATION_DISABLED: The saved answer is retained after 0 continuation requests; automatic continuation is disabled.", errorCode = "OUTPUT_CONTINUATION_DISABLED"))
                return@flow
            }
            onContinuationTrigger(ContinuationTrigger.RESTORED_DRAFT)
            active = try {
                continuation(answer.toString(), evidence)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    try {
                        saveProgress(answer.toString(), continuations, effectiveOutputCap, "CANCELLED")
                    } catch (saveFailure: Exception) {
                        cancelled.addSuppressed(saveFailure)
                    }
                }
                throw cancelled
            } catch (failure: Exception) {
                saveProgress(answer.toString(), continuations, effectiveOutputCap, "PARTIAL")
                emit(OutputContinuationFailure.opening(failure, ContinuationTrigger.RESTORED_DRAFT, answer.length, continuations + 1, effectiveOutputCap))
                return@flow
            }
            continuations = 1
        }
        var singleAttemptRepair = false
        var repairingReasoning = false
        while (true) {
            val continuing = continuations > 0 || transientRetries > 0
            var failure: ProviderEvent.Failed? = null
            var completed = false
            var reportedOutputTokens: Int? = null
            var reportedReasoningTokens: Int? = null
            var reportedFinishReason: String? = null
            var receivedToolResult = false
            var measuredHiddenCompletion: Int? = null
            val pendingCalls = mutableListOf<ProviderEvent.ToolCall>()
            val admission = ToolRoundAdmission()
            val segment = StringBuilder()
            val progress = ContinuationTextProgress(if (continuing) answer.toString() else "", requestedRepetitionCharacters)
            val textLineage = dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineageAccumulator()
            var savedCharacters = 0
            try {
                active.streamRound(if (continuing) emptyList() else tools, if (continuing) emptyList() else exchanges)
                    .stopAtUnknownGatewayOutcome().withAssistantTextMarkupGuard(validateSearchClaims = false)
                    .transformWhile { event ->
                        // Capture the breakdown before summing. A final total cannot
                        // certify an estimate or a different request's reasoning count.
                        if (event is ProviderEvent.Usage && event.advisoryRole == null && event.outputTokens != null) {
                            measuredHiddenCompletion = event.outputTokens.takeIf {
                                measuredUsageSource(event.outputSource, event.phase) && it == event.reasoningTokens
                            }
                        }
                        if (event is ProviderEvent.TextDelta) {
                            if (event.text.isNotEmpty()) textLineage.append(event.lineage)
                            val confirmed = progress.append(event.text)
                            if (confirmed.isNotEmpty()) emit(ProviderEvent.TextDelta(confirmed, textLineage.lineage))
                        } else {
                            if (event.isVisibleTextBoundary()) {
                                val confirmed = progress.flushBoundary()
                                if (confirmed.isNotEmpty()) emit(ProviderEvent.TextDelta(confirmed, textLineage.lineage))
                            }
                            emit(event)
                        }
                        // transformWhile cancels upstream collection and runs its cleanup.
                        // Ignoring later deltas would leave the same generation consuming tokens.
                        !progress.stopped
                    }.withSummedRequestUsage().collect { event ->
                        when (event) {
                            is ProviderEvent.ToolCall -> {
                                if (!admission.admit(event)) throw requireNotNull(admission.rejection)
                                if (continuing) failure = ProviderEvent.Failed("The continuation requested a tool despite tools being disabled. No action was repeated.") else pendingCalls += event
                            }
                            is ProviderEvent.ToolResult -> {
                                receivedToolResult = true
                                if (continuing) {
                                    failure = ProviderEvent.Failed("The continuation returned a tool result despite tools being disabled. No action was repeated.")
                                } else {
                                    emit(event)
                                }
                            }
                            is ProviderEvent.RequestConfigured -> {
                                effectiveOutputCap = listOfNotNull(event.effectiveOutputTokens, event.serializedOutputTokens, event.providerOutputCeiling)
                                    .filter { it > 0 }.minOrNull() ?: effectiveOutputCap
                                emit(event)
                            }
                            is ProviderEvent.Usage -> {
                                reportedReasoningTokens = event.reasoningTokens ?: reportedReasoningTokens
                                reportedOutputTokens = event.outputTokens ?: reportedOutputTokens
                                reportedFinishReason = event.finishReason ?: reportedFinishReason
                                emit(event)
                            }
                            is ProviderEvent.Failed -> failure = event
                            is ProviderEvent.TextDelta -> {
                                // Bound retained text, including misbehaving providers that ignore output caps.
                                check(answer.length.toLong() + segment.length + event.text.length <= retainedCharacterLimit) { "Response exceeded the safe continuation buffer. Partial output is saved." }
                                segment.append(event.text)
                                emit(event)
                                if (segment.length - savedCharacters >= 4096) {
                                    saveProgress(answer.toString() + segment, continuations, effectiveOutputCap, "WRITING")
                                    savedCharacters = segment.length
                                }
                            }
                            ProviderEvent.Completed -> completed = true
                            else -> emit(event)
                        }
                    }
                val finalText = progress.finish()
                check(answer.length.toLong() + segment.length + finalText.length <= retainedCharacterLimit) { "Response exceeded the safe continuation buffer. Partial output is saved." }
                if (finalText.isNotEmpty()) {
                    segment.append(finalText)
                    emit(ProviderEvent.TextDelta(finalText, textLineage.lineage))
                }
            } catch (failure: Exception) {
                // Preserve even a short, interrupted segment. Never emit from this catch: a
                // downstream collector failure must retain Flow exception transparency.
                val retained = answer.toString() + segment + progress.finish()
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    try {
                        saveProgress(retained, continuations, effectiveOutputCap, if (failure is kotlinx.coroutines.CancellationException) "CANCELLED" else "PARTIAL")
                    } catch (saveFailure: Exception) {
                        failure.addSuppressed(saveFailure)
                    }
                }
                throw failure
            }
            val novel = segment.toString()
            instantBudget?.observe(reportedOutputTokens, reportedReasoningTokens, ReplayUtf8.byteCount(novel).toInt())
            answer.append(novel)
            saveProgress(answer.toString(), continuations, effectiveOutputCap, "SEGMENT_COMMITTED")
            if (continuing) onBoundary(answer.length - novel.length, novel.length, ReplayUtf8.byteCount(novel).toInt(), instantBudget?.elapsedMillis)
            failure?.takeIf { GatewayOutcomeRecovery.requiresReconciliation(it.message, it.errorCode) }?.let { unresolved ->
                saveProgress(answer.toString(), continuations, effectiveOutputCap, if (answer.isNotEmpty()) "PARTIAL" else "FAILED")
                emit(unresolved.copy(errorCode = GatewayOutcomeRecovery.ERROR_CODE))
                return@flow
            }
            val limitFailure = failure?.let { it.transportComplete && it.errorCode == "OUTPUT_LIMIT" } == true ||
                failure?.let { dev.chungjungsoo.gptmobile.data.agent.tool.isProviderOutputLimitFailure(it.message) } == true ||
                reportedFinishReason?.lowercase() in setOf("length", "max_tokens", "output_limit") ||
                (pendingCalls.isEmpty() && LongResponsePolicy.unfinishedQueuedPacket(segment.toString(), reportedFinishReason, effectiveOutputCap))
            if (completed && !limitFailure && failure == null && !progress.stopped && pendingCalls.isEmpty() && answer.isNotBlank() && (!continuing || novel.isNotBlank())) completedAnswerLength = answer.length
            suspend fun retainedFailure(original: ProviderEvent.Failed) {
                val recovering = continuations > 0 || transientRetries > 0
                val earlierComplete = completedAnswerLength == answer.length && recovering
                if (completedAnswerLength != null && recovering) {
                    emit(ProviderEvent.Notice("The earlier answer is saved. Its additional continuation did not finish; any unmet length requirement still applies.", persistent = true))
                }
                val retained = if (earlierComplete) original.copy(transportComplete = true, errorCode = original.errorCode ?: "CONTINUATION_REQUIREMENT_UNMET") else original
                emit(if (recovering) OutputContinuationFailure.annotate(retained, answer.length, continuations + transientRetries, effectiveOutputCap) else retained)
            }
            // A length signal cannot override an explicit transport or authorization veto.
            val denied = failure?.takeIf {
                it.taskOutcome in setOf("BLOCKED", "WAITING_FOR_APPROVAL", "CONFIGURATION_INVALIDATED") ||
                    it.failureDetails?.get("requires_reconciliation") == JsonPrimitive(true) ||
                    it.failureDetails?.get("logical_continuation_allowed") == JsonPrimitive(false) ||
                    it.failureDetails?.get("request_replay_allowed") == JsonPrimitive(false)
            }
            if (limitFailure && denied != null) {
                saveProgress(answer.toString(), continuations, effectiveOutputCap, if (answer.isNotEmpty()) "PARTIAL" else "FAILED")
                retainedFailure(denied)
                return@flow
            }
            if (limitFailure && answer.isBlank() && !continueEmptyOutput) {
                // Only a completed, metered generation can prove that thinking spent the
                // entire allowance. Never infer this from a timeout, error text or silence.
                val exhausted = failure?.takeIf {
                    it.transportComplete &&
                        it.errorCode == "OUTPUT_LIMIT" &&
                        it.providerLimit == null &&
                        it.progressDeadline == null &&
                        it.taskOutcome == null &&
                        it.failureDetails?.get("command_outcome_unknown") != JsonPrimitive(true) &&
                        it.failureDetails?.get("remote_acceptance") != JsonPrimitive("UNKNOWN") &&
                        it.failureDetails?.get("dispatch_state") !in setOf(JsonPrimitive("UNKNOWN"), JsonPrimitive("UNKNOWN_OUTCOME")) &&
                        reportedFinishReason?.lowercase() in setOf("length", "max_tokens", "output_limit") &&
                        (reportedOutputTokens ?: 0) > 0 &&
                        reportedOutputTokens == measuredHiddenCompletion &&
                        reportedOutputTokens == reportedReasoningTokens
                }
                if (exhausted == null ||
                    !recoverReasoningOnly ||
                    continuing ||
                    continuationLimit == 0 ||
                    combined != null ||
                    isSourceTranslation ||
                    handlesToolsInternally ||
                    tools.isNotEmpty() ||
                    pendingCalls.isNotEmpty() ||
                    receivedToolResult
                ) {
                    saveProgress(answer.toString(), continuations, effectiveOutputCap, "FAILED")
                    emit(
                        exhausted?.copy(
                            message = "The model used its entire output allowance for reasoning. Reduce reasoning or raise the output limit.",
                            errorCode = "REASONING_BUDGET_EXHAUSTED"
                        ) ?: failure ?: ProviderEvent.Failed("The model reached its output limit without a visible answer. Check reasoning and output settings before retrying.", errorCode = "OUTPUT_LIMIT")
                    )
                    return@flow
                }
                repairingReasoning = true
                continuationLimit = 1
            }
            // A restored draft has already spent its first continuation request.
            // Stop if it produced no visible text instead of retrying the same draft.
            if (restoredDraft && continuations == 1 && novel.isBlank() && limitFailure) {
                saveProgress(answer.toString(), continuations, effectiveOutputCap, "PARTIAL")
                retainedFailure(ProviderEvent.Failed("OUTPUT_CONTINUATION_NO_PROGRESS: The saved answer received no new text.", errorCode = "OUTPUT_CONTINUATION_NO_PROGRESS"))
                return@flow
            }
            // Providers can omit usage on length-limited responses. The known request
            // cap still establishes the budget; absent usage must not disable the
            // visible-progress guard and fund repeated reasoning-only requests.
            val outputBudget = reportedOutputTokens ?: effectiveOutputCap ?: 0
            lowYieldLimitRounds = if (limitFailure && (outputBudget >= 1024 || answer.isBlank() || outputBudget > 0 && (reportedReasoningTokens ?: 0).toLong() * 4 >= outputBudget.toLong() * 3) && ReplayUtf8.byteCount(novel) <= 256) lowYieldLimitRounds + 1 else 0
            if (lowYieldLimitRounds >= 2) {
                saveProgress(answer.toString(), continuations, effectiveOutputCap, "PARTIAL")
                retainedFailure(ProviderEvent.Failed("OUTPUT_CONTINUATION_NO_VISIBLE_PROGRESS: Two output-limited requests produced negligible visible output. The partial answer and evidence are saved. Check the profile's reasoning and output settings before explicitly retrying."))
                return@flow
            }
            // A typed refusal of an optional tool after app search can still
            // produce an answer from the admitted sources. No tool request,
            // result, existing exchange or ambiguous dispatch may be replayed.
            val answerFromSources = recoverRejectedSearchAnswer &&
                !continuing &&
                !limitFailure &&
                !completed &&
                denied == null &&
                continuationLimit > 0 &&
                answer.isBlank() &&
                combined == null &&
                !handlesToolsInternally &&
                !handlesToolResultRecovery &&
                !isSourceTranslation &&
                initialControlSession.supportsAnswerOnlySynthesis &&
                initialControlSession.hasPreparedSearchEvidence &&
                pendingCalls.isEmpty() &&
                !receivedToolResult &&
                evidence.isEmpty() &&
                failure?.let { rejected ->
                    val details = rejected.failureDetails ?: return@let false
                    rejected.errorCode in setOf("tool_use_failed", "PROVIDER_PAYLOAD_ERROR", "TOOL_CHOICE_MISMATCH") &&
                        rejected.providerLimit == null &&
                        rejected.progressDeadline == null &&
                        rejected.taskOutcome == null &&
                        details["provider_tool_rejection"] == JsonPrimitive("TOOL_USE_FAILED") &&
                        details["rejected_tool_choice"] in setOf(JsonPrimitive("NONE"), JsonPrimitive("AUTO"), JsonPrimitive("OMITTED")) &&
                        details["command_outcome_unknown"] != JsonPrimitive(true) &&
                        details["remote_acceptance"] != JsonPrimitive("UNKNOWN") &&
                        details["dispatch_state"] !in setOf(JsonPrimitive("UNKNOWN"), JsonPrimitive("UNKNOWN_OUTCOME")) &&
                        details["resume_allowed"] != JsonPrimitive(false)
                } == true
            if (answerFromSources) continuationLimit = 1
            // A transport can close normally at the Flow boundary while omitting
            // both protocol terminals. Continue only a visible, tool-free prefix
            // once. Never hand provisional tool frames to the execution loop.
            var continueSilentClose = false
            if (!completed && failure == null && !limitFailure && !progress.stopped) {
                continueSilentClose = !continuing &&
                    recoverTransientFailures &&
                    continuationLimit > 0 &&
                    tools.isEmpty() &&
                    pendingCalls.isEmpty() &&
                    reportedFinishReason == null &&
                    combined == null &&
                    !handlesToolsInternally &&
                    !isSourceTranslation &&
                    initialControlSession.supportsAnswerOnlySynthesis &&
                    resumableAnswerPrefix(novel)
                failure = ProviderEvent.Failed(
                    "The provider closed the response without a completion marker. Any partial answer is saved.",
                    errorCode = "INCOMPLETE_PROVIDER_STREAM",
                    failureDetails = buildJsonObject {
                        put("failed_stage", "response_stream")
                        put("request_replay_allowed", false)
                        put("logical_continuation_allowed", continueSilentClose)
                    }
                )
            }
            val failedEvent = failure
            val transientProviderFailure = failedEvent != null &&
                !answerFromSources &&
                !singleAttemptRepair &&
                !repairingReasoning &&
                !limitFailure &&
                recoverTransientFailures &&
                // A watchdog expiry with no saved answer or evidence cannot resume anything.
                // Repeating it silently would multiply the same stalled prefill/queue wait.
                (failure?.progressDeadline == null || answer.isNotBlank() || evidence.isNotEmpty()) &&
                (tools.isEmpty() || continuing) &&
                pendingCalls.isEmpty() &&
                failedEvent.providerLimit == null &&
                failedEvent.taskOutcome !in setOf("BLOCKED", "WAITING_FOR_APPROVAL", "CONFIGURATION_INVALIDATED") &&
                failedEvent.failureDetails?.get("requires_reconciliation") != JsonPrimitive(true) &&
                failedEvent.failureDetails?.get("logical_continuation_allowed") != JsonPrimitive(false) &&
                failedEvent.failureDetails?.get("request_replay_allowed") != JsonPrimitive(false) &&
                (
                    isRecoverableStreamFailure(failedEvent.message) ||
                        failedEvent.errorCode in setOf("INCOMPLETE_PROVIDER_STREAM", "STREAM_INTERRUPTED") &&
                        (answer.isNotBlank() || evidence.isNotEmpty()) ||
                        failedEvent.progressDeadline?.deadline == "GENERATION_STALLED"
                    ) &&
                transientRetries < 2
            val transientFailure = continueSilentClose || transientProviderFailure
            if (failure != null && !limitFailure && !transientFailure && !answerFromSources) {
                saveProgress(answer.toString(), continuations, effectiveOutputCap, if (answer.isNotEmpty()) "PARTIAL" else "FAILED")
                retainedFailure(requireNotNull(failure))
                return@flow
            }
            val needsMore = if (combined == null) LongResponsePolicy.needsMore(answer.toString(), targetWords) else targetWords?.let { visibleWords() < it } == true
            val shortAnswer = completed && pendingCalls.isEmpty() && needsMore
            val noProgress = progress.stopped || (continuing && novel.isBlank() && !transientFailure && pendingCalls.isEmpty())
            // A successful but repeated/empty packet gets one text-only regeneration
            // within the existing request allowance. Provider failures retain their own
            // recovery policy; a second repetition cannot become an unbounded loop.
            val regenerateNoProgress = noProgress && !singleAttemptRepair && (completed || progress.stopped || limitFailure) && (failure == null || limitFailure) && pendingCalls.isEmpty() && noProgressRetries == 0 && continuations < continuationLimit && answer.length < retainedCharacterLimit
            if (noProgress && !regenerateNoProgress) {
                saveProgress(answer.toString(), continuations, effectiveOutputCap, "PARTIAL")
                retainedFailure(
                    ProviderEvent.Failed(
                        "OUTPUT_CONTINUATION_NO_PROGRESS: The provider returned repeated or no new answer text. The existing ${visibleWords()} words are saved; the answer was not restarted or duplicated.",
                        errorCode = "OUTPUT_CONTINUATION_NO_PROGRESS"
                    )
                )
                return@flow
            }
            if (!limitFailure && !shortAnswer && !transientFailure && !regenerateNoProgress && !answerFromSources) {
                pendingCalls.forEach { emit(it) }
                saveProgress(answer.toString(), continuations, effectiveOutputCap, if (completed) "COMPLETED" else "PARTIAL")
                if (completed) emit(ProviderEvent.Completed)
                return@flow
            }
            if (!singleAttemptRepair && !repairingReasoning && adaptToObservedOutput && continuationLimit > 0 && needsMore && novel.isNotBlank()) {
                val words = LongResponsePolicy.countWords(novel).takeIf { it > 0 }
                if (words != null) observedWordYield = minOf(observedWordYield ?: words, words)
                // The serialized cap and observed yield can be much lower than the profile's
                // advertised allowance. Fund the remaining requested work from what was
                // actually delivered instead of repeating a fixed two-request policy.
                val remaining = (requireNotNull(targetWords) - visibleWords()).coerceAtLeast(0)
                val basedOnYield = observedWordYield?.let { yield ->
                    ((remaining.toLong() + yield - 1) / yield + continuations + 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                } ?: 0
                continuationLimit = maxOf(continuationLimit, basedOnYield, LongResponsePolicy.continuationLimit(targetWords, effectiveOutputCap))
            }
            if ((!transientFailure && continuations >= continuationLimit) || answer.length >= retainedCharacterLimit || instantBudget?.acquire() == false) {
                saveProgress(answer.toString(), continuations, effectiveOutputCap, "PARTIAL")
                val reason = if (continuationLimit == 0) "OUTPUT_CONTINUATION_DISABLED" else "OUTPUT_CONTINUATION_BUDGET_EXHAUSTED"
                retainedFailure(
                    ProviderEvent.Failed(
                        "$reason: The response is incomplete after $continuations continuation requests (${visibleWords()} words" +
                            (targetWords?.let { " of approximately $it requested" } ?: "") + "). The partial answer and completed evidence are saved; no tool actions were repeated.",
                        errorCode = reason
                    )
                )
                return@flow
            }
            if (transientFailure) {
                transientRetries++
                emit(ProviderEvent.Notice("The response stream was interrupted. Retrying from saved output ($transientRetries/2).", false))
                kotlinx.coroutines.delay(transientRetries * 1000L)
            } else {
                continuations++
                if (regenerateNoProgress) noProgressRetries++
            }
            if (regenerateNoProgress) {
                emit(ProviderEvent.Notice(if (progress.repetitive) "Stopped a repetitive response. Trying the unfinished answer once from its saved useful text; completed actions will not repeat." else "The continuation added no new text. Regenerating the unfinished continuation once from the saved answer; completed actions will not repeat.", false))
            } else if (answerFromSources) {
                emit(ProviderEvent.Notice("The model could not use a tool. Writing from the sources already collected.", false))
            } else if (repairingReasoning) {
                emit(ProviderEvent.Notice("Reasoning used the entire output allowance. Requesting the answer once without tools.", false))
            } else if (!transientFailure) {
                emit(ProviderEvent.Notice("Continuing the response (part ${continuations + 1}) from the saved answer and completed evidence.", false))
            }
            val trigger = when {
                answerFromSources -> ContinuationTrigger.TOOL_REJECTION
                transientFailure -> ContinuationTrigger.STREAM_INTERRUPTED
                progress.repetitive -> ContinuationTrigger.REPETITIVE_OUTPUT
                regenerateNoProgress -> ContinuationTrigger.NO_PROGRESS
                limitFailure -> ContinuationTrigger.PROVIDER_OUTPUT_LIMIT
                else -> ContinuationTrigger.REQUESTED_LENGTH
            }
            // Recovery attempts do not create another attempt when their
            // provider immediately fails or returns no new answer.
            singleAttemptRepair = continueSilentClose || answerFromSources
            onContinuationTrigger(trigger)
            saveProgress(answer.toString(), continuations, effectiveOutputCap, trigger.name)
            active = try {
                continuation(answer.toString(), evidence)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    try {
                        saveProgress(answer.toString(), continuations, effectiveOutputCap, "CANCELLED")
                    } catch (saveFailure: Exception) {
                        cancelled.addSuppressed(saveFailure)
                    }
                }
                throw cancelled
            } catch (failure: Exception) {
                saveProgress(answer.toString(), continuations, effectiveOutputCap, "PARTIAL")
                retainedFailure(OutputContinuationFailure.opening(failure, trigger, answer.length, continuations + transientRetries, effectiveOutputCap))
                return@flow
            }
        }
    }

    private fun resumableAnswerPrefix(text: String): Boolean {
        val presence = RoundAnswerPresence()
        presence.accept(text)
        // A pending marker or open progress tag would hide the continuation.
        return presence.hasAnswer && !presence.finish()
    }

    /** Guard model text without changing the internal session's live tool protocol or replaying it. */
    private fun guardInternalToolStream(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
        val progress = ContinuationTextProgress(requestedRepetitionCharacters = requestedRepetitionCharacters)
        val lineage = dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineageAccumulator()
        val retained = StringBuilder()
        var completed = false
        var failed = false
        try {
            active.streamRound(tools, exchanges).stopAtUnknownGatewayOutcome().withAssistantTextMarkupGuard(validateSearchClaims = false)
                .transformWhile { event ->
                    if (event is ProviderEvent.TextDelta) {
                        if (event.text.isNotEmpty()) lineage.append(event.lineage)
                        val confirmed = progress.append(event.text)
                        if (confirmed.isNotEmpty()) emit(ProviderEvent.TextDelta(confirmed, lineage.lineage))
                    } else {
                        if (event.isVisibleTextBoundary()) {
                            val confirmed = progress.flushBoundary()
                            if (confirmed.isNotEmpty()) emit(ProviderEvent.TextDelta(confirmed, lineage.lineage))
                        }
                        emit(event)
                    }
                    !progress.stopped
                }.withSummedRequestUsage().collect { event ->
                    when (event) {
                        is ProviderEvent.TextDelta -> {
                            check(retained.length.toLong() + event.text.length <= retainedCharacterLimit) { "Response exceeded the safe continuation buffer. Partial output is saved." }
                            retained.append(event.text)
                            emit(event)
                        }
                        ProviderEvent.Completed -> completed = true
                        is ProviderEvent.Failed -> {
                            val finalText = progress.finish()
                            check(retained.length.toLong() + finalText.length <= retainedCharacterLimit) { "Response exceeded the safe continuation buffer. Partial output is saved." }
                            if (finalText.isNotEmpty()) {
                                retained.append(finalText)
                                emit(ProviderEvent.TextDelta(finalText, lineage.lineage))
                            }
                            failed = true
                            emit(event)
                        }
                        else -> emit(event)
                    }
                }
            val finalText = progress.finish()
            check(retained.length.toLong() + finalText.length <= retainedCharacterLimit) { "Response exceeded the safe continuation buffer. Partial output is saved." }
            if (finalText.isNotEmpty()) {
                retained.append(finalText)
                emit(ProviderEvent.TextDelta(finalText, lineage.lineage))
            }
        } catch (failure: Exception) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                try {
                    saveProgress(retained.toString() + progress.finish(), continuations, effectiveOutputCap, if (failure is kotlinx.coroutines.CancellationException) "CANCELLED" else "PARTIAL")
                } catch (saveFailure: Exception) {
                    failure.addSuppressed(saveFailure)
                }
            }
            throw failure
        }
        if (progress.stopped && !failed) {
            saveProgress(retained.toString(), continuations, effectiveOutputCap, "PARTIAL")
            emit(ProviderEvent.Failed("OUTPUT_CONTINUATION_NO_PROGRESS: Repetitive model output was stopped. The useful answer and completed tool evidence are retained; the internally managed tool session was not replayed.", errorCode = "OUTPUT_CONTINUATION_NO_PROGRESS"))
        } else if (completed && !failed) {
            emit(ProviderEvent.Completed)
        }
    }
}

/** Usage and transport progress remain observations within the current text segment. */
private fun ProviderEvent.isVisibleTextBoundary(): Boolean = when (this) {
    is ProviderEvent.ToolCall, is ProviderEvent.ToolResult -> true
    is ProviderEvent.ThinkingDelta -> text.isNotEmpty()
    is ProviderEvent.Notice -> message.isNotEmpty()
    else -> false
}

/** Remove literal restart/overlap without guessing that similar but distinct facts are duplicates. */
internal fun continuationSuffix(previous: String, next: String): String {
    if (next.isBlank()) return ""
    val trimmed = next.trim()
    if (trimmed == previous.trim() || (trimmed.length >= 20 && trimmed in previous)) return ""
    // Prefix-function matching is linear even for long, repetitive model output.
    val prefix = IntArray(next.length)
    for (index in 1 until next.length) {
        var matched = prefix[index - 1]
        while (matched > 0 && next[index] != next[matched]) matched = prefix[matched - 1]
        if (next[index] == next[matched]) matched++
        prefix[index] = matched
    }
    var overlap = 0
    for (index in (previous.length - next.length).coerceAtLeast(0) until previous.length) {
        if (overlap == next.length) overlap = prefix[overlap - 1]
        while (overlap > 0 && previous[index] != next[overlap]) overlap = prefix[overlap - 1]
        if (previous[index] == next[overlap]) overlap++
    }
    return if (overlap >= 20) next.substring(overlap) else next
}

/** Convert cumulative provider snapshots into one additive usage event per request. */
internal fun Flow<ProviderEvent>.withSummedRequestUsage(): Flow<ProviderEvent> = flow {
    val input = ProviderUsageCounter()
    val output = ProviderUsageCounter()
    val total = ProviderUsageCounter()
    var reasoning: Int? = null
    var speed: Double? = null
    var metadata: ProviderEvent.Usage? = null
    fun add(previous: Int?, value: Int, cumulative: Boolean): Int =
        if (cumulative) maxOf(previous ?: 0, value) else ((previous ?: 0).toLong() + value).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    collect { event ->
        if (event is ProviderEvent.Usage && event.advisoryRole == null) {
            val previous = metadata
            metadata = event.copy(
                finishReason = event.finishReason ?: previous?.finishReason,
                retryDurationMs = event.retryDurationMs ?: previous?.retryDurationMs,
                retryAttempts = event.retryAttempts ?: previous?.retryAttempts,
                actualRuntime = event.actualRuntime ?: previous?.actualRuntime,
                writerObservationKey = event.writerObservationKey ?: previous?.writerObservationKey,
                effectiveSettingsConfirmed = event.effectiveSettingsConfirmed || previous?.effectiveSettingsConfirmed == true
            )
            input.accept(event.inputTokens, event.cumulative, event.inputSource, event.phase)
            output.accept(event.outputTokens, event.cumulative, event.outputSource, event.phase)
            total.accept(event.totalTokens, event.cumulative, if (measuredUsageSource(event.inputSource, event.phase) && measuredUsageSource(event.outputSource, event.phase)) "mixed_reported" else "estimated", event.phase)
            event.reasoningTokens?.let { reasoning = add(reasoning, it, event.cumulative) }
            event.decodeTokensPerSecond?.let { speed = it }
        } else {
            emit(event)
        }
    }
    metadata?.let { last ->
        emit(
            last.copy(
                inputTokens = input.value?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt(),
                outputTokens = output.value?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt(),
                totalTokens = total.value?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt(),
                inputSource = input.source,
                outputSource = output.source,
                phase = if (listOf(input, output, total).filter { it.value != null }.all { it.phase == ProviderUsagePhase.FINAL }) ProviderUsagePhase.FINAL else ProviderUsagePhase.INTERIM,
                cumulative = false, decodeTokensPerSecond = speed, reasoningTokens = reasoning
            )
        )
    }
}
