package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.RoundAnswerPresence
import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Model-stage fixture replay; neither live search nor physical UI delivery. */
internal data class BenchmarkInstantReplaySample(
    val runId: String,
    val repeatIndex: Int,
    val variant: BenchmarkInstantVariant,
    val fixtureDigest: String,
    val firstVisibleModelTextMs: Long?,
    val elapsedMs: Long,
    val outcome: String,
    val invocationIds: List<String>,
    val physicalRequestIds: List<String>
)

internal typealias BenchmarkInstantReplayOpen = suspend (
    List<ConversationTurn>,
    String,
    (String) -> Unit,
    (String) -> Unit
) -> AgentProviderSession

/** Explicit caller-owned campaign; no automatic dispatch or saved-profile mutation. */
internal suspend fun runInstantReplayCampaign(
    repository: ChatRepository,
    profile: PlatformV2,
    task: String,
    evidence: Map<String, String>,
    repeats: Int = 1,
    deadlineMillis: Long = 15_000L,
    startWithDual: Boolean = false,
    onSample: (BenchmarkInstantReplaySample) -> Unit = {}
): List<BenchmarkInstantReplaySample> {
    val frozen = profile.benchmarkSnapshot()
    return runInstantReplayTrials(task, evidence, repeats, deadlineMillis, startWithDual, onSample) { turns, runId, invocation, physical ->
        repository.openBenchmarkSession(frozen, turns, emptyList(), runId, "task", invocation, physical)
    }
}

internal suspend fun runInstantReplayTrials(
    task: String,
    evidence: Map<String, String>,
    repeats: Int,
    deadlineMillis: Long,
    startWithDual: Boolean,
    onSample: (BenchmarkInstantReplaySample) -> Unit = {},
    open: BenchmarkInstantReplayOpen
): List<BenchmarkInstantReplaySample> {
    require(repeats in 1..10 && deadlineMillis in 2_000L..60_000L)
    val records = evidence.toMap()
    val fixture = task + "\n\n" + records.values.joinToString("\n\n")
    val turns = listOf(ConversationTurn(MessageV2(content = fixture, platformType = null), null, true))
    val digest = benchmarkHash(fixture)
    BenchmarkInstantRaceControl(BenchmarkInstantVariant.SINGLE, task, records).validate(turns, "")
    val results = mutableListOf<BenchmarkInstantReplaySample>()
    for (repeat in 0 until repeats) {
        val dualFirst = startWithDual.xor(repeat % 2 == 1)
        val variants = if (dualFirst) {
            listOf(BenchmarkInstantVariant.DUAL, BenchmarkInstantVariant.SINGLE)
        } else {
            listOf(BenchmarkInstantVariant.SINGLE, BenchmarkInstantVariant.DUAL)
        }
        for (variant in variants) {
            currentCoroutineContext().ensureActive()
            val runId = UUID.randomUUID().toString()
            val invocations = ConcurrentHashMap.newKeySet<String>()
            val requests = ConcurrentHashMap.newKeySet<String>()
            val presence = RoundAnswerPresence()
            val started = System.nanoTime()
            fun elapsed() = (System.nanoTime() - started) / 1_000_000L
            var first: Long? = null
            var completed = false
            var failed = false
            val outcome = try {
                val settled = withTimeoutOrNull(deadlineMillis) {
                    withContext(
                        BenchmarkRequestContext(
                            executionPolicy = BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1,
                            requestDeadlineMs = deadlineMillis,
                            intelligenceEffort = IntelligenceEffort.INSTANT,
                            instantRaceControl = BenchmarkInstantRaceControl(variant, task, records)
                        )
                    ) {
                        val session = open(turns, runId, { if (it.isNotBlank()) invocations.add(it) }, { if (it.isNotBlank()) requests.add(it) })
                        session.streamRound(emptyList(), emptyList()).collect { event ->
                            when (event) {
                                is ProviderEvent.TextDelta -> {
                                    if (completed || event.lineage.origin != OutputOrigin.MODEL_TEXT) {
                                        failed = true
                                    } else {
                                        presence.accept(event.text)
                                        if (presence.hasAnswer && first == null) first = elapsed()
                                    }
                                }
                                ProviderEvent.Completed -> {
                                    if (completed) failed = true
                                    completed = true
                                }
                                is ProviderEvent.Usage -> {
                                    val finish = event.finishReason.orEmpty().lowercase(java.util.Locale.ROOT)
                                    if ("length" in finish || "max_token" in finish || "max_output" in finish || "filter" in finish) failed = true
                                }
                                is ProviderEvent.Failed, is ProviderEvent.ToolCall, is ProviderEvent.ToolResult, is ProviderEvent.CombinedAnswer -> failed = true
                                else -> Unit
                            }
                        }
                        presence.finish()
                        if (presence.hasAnswer && first == null) first = elapsed()
                        true
                    }
                }
                when {
                    settled != true -> "TIMEOUT"
                    completed && presence.hasAnswer && !failed && invocations.isNotEmpty() && requests.isNotEmpty() -> "COMPLETED"
                    completed && presence.hasAnswer && !failed -> "UNVERIFIED_DISPATCH"
                    else -> "FAILED"
                }
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
                "CANCELED_PROVIDER"
            } catch (_: Exception) {
                "FAILED"
            }
            val sample = BenchmarkInstantReplaySample(
                runId, repeat, variant, digest, first, elapsed(), outcome,
                invocations.sorted(), requests.sorted()
            )
            results += sample
            onSample(sample)
        }
    }
    return results
}
