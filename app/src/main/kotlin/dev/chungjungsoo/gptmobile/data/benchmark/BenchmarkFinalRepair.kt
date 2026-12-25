package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ProviderUsageCounter
import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/** A separate assisted observation. Its answer and latency never replace the strict sample. */
@Serializable
data class BenchmarkFinalRepairReceipt(
    val kind: String,
    val outcome: String,
    val sourceAnswerHash: String,
    val answer: String?,
    val answerHash: String?,
    val durationMs: Long,
    val inputTokens: Int?,
    val outputTokens: Int?,
    val reasoningTokens: Int?,
    val terminalReceived: Boolean,
    val finishReason: String?,
    val validation: BenchmarkValidationResult?,
    val requestDispatched: Boolean?,
    val inputTokenConfidence: String = "unknown",
    val outputTokenConfidence: String = "unknown",
    val modelRounds: Int = 1,
    val toolsAdvertised: Int = 0,
    val policy: String = "benchmark-assisted-final-repair-v1",
    val reasoningControls: List<BenchmarkReasoningControlEvidence> = emptyList(),
    val reasoningControlsTruncated: Boolean = false,
    val failureCode: String? = null,
    val answerChanged: Boolean? = null,
    val invocationUsageTracked: Boolean = false,
    val invocationUsage: List<BenchmarkInvocationUsage> = emptyList(),
    val invocationUsageTruncated: Boolean = false
)

internal fun benchmarkFinalRepairKind(test: BenchmarkCase, original: BenchmarkSample, verifiedWorkflow: Boolean): String? {
    if (original.outcome != BenchmarkOutcome.FAILED || original.terminalReceived != true || benchmarkAcceptanceOutputCutoff(original) != false) return null
    if (!benchmarkAcceptanceSuccessfulTransport(original) || !benchmarkRepairFinishAllowed(original.finishReason)) return null
    if (original.assistedOutcome?.deliveredAnswerMatches == true) return null
    val validation = original.validation ?: return null
    return when {
        test.category == "tools" && verifiedWorkflow && validation.factualCorrect == true && validation.formatCompliant == false -> "FORMAT"
        test.category == "speed" && validation.lengthCompliant == false && validation.factualCorrect != false && validation.formatCompliant != false -> "LENGTH"
        else -> null
    }
}

private val benchmarkRepairCutoffFinishes = setOf("length", "max_tokens", "output_limit")
private val benchmarkRejectedRepairFinishes = benchmarkRepairCutoffFinishes + setOf(
    "content_filter", "refusal", "blocked", "safety", "error", "failed", "incomplete",
    "canceled", "cancelled", "tool_calls", "function_call", "tool_use"
)

internal fun benchmarkRepairFinishAllowed(reason: String?): Boolean =
    reason == null || (reason.isNotBlank() && reason.trim().lowercase() !in benchmarkRejectedRepairFinishes)

/** One no-tools remote request, within the original deadline and round allowance. */
internal suspend fun benchmarkRepairFinalAnswer(
    test: BenchmarkCase,
    original: BenchmarkSample,
    expected: String,
    verifiedWorkflow: Boolean,
    remainingMs: Long,
    openSession: suspend (List<ConversationTurn>, List<AgentTool>) -> AgentProviderSession,
    now: () -> Long,
    onInterrupted: (BenchmarkFinalRepairReceipt) -> Unit = {}
): BenchmarkFinalRepairReceipt? {
    val kind = benchmarkFinalRepairKind(test, original, verifiedWorkflow) ?: return null
    if (remainingMs < 1_000) return null
    val source = original.canonicalAnswer ?: return null
    if (source.length > 16_384) return null
    val started = now()
    val answer = StringBuilder()
    val input = ProviderUsageCounter()
    val output = ProviderUsageCounter()
    val reasoning = ProviderUsageCounter()
    val invocationUsage = BenchmarkInvocationUsageCollector()
    var terminal = false
    var finish: String? = null
    var rejectedFinish: String? = null
    var rejected = false
    var observed = false
    val reasoningControls = BenchmarkReasoningEvidenceCollector()
    fun snapshot(completed: Boolean, outcomeOverride: String? = null): BenchmarkFinalRepairReceipt {
        val text = answer.toString().trim()
        val clean = completed && terminal && !rejected && benchmarkRepairFinishAllowed(finish)
        val passed = clean && if (kind == "FORMAT") text == expected else validBenchmarkSpeedAnswer(test, text)
        val changed = text.takeIf(String::isNotEmpty)?.let { benchmarkHash(it) != benchmarkHash(source.trim()) }
        val validation = text.takeIf { it.isNotEmpty() }?.let {
            benchmarkValidation(test, it, it, expected.takeIf { kind == "FORMAT" }, passed, verifiedWorkflow.takeIf { kind == "FORMAT" })
        }
        return BenchmarkFinalRepairReceipt(
            kind = kind,
            outcome = outcomeOverride ?: when {
                !completed -> "TIMED_OUT"
                passed -> "PASSED"
                else -> "FAILED"
            },
            sourceAnswerHash = benchmarkHash(source),
            answer = text.takeIf { it.isNotEmpty() },
            answerHash = text.takeIf { it.isNotEmpty() }?.let(::benchmarkHash),
            durationMs = (now() - started).coerceAtLeast(0),
            inputTokens = input.value?.toInt(),
            outputTokens = output.value?.toInt(),
            reasoningTokens = reasoning.value?.toInt(),
            terminalReceived = terminal,
            finishReason = rejectedFinish ?: finish,
            validation = validation,
            requestDispatched = true.takeIf { observed },
            inputTokenConfidence = benchmarkUsageConfidence(input),
            outputTokenConfidence = benchmarkUsageConfidence(output),
            policy = "benchmark-assisted-final-repair-v2",
            reasoningControls = reasoningControls.observations,
            reasoningControlsTruncated = reasoningControls.truncated,
            failureCode = "NO_PROGRESS_UNCHANGED_ANSWER".takeIf { clean && !passed && changed == false },
            answerChanged = changed,
            invocationUsageTracked = original.invocationUsageTracked,
            invocationUsage = if (original.invocationUsageTracked) invocationUsage.snapshot() else emptyList(),
            invocationUsageTruncated = original.invocationUsageTracked && invocationUsage.truncated
        )
    }
    val instruction = benchmarkFinalRepairInstruction(kind, original.validation)
    val completed = try {
        withTimeoutOrNull(minOf(remainingMs, 30_000)) {
            val turns = listOf(
                ConversationTurn(MessageV2(content = test.prompt, platformType = null), MessageV2(content = source, platformType = null), false),
                ConversationTurn(MessageV2(content = instruction, platformType = null), null, true)
            )
            val session = openSession(turns, emptyList())
            if (session.handlesToolsInternally) {
                rejected = true
                return@withTimeoutOrNull true
            }
            session.streamRound(emptyList(), emptyList()).collect { event ->
                when (event) {
                    is ProviderEvent.TextDelta -> {
                        observed = true
                        if (answer.length + event.text.length <= 32_768) answer.append(event.text) else rejected = true
                    }
                    is ProviderEvent.Usage -> {
                        observed = true
                        if (original.invocationUsageTracked) invocationUsage.accept(event)
                        if (event.advisoryRole == null) {
                            // Retain a primary rejected finish marker even if a later
                            // usage frame reports a different terminal reason.
                            if (!benchmarkRepairFinishAllowed(event.finishReason)) {
                                rejected = true
                                // A later explicit cutoff must not disappear behind an earlier
                                // rejected but non-cutoff marker in the retained receipt.
                                if (rejectedFinish == null || event.finishReason?.trim()?.lowercase() in benchmarkRepairCutoffFinishes) {
                                    rejectedFinish = event.finishReason
                                }
                            }
                            input.accept(event.inputTokens, event.cumulative, event.inputSource, event.phase)
                            output.accept(event.outputTokens, event.cumulative, event.outputSource, event.phase)
                            reasoning.accept(event.reasoningTokens, event.cumulative, event.outputSource, event.phase)
                        }
                        finish = benchmarkPrimaryFinishReason(finish, event)
                        benchmarkReasoningControlEvidence(event)?.let(reasoningControls::accept)
                    }
                    is ProviderEvent.RequestConfigured -> benchmarkReasoningControlEvidence(event)?.let(reasoningControls::accept)
                    is ProviderEvent.Completed -> {
                        observed = true
                        terminal = true
                    }
                    is ProviderEvent.Failed, is ProviderEvent.ToolCall, is ProviderEvent.ToolResult -> rejected = true
                    else -> Unit
                }
            }
            true
        } == true
    } catch (cancel: CancellationException) {
        onInterrupted(snapshot(false, "CANCELED"))
        throw cancel
    } catch (_: Exception) {
        rejected = true
        true
    }
    return snapshot(completed)
}

/** Feedback contains only measured public constraints, never an answer key or new allowance. */
internal fun benchmarkFinalRepairInstruction(kind: String, validation: BenchmarkValidationResult?): String =
    if (kind == "FORMAT") {
        "The preceding workflow is verified. Correct only the final format: return the single confirmation code already present in your answer, without commentary, Markdown or another tool call."
    } else {
        val count = validation?.observedWordCount
        val minimum = validation?.minimumWords
        val maximum = validation?.maximumWords
        val measured = if (count != null && count >= 0 && minimum != null && maximum != null && minimum in 1..10_000 && maximum in minimum..10_000) {
            val target = minimum + (maximum - minimum) / 2
            " The preceding answer contains $count words; the required range is $minimum to $maximum words. Aim for $target words, " +
                if (count < minimum) "adding at least ${minimum - count} useful words." else "removing at least ${(count - maximum).coerceAtLeast(0)} words without losing required content."
        } else {
            ""
        }
        "Rewrite the preceding answer once to satisfy the original word range and all original content requirements.$measured " +
            "Make a substantive revision; returning the same answer cannot repair the failure. Return only the revised answer. Do not call tools."
    }
