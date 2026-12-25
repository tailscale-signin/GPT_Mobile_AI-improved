package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.context.EffectiveOutputAllowance
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

internal const val BENCHMARK_OUTPUT_FIXED_POLICY = "benchmark-output-fixed-v1"
internal const val BENCHMARK_VISIBLE_ANSWER_POLICY = "benchmark-visible-answer-v2"
internal const val BENCHMARK_OUTPUT_BUDGET_EXHAUSTED = "OUTPUT_BUDGET_EXHAUSTED"
internal const val BENCHMARK_VISIBLE_READINESS = "workload:visible-answer"
internal const val BENCHMARK_ENGINEERING_READINESS = "workload:engineering-chain"
internal const val BENCHMARK_VISIBLE_READINESS_MAX_ADJUSTMENTS = 3
internal const val BENCHMARK_WORKLOAD_READINESS_POLICY = "benchmark-workload-readiness-v5"

/** An explicit planning envelope, never a tokenizer measurement or a claim that reasoning was disabled. */
@Serializable
data class BenchmarkOutputBudgetDecision(
    val policy: String,
    val category: String,
    val outputTokens: Int,
    val visibleAnswerReserveTokens: Int,
    val reasoningReserveTokens: Int,
    val ceilingTokens: Int,
    val binding: String,
    val source: String,
    val reasoningMandatory: Boolean? = null,
    val advertisedReasoningEfforts: List<String> = emptyList(),
    val catalogObservedAtMillis: Long? = null,
    val previousOutputTokens: Int? = null,
    val sourceProbeId: String? = null,
    val estimateBasis: String = "English fixture maximum 220 words; conservative four-token-per-word planning envelope, not measured tokens",
    val minimumObservedReasoning: Int? = null,
    val maximumObservedReasoning: Int? = null
) {
    val feasible: Boolean get() = visibleAnswerReserveTokens > 0 &&
        reasoningReserveTokens >= 0 &&
        (reasoningMandatory != true || reasoningReserveTokens > 0) &&
        visibleAnswerReserveTokens.toLong() + reasoningReserveTokens <= outputTokens &&
        outputTokens <= ceilingTokens
}

internal fun benchmarkOutputBudgetPolicy(suiteVersion: Int): String =
    if (suiteVersion >= 16) BENCHMARK_VISIBLE_ANSWER_POLICY else BENCHMARK_OUTPUT_FIXED_POLICY

/** Use the existing application default as the unknown-route ceiling; explicit limits can only reduce it. */
internal fun benchmarkOutputBudget(profile: PlatformV2, category: String, policy: String): BenchmarkOutputBudgetDecision? {
    if (policy != BENCHMARK_VISIBLE_ANSWER_POLICY || category != "speed") return null
    val limits = OpenRouterCatalogLimits.forRequest(profile.compatibleType.name, profile.apiUrl, profile.model.removeSuffix(":batch"), profile.openRouterRouting)
    val visible = 220 * 4
    val configuredProviderCap = profile.openRouterRouting?.takeIf { profile.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.OPENROUTER }?.let { raw ->
        runCatching { ((Json.parseToJsonElement(raw) as? JsonObject)?.get("max_tokens") as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 } }.getOrNull()
    }
    val ceiling = minOf(
        EffectiveOutputAllowance.DEFAULT_TOKENS.toInt(),
        profile.maxTokens?.takeIf { it > 0 } ?: Int.MAX_VALUE,
        configuredProviderCap ?: Int.MAX_VALUE,
        limits?.output?.takeIf { it > 0 } ?: Int.MAX_VALUE
    )
    // Mandatory reasoning gets an explicit initial reserve. Unknown control support is
    // qualified with a separate canary; a boolean profile preference is not compliance.
    val reasoning = if (limits?.reasoningMandatory == true) minOf(visible, (ceiling - visible).coerceAtLeast(0)) else 0
    val binding = benchmarkHash(listOf(policy, profile.compatibleType.name, profile.model, profile.apiUrl, profile.openRouterRouting, profile.maxTokens, profile.reasoning, limits?.context, limits?.output, limits?.reasoningMandatory, limits?.reasoningEfforts?.sorted()).joinToString("\u0000"))
    return BenchmarkOutputBudgetDecision(
        policy, category, minOf(maxOf(benchmarkCompletionBudget(profile, category), visible + reasoning), ceiling), visible, reasoning, ceiling, binding,
        if (reasoning > 0) "visible-envelope-and-advertised-mandatory-reasoning" else "visible-envelope-requires-workload-canary",
        limits?.reasoningMandatory, limits?.reasoningEfforts?.sorted().orEmpty(), limits?.observedAtMillis
    )
}

/** Revalidate a retained plan against current model/route/limits before every physical session. */
internal fun benchmarkRequestOutputBudget(profile: PlatformV2, category: String, request: BenchmarkRequestContext): BenchmarkOutputBudgetDecision? {
    if (request.executionPolicy == BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1) return null
    val current = benchmarkOutputBudget(profile, category, request.outputBudgetPolicy) ?: return null
    val retained = request.outputBudget ?: current
    if (retained.policy != current.policy ||
        retained.category != current.category ||
        retained.binding != current.binding ||
        retained.ceilingTokens != current.ceilingTokens ||
        retained.visibleAnswerReserveTokens != current.visibleAnswerReserveTokens ||
        retained.reasoningMandatory != current.reasoningMandatory ||
        retained.reasoningReserveTokens < current.reasoningReserveTokens ||
        (current.feasible && !retained.feasible) ||
        retained.outputTokens !in current.outputTokens..current.ceilingTokens
    ) {
        throw BenchmarkProviderFailureException("The benchmark output budget no longer matches this model, route or limit. Run fresh workload qualification.", "BENCHMARK_OUTPUT_BUDGET_IDENTITY_CHANGED")
    }
    if (!retained.feasible) throw BenchmarkUnsupportedConfigurationException("The configured output ceiling cannot reserve the visible answer and any advertised mandatory reasoning required by this workload. Increase the explicit limit or choose a compatible profile; no generation was sent.")
    return retained
}

/**
 * A fresh, independently retired readiness attempt may supply measured reasoning debt.
 * Full qualification owns the retry ordinal; the default remains one adjustment for callers
 * without a qualification ledger. No scored attempt, unsafe handoff or reused observation
 * authorizes a retry. The final bounded probe may use remaining capacity within the original cap.
 */
internal fun benchmarkObservedOutputBudget(
    current: BenchmarkOutputBudgetDecision,
    probe: BenchmarkSample,
    adjustment: Int = 1,
    priorProbeIds: Set<String> = emptySet(),
    priorPhysicalIdentities: Set<Pair<String, String>> = emptySet()
): BenchmarkOutputBudgetDecision? {
    if (current.policy != BENCHMARK_VISIBLE_ANSWER_POLICY ||
        !current.feasible ||
        adjustment !in 1..BENCHMARK_VISIBLE_READINESS_MAX_ADJUSTMENTS ||
        (adjustment == 1) != (current.previousOutputTokens == null) ||
        probe.category != current.category ||
        !probe.remoteOutputBudgetRetired() ||
        probe.readinessTransportAmbiguous()
    ) {
        return null
    }
    // A reported effective allowance from a different request envelope cannot
    // qualify this stage. Older observations may omit the allowance; do not
    // treat that omission as proof that the provider honored the planned cap.
    if (probe.outputBudgetPolicy?.let { it != current.policy } == true ||
        probe.effectiveRequestOutputTokens?.let { it != current.outputTokens } == true ||
        (probe.effectiveRequestOutputTokens == null && probe.requestedOutputTokens?.let { it != current.outputTokens } == true)
    ) {
        return null
    }
    val probeId = probe.attemptId ?: probe.testId
    if (probeId.isBlank() || probeId == current.sourceProbeId || probeId in priorProbeIds) return null
    if (probe.readinessPhysicalIdentities().any { it in priorPhysicalIdentities }) return null
    val reasoning = probe.reasoningTokens?.takeIf { it > 0 && probe.reasoningTokenConfidence == "final_reported" } ?: return null
    // An observed debt outside the admitted envelope is not evidence for
    // increasing that same envelope. Preserve the failed probe for diagnostics.
    if (reasoning > current.outputTokens) return null
    // The persisted count is non-null: zero with unknown provenance is the
    // representation of missing usage, not a provider-reported zero.
    val outputUsageMissing = probe.outputTokens == 0 &&
        probe.estimatedTokens &&
        probe.outputTokenConfidence == "unknown" &&
        probe.outputTokenSource == "unknown"
    if (!outputUsageMissing && probe.outputTokens !in reasoning..current.outputTokens) return null
    val round = probe.rounds.singleOrNull()
    if (round?.reasoningTokenConfidence == "final_reported" && round.reasoningTokens != reasoning) return null
    if (round?.outputTokenConfidence == "final_reported") {
        if (round.outputTokens !in reasoning..current.outputTokens) return null
        if (probe.outputTokenConfidence == "final_reported" && round.outputTokens != probe.outputTokens) return null
    }
    if (round?.finishReason != null && round.finishReason.lowercase() !in setOf("length", "max_tokens", "output_limit")) return null
    val required = reasoning.toLong() + current.visibleAnswerReserveTokens
    if (required > current.ceilingTokens || required <= current.outputTokens) return null
    val candidate = if (adjustment == BENCHMARK_VISIBLE_READINESS_MAX_ADJUSTMENTS) current.ceilingTokens else required.toInt()
    return current.copy(
        outputTokens = candidate,
        reasoningReserveTokens = reasoning,
        source = "reported-reasoning-plus-visible-envelope",
        previousOutputTokens = current.outputTokens,
        sourceProbeId = probeId,
        minimumObservedReasoning = minOf(current.minimumObservedReasoning ?: reasoning, reasoning),
        maximumObservedReasoning = maxOf(current.maximumObservedReasoning ?: reasoning, reasoning)
    )
}

/**
 * A successful canary can still leave no room for reasoning on the next request.
 * Requalify an enlarged envelope only from an independent, completed remote probe
 * with matched request and round usage. The margin is a planning heuristic, not
 * provider control, a guarantee of future usage, or a reason to change user limits.
 */
internal fun benchmarkSuccessfulReadinessDebt(
    current: BenchmarkOutputBudgetDecision,
    probe: BenchmarkSample,
    priorProbeIds: Set<String>,
    priorPhysicalIdentities: Set<Pair<String, String>>
): Int? {
    if (current.policy != BENCHMARK_VISIBLE_ANSWER_POLICY ||
        !current.feasible ||
        probe.category != current.category ||
        probe.workload != "visible_answer_canary_v1" ||
        !probe.testId.startsWith("readiness-visible-answer-") ||
        probe.outcome != BenchmarkOutcome.PASSED ||
        probe.dispositionOnly ||
        probe.failure != null ||
        probe.failureCategory != null ||
        probe.assistedOutcome != null ||
        probe.answerTruncated ||
        probe.outputCharacters <= 0 ||
        probe.requestAdmitted != true ||
        !probe.setupExecutionRetired(false) ||
        probe.runtimeCleanup != null ||
        probe.providerHttpStatus !in 200..299 ||
        probe.reconnectAttempts != 0 ||
        probe.toolCalls != 0 ||
        probe.outputBudgetPolicy != current.policy ||
        probe.effectiveRequestOutputTokens != current.outputTokens ||
        probe.physicalRequestIds.any { it.isBlank() } ||
        probe.physicalRequestIds.distinct().size != 1 ||
        probe.readinessTransportAmbiguous()
    ) {
        return null
    }
    val physicalHash = benchmarkRequestIdentityHash(probe.physicalRequestIds.singleOrNull() ?: return null) ?: return null
    val probeId = probe.attemptId?.takeIf { it.isNotBlank() } ?: return null
    if (probeId == current.sourceProbeId ||
        probeId in priorProbeIds ||
        probe.readinessPhysicalIdentities().any { it in priorPhysicalIdentities }
    ) {
        return null
    }
    val completeReasons = setOf("stop", "eos", "end_turn", "response.completed", "completed")
    val round = probe.rounds.singleOrNull() ?: return null
    if (probe.finishReason?.lowercase() !in completeReasons ||
        round.finishReason?.lowercase() !in completeReasons ||
        !round.terminalReceived ||
        round.reasoningControlsTruncated ||
        round.reasoningControls.any { it.physicalAttemptIdHash != null && it.physicalAttemptIdHash != physicalHash } ||
        probe.estimatedTokens ||
        round.estimatedOutput ||
        probe.outputTokenConfidence != "final_reported" ||
        round.outputTokenConfidence != "final_reported" ||
        probe.reasoningTokenConfidence != "final_reported" ||
        round.reasoningTokenConfidence != "final_reported"
    ) {
        return null
    }
    val reasoning = probe.reasoningTokens?.takeIf { it > 0 } ?: return null
    if (round.reasoningTokens != reasoning ||
        round.outputTokens != probe.outputTokens ||
        probe.outputTokens <= reasoning ||
        probe.outputTokens > current.outputTokens
    ) {
        return null
    }
    return reasoning
}

internal fun benchmarkSuccessfulReadinessOutputBudget(
    current: BenchmarkOutputBudgetDecision,
    probe: BenchmarkSample,
    adjustment: Int,
    priorProbeIds: Set<String>,
    priorPhysicalIdentities: Set<Pair<String, String>>
): BenchmarkOutputBudgetDecision? {
    if (adjustment !in 1..BENCHMARK_VISIBLE_READINESS_MAX_ADJUSTMENTS || (adjustment == 1) != (current.previousOutputTokens == null)) return null
    val reasoning = benchmarkSuccessfulReadinessDebt(current, probe, priorProbeIds, priorPhysicalIdentities) ?: return null
    val available = current.ceilingTokens - current.visibleAnswerReserveTokens
    if (reasoning > available) return null
    val low = minOf(current.minimumObservedReasoning ?: reasoning, reasoning)
    val peak = maxOf(current.maximumObservedReasoning ?: reasoning, reasoning)
    val reserve = benchmarkCalibratedReasoningReserve(low, peak, available) ?: return null
    val required = current.visibleAnswerReserveTokens.toLong() + reserve
    if (required <= current.outputTokens) return null
    val candidate = if (adjustment == BENCHMARK_VISIBLE_READINESS_MAX_ADJUSTMENTS) current.ceilingTokens else required.toInt()
    return current.copy(
        outputTokens = candidate,
        reasoningReserveTokens = reserve,
        source = "successful-probe-reasoning-plus-visible-envelope",
        previousOutputTokens = current.outputTokens,
        sourceProbeId = probe.attemptId,
        minimumObservedReasoning = low,
        maximumObservedReasoning = peak
    )
}

/** Two independent observations with a large spread reserve additional variability under the same hard ceiling. */
internal fun benchmarkCalibratedReasoningReserve(minimum: Int, peak: Int, available: Int): Int? {
    if (minimum <= 0 || peak !in minimum..available) return null
    val margin = maxOf(peak.toLong(), 2L * (peak - minimum))
    return minOf(available.toLong(), peak + margin).toInt()
}

internal fun benchmarkOutputBudgetFailure(finishReason: String?, visibleCharacters: Int, reasoningTokens: Int?, outputTokens: Int?): BenchmarkFailure? {
    if (finishReason?.lowercase() !in setOf("length", "max_tokens", "output_limit")) return null
    val visible = if (visibleCharacters > 0) "The visible answer is incomplete." else "No visible answer was returned."
    val usage = reasoningTokens?.takeIf { it >= 0 }?.let { " The provider reported $it reasoning tokens${outputTokens?.takeIf { count -> count >= 0 }?.let { count -> " out of $count output tokens" }.orEmpty()}." }.orEmpty()
    return BenchmarkFailure(
        BENCHMARK_OUTPUT_BUDGET_EXHAUSTED,
        "generation",
        "The benchmark request exhausted its output allowance. $visible$usage This attempt is retained; no automatic continuation is scheduled. Run again after qualifying the output budget.",
        owner = "request",
        scope = "request",
        failureScope = BenchmarkFailureScope.REQUEST,
        retryable = false,
        providerFailureDetails = buildJsonObject {
            put("visible_output", visibleCharacters > 0)
            put("continuation_scheduled", false)
            reasoningTokens?.takeIf { it >= 0 }?.let { put("reported_reasoning_tokens", it) }
            outputTokens?.takeIf { it >= 0 }?.let { put("reported_output_tokens", it) }
        }
    )
}

/** Join raw and hashed observations of the same admission or invocation across readiness stages. */
internal fun BenchmarkSample.readinessPhysicalIdentities(): Set<Pair<String, String>> = buildSet {
    logicalRequestId?.takeIf { it.isNotBlank() }?.let { add("logical" to it) }
    physicalRequestIds.filter { it.isNotBlank() }.forEach {
        add("request" to it)
        benchmarkRequestIdentityHash(it)?.let { hash -> add("admission" to hash) }
    }
    invocationIds.mapNotNull(::benchmarkRequestIdentityHash).forEach { add("invocation" to it) }
    providerRequestIdHash?.takeIf { it.isNotBlank() }?.let { add("provider-request" to it) }
    rounds.flatMap { it.providerTimingObservations }.forEach { timing ->
        timing.invocationIdHash?.takeIf { it.isNotBlank() }?.let { add("invocation" to it) }
        timing.requestIdHash?.takeIf { it.isNotBlank() }?.let { add("provider-request" to it) }
        timing.generationIdHash?.takeIf { it.isNotBlank() }?.let { add("provider-generation" to it) }
        timing.physicalAttemptIdHash?.takeIf { it.isNotBlank() }?.let { add("admission" to it) }
        timing.servingRoute?.responseIdHash?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }?.let { add("provider-generation" to it) }
    }
    // Cache observations are emitted for the same provider invocation as timing
    // and reasoning receipts. Their already-hashed identity must share that namespace.
    rounds.flatMap { it.cacheObservations }.forEach { cache ->
        cache.invocationIdHash?.takeIf { it.isNotBlank() }?.let { add("invocation" to it) }
    }
    rounds.flatMap { it.reasoningControls }.forEach { control ->
        control.physicalAttemptIdHash?.takeIf { it.isNotBlank() }?.let { add("admission" to it) }
        control.invocationIdHash?.takeIf { it.isNotBlank() }?.let { add("invocation" to it) }
        control.requestIdHash?.takeIf { it.isNotBlank() }?.let { add("provider-request" to it) }
        control.generationIdHash?.takeIf { it.isNotBlank() }?.let { add("provider-generation" to it) }
    }
}

/** Single-generation calibration must not combine distinct or truncated transport observations. */
internal fun BenchmarkSample.readinessTransportAmbiguous(): Boolean {
    // A visible-answer readiness request has no tool continuation. A second
    // round or an unfinished/truncated round cannot prove one retired generation.
    if (rounds.size > 1 || rounds.any { it.round < 0 || !it.terminalReceived || it.providerTimingTruncated || it.reasoningControlsTruncated }) return true
    // A single retired generation cannot simultaneously report a rejected HTTP
    // response or different response statuses. Unknown optional fields are not
    // affirmative evidence, but do not contradict a known successful response.
    val observedStatuses = rounds.flatMap { it.providerTimingObservations }.mapNotNull { it.httpStatus }.toSet()
    if (providerHttpStatus?.let { it !in 200..299 } == true ||
        observedStatuses.any { it !in 200..299 } ||
        observedStatuses.size > 1 ||
        (providerHttpStatus != null && observedStatuses.any { it != providerHttpStatus })
    ) {
        return true
    }
    if (physicalRequestIds.any { benchmarkRequestIdentityHash(it) == null }) return true
    val identities = readinessPhysicalIdentities()
    return listOf("request", "admission", "invocation", "provider-request", "provider-generation").any { kind ->
        identities.count { it.first == kind } > 1
    }
}

/** Terminal provider output, not merely a cancelled coroutine, releases an independent remote case. */
internal fun BenchmarkSample.remoteOutputBudgetRetired(): Boolean =
    outcome in setOf(BenchmarkOutcome.PARTIAL, BenchmarkOutcome.ERROR, BenchmarkOutcome.FAILED) &&
        failure?.owner != "user" &&
        (failure?.code ?: failureCategory) in setOf(BENCHMARK_OUTPUT_BUDGET_EXHAUSTED, "NO_VISIBLE_ANSWER", "OUTPUT_LIMIT", "MODEL_QUALITY") &&
        finishReason?.lowercase() in setOf("length", "max_tokens", "output_limit") &&
        terminalReceived == true &&
        requestDispatched == true &&
        requestAdmitted != false &&
        providerHttpStatus in 200..299 &&
        cleanupReceipt == "not_required" &&
        runtimeCleanup == null &&
        runtimeExecutions.isEmpty() &&
        reconnectAttempts == 0 &&
        // The observed reasoning debt must come from one retired model round,
        // not an aggregate of continuations or an unfinished round.
        physicalRequestIds.none { it.isBlank() } &&
        physicalRequestIds.distinct().size <= 1 &&
        rounds.size <= 1 &&
        rounds.all { it.terminalReceived } &&
        rounds.none { it.reasoningControlsTruncated } &&
        rounds.flatMap { it.reasoningControls }.mapNotNull { it.physicalAttemptIdHash }.distinct().size <= 1 &&
        gatewayJobIdHash == null &&
        toolCalls == 0 &&
        failure?.providerFailureDetails?.get("requires_reconciliation") != JsonPrimitive(true) &&
        failure?.providerFailureDetails?.get("remote_acceptance") != JsonPrimitive("UNKNOWN")
