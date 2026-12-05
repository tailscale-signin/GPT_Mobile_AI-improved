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
    val reasoningControlsTruncated: Boolean = false
)

internal fun benchmarkFinalRepairKind(test: BenchmarkCase, original: BenchmarkSample, verifiedWorkflow: Boolean): String? {
    if (original.outcome != BenchmarkOutcome.FAILED || original.terminalReceived != true || original.answerTruncated || original.finishReason?.lowercase() in setOf("length", "max_tokens", "output_limit")) return null
    if (original.assistedOutcome?.deliveredAnswerMatches == true) return null
    val validation = original.validation ?: return null
    return when {
        test.category == "tools" && verifiedWorkflow && validation.factualCorrect == true && validation.formatCompliant == false -> "FORMAT"
        test.category == "speed" && validation.lengthCompliant == false && validation.factualCorrect != false && validation.formatCompliant != false -> "LENGTH"
        else -> null
    }
}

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
    var terminal = false
    var finish: String? = null
    var rejected = false
    var observed = false
    val reasoningControls = BenchmarkReasoningEvidenceCollector()
    fun snapshot(completed: Boolean, outcomeOverride: String? = null): BenchmarkFinalRepairReceipt {
        val text = answer.toString().trim()
        val clean = completed && terminal && !rejected && finish?.lowercase() !in setOf("length", "max_tokens", "output_limit")
        val passed = clean && if (kind == "FORMAT") text == expected else validBenchmarkSpeedAnswer(test, text)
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
            finishReason = finish,
            validation = validation,
            requestDispatched = true.takeIf { observed },
            inputTokenConfidence = benchmarkUsageConfidence(input),
            outputTokenConfidence = benchmarkUsageConfidence(output),
            reasoningControls = reasoningControls.observations,
            reasoningControlsTruncated = reasoningControls.truncated
        )
    }
    val instruction = if (kind == "FORMAT") {
        "The preceding workflow is verified. Correct only the final format: return the single confirmation code already present in your answer, without commentary, Markdown or another tool call."
    } else {
        "Rewrite the preceding answer once to satisfy the original word range and all original content requirements. Return only the revised answer. Do not call tools."
    }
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
                        input.accept(event.inputTokens, event.cumulative, event.inputSource, event.phase)
                        output.accept(event.outputTokens, event.cumulative, event.outputSource, event.phase)
                        reasoning.accept(event.reasoningTokens, event.cumulative, event.outputSource, event.phase)
                        finish = event.finishReason ?: finish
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
