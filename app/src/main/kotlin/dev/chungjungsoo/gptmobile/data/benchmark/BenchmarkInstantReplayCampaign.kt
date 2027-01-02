package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation
import dev.chungjungsoo.gptmobile.data.accounting.RunTokenUsage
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/** Model-stage fixture replay; neither live search nor physical UI delivery. */
@Serializable
internal data class BenchmarkInstantReplaySample(
    val runId: String,
    val repeatIndex: Int,
    val variant: BenchmarkInstantVariant,
    val fixtureDigest: String,
    val firstVisibleModelTextMs: Long?,
    val elapsedMs: Long,
    val outcome: String,
    val invocationIds: List<String>,
    val physicalRequestIds: List<String>,
    val fixtureMarkerAndCitationMatched: Boolean? = null,
    val usage: BenchmarkInstantReplayUsage? = null,
    val raceEvents: List<String>? = null
)

@Serializable
internal data class BenchmarkInstantReplayUsage(
    val retainedInvocations: Int,
    val inventoryComplete: Boolean,
    val unmeasuredInvocations: Int,
    val measuredSubtotalTokens: Int?,
    val totalTokens: Int?,
    val canceledInvocations: Int,
    val canceledTotalTokens: Int?
)

/** A complete callback inventory and matching terminal ledger rows are both
 * needed for a total. Never interpret an absent or running row as zero usage. */
internal fun BenchmarkInstantReplaySample.withLedgerUsage(
    records: List<ModelInvocation>,
    provider: String,
    model: String,
    profileUid: String
): BenchmarkInstantReplaySample {
    val scoped = records.filter {
        it.parentRunId == runId &&
            it.turnKey == runId &&
            it.provider == provider &&
            it.model == model &&
            it.profileUid == profileUid
    }
    val ids = scoped.map { it.id }.toSet()
    val terminal = scoped.filter { it.status != "RUNNING" }
    val complete = invocationIds.isNotEmpty() &&
        invocationIds.size == invocationIds.toSet().size &&
        scoped.size == records.size &&
        scoped.size == ids.size &&
        ids == invocationIds.toSet() &&
        terminal.size == scoped.size
    val measured = terminal.takeIf { it.isNotEmpty() }?.let(RunTokenUsage::from)
    val canceled = terminal.filter { it.status in setOf("CANCELED", "INTERRUPTED") }
    val canceledUsage = canceled.takeIf { it.isNotEmpty() }?.let(RunTokenUsage::from)
    return copy(
        usage = BenchmarkInstantReplayUsage(
            retainedInvocations = scoped.size,
            inventoryComplete = complete,
            unmeasuredInvocations = (measured?.unmeasuredInvocations ?: 0) +
                (invocationIds.toSet() - ids).size + scoped.size - terminal.size,
            measuredSubtotalTokens = measured?.measuredSubtotalTokens,
            totalTokens = measured?.totalTokens.takeIf { complete },
            canceledInvocations = canceled.size,
            canceledTotalTokens = if (complete && canceled.isEmpty()) 0 else canceledUsage?.totalTokens.takeIf { complete }
        )
    )
}

/** Restrict the on-device comparison to matching, completed, fixture-qualified pairs. */
internal fun BenchmarkInstantReplayExport.qualifiedPairs(): List<Pair<BenchmarkInstantReplaySample, BenchmarkInstantReplaySample>> {
    val runs = samples.map { it.runId }
    val invocations = samples.flatMap { it.invocationIds }
    val requests = samples.flatMap { it.physicalRequestIds }
    if (plannedTrials !in 2..20 ||
        plannedTrials % 2 != 0 ||
        samples.size > plannedTrials ||
        complete != (samples.size == plannedTrials) ||
        samples.map { it.fixtureDigest }.distinct().size != 1 ||
        samples.any { it.fixtureDigest.isBlank() || it.repeatIndex !in 0 until plannedTrials / 2 } ||
        runs.any(String::isBlank) ||
        runs.distinct().size != runs.size ||
        invocations.any(String::isBlank) ||
        invocations.distinct().size != invocations.size ||
        requests.any(String::isBlank) ||
        requests.distinct().size != requests.size ||
        samples.map { it.repeatIndex to it.variant }.distinct().size != samples.size
    ) {
        return emptyList()
    }
    return samples.groupBy { it.repeatIndex }.values.mapNotNull { pair ->
        val unqualified = pair.any {
            it.outcome != "COMPLETED" ||
                it.fixtureMarkerAndCitationMatched != true ||
                it.firstVisibleModelTextMs == null ||
                it.firstVisibleModelTextMs !in 0L..it.elapsedMs ||
                it.invocationIds.isEmpty() ||
                it.physicalRequestIds.isEmpty()
        }
        if (pair.size != 2 || unqualified) {
            return@mapNotNull null
        }
        val single = pair.singleOrNull { it.variant == BenchmarkInstantVariant.SINGLE } ?: return@mapNotNull null
        val dual = pair.singleOrNull { it.variant == BenchmarkInstantVariant.DUAL } ?: return@mapNotNull null
        single to dual
    }
}

/** Public fictional fixture; no private chat, prompt, API key or raw answer is exported. */
internal object InstantReplayDiagnosticFixture {
    const val TASK = "Latest news in Toronto"
    const val URL = "https://example.org/instant-replay-fixture"
    const val MARKER = "ORION-742"
    val evidence: Map<String, String> = mapOf(
        URL to "Fictional benchmark bulletin (not actual news). The only supported update is the fictional Orion exhibit reference code $MARKER. Answer in one short sentence using only this bulletin and cite its exact source: $URL"
    )
    fun matches(answer: String): Boolean {
        val visible = dev.chungjungsoo.gptmobile.data.conversation.AnswerProjection.text(
            dev.chungjungsoo.gptmobile.data.agent.PublicProgressParser.answerBody(answer)
        )
        return visible.contains(MARKER) &&
            visible.contains("]($URL)") &&
            dev.chungjungsoo.gptmobile.data.agent.CitationLinks.observedIn(visible) == setOf(URL)
    }
}

@Serializable
internal data class BenchmarkInstantReplayExport(
    val campaignId: String,
    val appCommit: String,
    val provider: String,
    val model: String,
    val profileDigest: String,
    val plannedTrials: Int,
    val samples: List<BenchmarkInstantReplaySample>,
    val format: String = "gptmobile.instant-replay.v1",
    val evidenceScope: String = "FIXTURE_REPLAY",
    val complete: Boolean = samples.size == plannedTrials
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
            val runId = "benchmark-instant-" + UUID.randomUUID().toString()
            val raceControl = BenchmarkInstantRaceControl(variant, task, records)
            val invocations = ConcurrentHashMap.newKeySet<String>()
            val requests = ConcurrentHashMap.newKeySet<String>()
            val presence = RoundAnswerPresence()
            val gradeFixture = task == InstantReplayDiagnosticFixture.TASK && records == InstantReplayDiagnosticFixture.evidence
            val answerForGrade = StringBuilder()
            var gradeOverflow = false
            val started = System.nanoTime()
            fun elapsed() = (System.nanoTime() - started) / 1_000_000L
            var first: Long? = null
            var completed = false
            var failed = false
            var interruption: CancellationException? = null
            val outcome = try {
                val settled = withTimeoutOrNull(deadlineMillis) {
                    withContext(
                        BenchmarkRequestContext(
                            executionPolicy = BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1,
                            requestDeadlineMs = deadlineMillis,
                            intelligenceEffort = IntelligenceEffort.INSTANT,
                            instantRaceControl = raceControl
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
                                        if (gradeFixture && !gradeOverflow) {
                                            if (event.text.length > 4_096 - answerForGrade.length) {
                                                gradeOverflow = true
                                            } else {
                                                answerForGrade.append(event.text)
                                            }
                                        }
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
            } catch (canceled: CancellationException) {
                if (!currentCoroutineContext().isActive) {
                    // The provider may have already consumed tokens. Retain the
                    // interrupted trial before propagating campaign cancellation.
                    interruption = canceled
                    "INTERRUPTED"
                } else {
                    "CANCELED_PROVIDER"
                }
            } catch (_: Exception) {
                "FAILED"
            }
            val sample = BenchmarkInstantReplaySample(
                runId, repeat, variant, digest, first, elapsed(), outcome,
                invocations.sorted(), requests.sorted(),
                if (gradeFixture) outcome == "COMPLETED" && !gradeOverflow && InstantReplayDiagnosticFixture.matches(answerForGrade.toString()) else null,
                raceEvents = raceControl.raceTrace()
            )
            results += sample
            if (interruption != null) {
                try {
                    onSample(sample)
                } finally {
                    throw requireNotNull(interruption)
                }
            }
            onSample(sample)
        }
    }
    return results
}
