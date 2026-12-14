package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.network.OPENROUTER_REPORTED_CHARGE_SOURCE
import dev.chungjungsoo.gptmobile.data.network.OPENROUTER_SERVING_ROUTE_SOURCE
import dev.chungjungsoo.gptmobile.data.network.ProviderReportedCharge
import dev.chungjungsoo.gptmobile.data.network.ProviderServingRouteStatus
import dev.chungjungsoo.gptmobile.data.network.providerChargeDecimal
import dev.chungjungsoo.gptmobile.data.network.validChargeModel
import dev.chungjungsoo.gptmobile.data.network.validServingProvider
import java.math.BigDecimal
import kotlinx.serialization.Serializable

/** Separate monetary evidence; a response charge is neither an estimated price nor a provider invoice. */
@Serializable
data class BenchmarkProviderCharges(
    val status: String,
    val expectedPhysicalRequests: Int,
    val finalReportedRequests: Int,
    val observedSubtotal: String?,
    val completeTotal: String?,
    val reportedMinusEstimate: String?,
    val exclusions: Map<String, Int>,
    val currency: String = "USD",
    val policy: String = "benchmark-provider-reported-charges-v1",
    val scope: String = "observed OpenRouter usage.cost for distinct physical attempts and generations, including setup, private work and repair when present",
    val invoiceEvidence: String = "not_observed",
    val componentPolicy: String = "upstream_inference_cost is retained separately and is never added to usage.cost",
    val estimateScope: String = "token-price estimate excludes cache discounts, separate tool charges and account adjustments; difference is descriptive, not an invoice discrepancy"
)

/** Missing, conflicting or replayed observations cannot become complete all-in money. */
internal fun benchmarkProviderCharges(
    samples: List<BenchmarkSample>,
    estimateMicros: Long? = null,
    estimateCurrency: String? = null,
    completed: Boolean = true,
    ambiguousIdentity: Boolean = false
): BenchmarkProviderCharges {
    val exclusions = linkedMapOf<String, Int>()
    fun exclude(reason: String) {
        exclusions[reason] = (exclusions[reason] ?: 0) + 1
    }
    if (!completed) exclude("run_incomplete")
    if (ambiguousIdentity) exclude("conflicting_effort_identity")
    val expected = linkedSetOf<String>()
    val records = mutableListOf<BenchmarkInvocationUsage>()
    val timings = samples.flatMap { it.rounds }.flatMap { it.providerTimingObservations }
    val singleAttemptModels = samples.flatMap { it.rounds }.mapNotNull { round ->
        val physical = (round.invocationUsage.mapNotNull { it.physicalAttemptIdHash } + round.providerTimingObservations.mapNotNull { it.physicalAttemptIdHash }).toSet()
        physical.singleOrNull()?.let { it to round.reportedModelIds.toSet() }
    }.groupBy({ it.first }, { it.second })
    samples.distinct().forEach { sample ->
        val physical = (sample.physicalRequestIds + sample.runtimeExecutions.mapNotNull { it.physicalAttemptId })
            .filter(String::isNotBlank).map(::benchmarkHash).toSet()
        expected += physical
        val repair = sample.assistedOutcome?.repair
        val usage = sample.rounds.flatMap { it.invocationUsage } + repair?.invocationUsage.orEmpty()
        records += usage
        if (physical.isEmpty() && (sample.knownExecuted() || sample.requestDispatched == true || repair?.requestDispatched == true || usage.isNotEmpty())) exclude("physical_identity_missing")
        if (physical.isNotEmpty() && (!sample.invocationUsageTracked || sample.rounds.any { it.invocationUsageTruncated })) exclude("invocation_capture_incomplete")
        if (repair != null && (!repair.invocationUsageTracked || repair.invocationUsageTruncated)) exclude("repair_capture_incomplete")
    }
    val assigned = records.distinct().groupBy { it.physicalAttemptIdHash }
    assigned.keys.filter { it == null || it !in expected }.forEach { exclude("charge_owner_unbound") }
    val candidates = linkedMapOf<String, ProviderReportedCharge>()
    expected.forEach { physical ->
        val owners = assigned[physical].orEmpty()
        val identities = owners.map { it.invocationIdHash to it.advisoryRole }.distinct()
        when {
            owners.isEmpty() -> exclude("final_charge_missing")
            identities.size != 1 || owners.any { it.reportedChargeConflict } -> exclude("charge_receipt_conflict")
            else -> {
                val finals = owners.mapNotNull { it.reportedCharge }.filter { it.finalObservation }.distinct()
                when {
                    finals.size > 1 -> exclude("charge_receipt_conflict")
                    finals.isEmpty() -> exclude("final_charge_missing")
                    else -> {
                        val charge = finals.single()
                        val problem = charge.problem(physical)
                        val contradictsTiming = timings.filter { it.physicalAttemptIdHash == physical }.any { timing ->
                            timing.invocationIdHash?.let { it != identities.single().first } == true ||
                                timing.generationIdHash?.let { it != charge.generationIdHash } == true ||
                                timing.httpStatus?.let { it !in 200..299 } == true ||
                                timing.servingRoute?.let { route ->
                                    route.source != OPENROUTER_SERVING_ROUTE_SOURCE ||
                                        route.status in setOf(ProviderServingRouteStatus.INVALID, ProviderServingRouteStatus.CONFLICTING) ||
                                        route.responseIdHash?.let { it != charge.generationIdHash } == true ||
                                        route.servingProvider?.let { it != charge.servingProvider } == true
                                } == true
                        }
                        val contradictsModel = singleAttemptModels[physical].orEmpty().any { it.isNotEmpty() && it != setOf(charge.reportedModel) }
                        when {
                            problem != null -> exclude(problem)
                            contradictsTiming || contradictsModel -> exclude("charge_response_evidence_conflict")
                            else -> candidates[physical] = charge
                        }
                    }
                }
            }
        }
    }
    // A generation can be replayed by a reconnect; it must never be charged twice locally.
    val replayed = candidates.entries.groupBy { it.value.generationIdHash }.values
        .filter { it.size > 1 }.flatMap { group -> group.map { it.key } }.toSet()
    replayed.forEach { physical ->
        candidates.remove(physical)
        exclude("generation_replayed_across_attempts")
    }
    val subtotal = candidates.values.takeIf { it.isNotEmpty() }?.map { requireNotNull(it.amount).toBigDecimal() }
        ?.fold(BigDecimal.ZERO, BigDecimal::add)?.stripTrailingZeros()?.toPlainString()?.let(::providerChargeDecimal)
    if (candidates.isNotEmpty() && subtotal == null) exclude("charge_total_out_of_range")
    val complete = subtotal?.takeIf { expected.isNotEmpty() && candidates.size == expected.size && exclusions.isEmpty() }
    val delta = complete?.takeIf { estimateCurrency == "USD" && estimateMicros != null && estimateMicros >= 0 }
        ?.toBigDecimal()?.subtract(BigDecimal.valueOf(requireNotNull(estimateMicros), 6))?.stripTrailingZeros()?.toPlainString()
    return BenchmarkProviderCharges(
        status = when {
            complete != null -> "COMPLETE"
            exclusions.keys.any { it.contains("conflict") || it == "generation_replayed_across_attempts" } -> "CONFLICTING"
            candidates.isNotEmpty() -> "PARTIAL"
            else -> "NOT_OBSERVED"
        },
        expectedPhysicalRequests = expected.size,
        finalReportedRequests = candidates.size,
        observedSubtotal = subtotal,
        completeTotal = complete,
        reportedMinusEstimate = delta,
        exclusions = exclusions
    )
}

private fun ProviderReportedCharge.problem(physical: String): String? = when {
    issue != null -> "charge_evidence_invalid"
    physicalAttemptIdHash != physical || !physical.matches(Regex("[a-f0-9]{64}")) -> "charge_owner_unbound"
    generationIdHash?.matches(Regex("[a-f0-9]{64}")) != true -> "generation_identity_missing"
    source != OPENROUTER_REPORTED_CHARGE_SOURCE || currency != "USD" -> "charge_source_or_currency_unsupported"
    !validServingProvider(servingProvider) || !validChargeModel(reportedModel) -> "charge_route_or_model_unconfirmed"
    providerChargeDecimal(amount) == null -> "charge_amount_invalid"
    else -> null
}
