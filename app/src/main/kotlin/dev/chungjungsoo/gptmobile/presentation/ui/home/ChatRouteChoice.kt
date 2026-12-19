package dev.chungjungsoo.gptmobile.presentation.ui.home

import dev.chungjungsoo.gptmobile.data.agent.provider.ProviderRouteCapacity
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkMode
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkOutcome
import dev.chungjungsoo.gptmobile.data.benchmark.ScoreboardKind
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.network.FreeProviderPreflight
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailability
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityStatus
import dev.chungjungsoo.gptmobile.data.pricing.PriceFreshness
import dev.chungjungsoo.gptmobile.data.pricing.decimalRate
import java.math.BigDecimal

internal enum class ChatRouteChoice(val label: String) { AUTO("Auto"), FAST("Fast"), THINK("Think"), QUALITY("Quality"), RESEARCH("Research") }

internal data class QualityRouteEvidence(
    val score: Double,
    val benchmarkAt: Long,
    val plan: String,
    val suiteVersion: Int,
    val community: Boolean,
    val successfulTrials: Int,
    val observedTrials: Int,
    val comparisonKey: String
)

/** A configured profile's matching observation can inform a suggestion; it never grants route access. */
internal fun qualityRouteEvidence(profile: PlatformV2, insight: ProfileInsight?): QualityRouteEvidence? {
    if (insight == null || !insight.scoresLoaded || !insight.matches(profile)) return null
    val entry = insight.score ?: return null
    val run = entry.submission
    val age = insight.now - run.startedAt
    if (!entry.score.isFinite() ||
        entry.score !in 0.0..100.0 ||
        age !in 0L..(30L * 24 * 60 * 60_000) ||
        run.kind != ScoreboardKind.MODEL ||
        run.plan !in setOf(BenchmarkMode.QUICK, BenchmarkMode.FULL)
    ) {
        return null
    }
    val observed = run.trials.filter { it.outcome !in setOf(BenchmarkOutcome.SKIPPED, BenchmarkOutcome.CANCELED, BenchmarkOutcome.UNSUPPORTED) }
    val succeeded = observed.count { it.outcome == BenchmarkOutcome.PASSED }
    if (succeeded == 0) return null
    val comparison = listOf(run.plan.name, run.suiteVersion, run.measurementVersion, run.scoringVersion, run.comparisonContextHash, run.executionPolicy?.name, run.fixtureSetVersion, run.fixtureManifestHash).joinToString("|")
    return QualityRouteEvidence(entry.score, run.startedAt, run.plan.label, run.suiteVersion, insight.community, succeeded, observed.size, comparison)
}

private val researchRequest = Regex("""(?i)^\s*(?:please\s+)?(?:(?:do|run|conduct|perform|start)\s+(?:a\s+)?(?:deep|web|academic|literature)\s+(?:research|review|search)|research\b.{0,160}\b(?:sources|citations|papers)\b|(?:find|search for)\s+(?:current|recent|peer-reviewed)\s+(?:sources|papers|studies))""")
private val reasoningRequest = Regex("""(?i)\b(debug|diagnose|derive|prove|refactor|architect|trade-offs?|step[ -]by[ -]step|root cause|implement|migration plan)\b""")
private val quickRequest = Regex("""(?i)^\s*(?:please\s+)?(?:what (?:is|are)|define|translate|rephrase|spell|convert|who is|when (?:is|was)|hello|hi)\b""")

/** Local suggestion only. The user sees the mode and confirms the profile before any dispatch. */
internal fun routeForFirstMessage(text: String): ChatRouteChoice {
    if (text.isBlank()) return ChatRouteChoice.AUTO
    val opening = text.take(1024)
    return when {
        researchRequest.containsMatchIn(opening) -> ChatRouteChoice.RESEARCH
        text.length > 2000 || "```" in text || reasoningRequest.containsMatchIn(opening) -> ChatRouteChoice.THINK
        text.length <= 240 && quickRequest.containsMatchIn(opening) -> ChatRouteChoice.FAST
        else -> ChatRouteChoice.AUTO
    }
}

private data class Candidate(val profile: PlatformV2, val latency: Long?, val score: Double?, val price: BigDecimal?, val completionRate: Double?, val catalogContext: Int?, val demonstratedInput: Long, val qualityEvidence: QualityRouteEvidence?)

internal fun recommendedChatProfile(
    choice: ChatRouteChoice,
    eligible: List<PlatformV2>,
    insights: Map<String, ProfileInsight>,
    gateways: Map<String, GatewayAvailability>,
    requiresResearch: Boolean = choice == ChatRouteChoice.RESEARCH,
    profileAllowed: (PlatformV2) -> Boolean = { true },
    researchAllowed: (PlatformV2) -> Boolean
): PlatformV2? {
    val candidates = eligible.mapNotNull { profile ->
        if (!profile.enabled || profile.model.isBlank() || !profileAllowed(profile) || FreeProviderPreflight.check(profile) != null) return@mapNotNull null
        val gateway = gateways[profile.uid]
        if (gateway != null && !gateway.isOnline && gateway.status != GatewayAvailabilityStatus.NOT_GATEWAY) return@mapNotNull null
        if (requiresResearch && !researchAllowed(profile)) return@mapNotNull null
        val insight = insights[profile.uid]?.takeIf { it.matches(profile) }
        val samples = insight?.localRun?.samples
        val trials = insight?.score?.submission?.trials
        val passed = BenchmarkOutcome.PASSED
        val times = (samples?.filter { it.outcome == passed }?.mapNotNull { it.firstTextMs } ?: trials?.filter { it.outcome == passed }?.mapNotNull { it.firstTextMs }).orEmpty().filter { it > 0 }.sorted()
        val outcomes = (samples?.map { it.outcome } ?: trials?.map { it.outcome }).orEmpty()
            .filter { it !in setOf(BenchmarkOutcome.SKIPPED, BenchmarkOutcome.CANCELED, BenchmarkOutcome.UNSUPPORTED) }
        val rate = outcomes.takeIf { it.isNotEmpty() }?.let { it.count { outcome -> outcome == passed }.toDouble() / it.size }
        val input = samples?.filter { it.outcome == passed && !it.estimatedTokens }?.maxOfOrNull { it.inputTokens.toLong() }
            ?: trials?.filter { it.outcome == passed && !it.estimatedTokens }?.maxOfOrNull { it.inputTokens }
        val price = insight?.price?.takeIf {
            it.currency == "USD" && it.valid() && it.freshness(insight.now) == PriceFreshness.FRESH && !it.conditionalPricing && !it.routingReference
        }
        val tokenPrice = if (profile.compatibleType == ClientType.LITERT_LM) {
            BigDecimal.ZERO
        } else {
            price?.let {
                decimalRate(it.inputPerMillion)?.add(decimalRate(it.outputPerMillion))
            }
        }
        val medianLatency = if (times.isEmpty()) {
            null
        } else {
            val lower = times[(times.size - 1) / 2]
            lower + (times[times.size / 2] - lower) / 2
        }
        Candidate(profile, medianLatency, insight?.score?.score, tokenPrice, rate, ProviderRouteCapacity.context(profile), input ?: 0L, qualityRouteEvidence(profile, insight))
    }
    val ranked = if (choice == ChatRouteChoice.QUALITY) candidates.filter { it.qualityEvidence != null } else candidates
    // Scores from different workloads/protocols are not a common ranking scale.
    if (choice == ChatRouteChoice.QUALITY && ranked.map { it.qualityEvidence?.comparisonKey }.distinct().size != 1) return null
    val fallback = compareByDescending<Candidate> { it.profile.isFavorite }.thenBy { it.profile.name.lowercase() }.thenBy { it.profile.uid }
    val latency = compareBy<Candidate> { it.latency ?: Long.MAX_VALUE }
    val quality = compareByDescending<Candidate> { it.score ?: -1.0 }
    val cost = compareBy<Candidate> { it.price == null }.thenBy { it.price }
    val reliability = compareByDescending<Candidate> { it.completionRate ?: 0.5 }
    val inputRoom = compareByDescending<Candidate> { it.catalogContext ?: 0 }.thenByDescending { it.demonstratedInput }
    val order = when (choice) {
        ChatRouteChoice.AUTO -> reliability.then(quality).then(cost).then(latency)
        ChatRouteChoice.FAST -> latency.then(reliability).then(cost).then(quality)
        ChatRouteChoice.THINK -> compareByDescending<Candidate> { it.profile.reasoning }.then(reliability).then(quality).then(inputRoom).then(cost)
        ChatRouteChoice.QUALITY -> quality.then(reliability).then(latency).then(cost)
        ChatRouteChoice.RESEARCH -> reliability.then(quality).then(inputRoom).then(latency).then(cost)
    }
    return ranked.minWithOrNull(order.then(fallback))?.profile
}
