package dev.chungjungsoo.gptmobile.data.network

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal fun ProviderReportedCharge.validationProblem(physical: String): String? = when {
    issue != null -> "charge_evidence_invalid"
    physicalAttemptIdHash != physical || !physical.matches(Regex("[a-f0-9]{64}")) -> "charge_owner_unbound"
    generationIdHash?.matches(Regex("[a-f0-9]{64}")) != true -> "generation_identity_missing"
    source != OPENROUTER_REPORTED_CHARGE_SOURCE || currency != "USD" -> "charge_source_or_currency_unsupported"
    !validServingProvider(servingProvider) || !validChargeModel(reportedModel) -> "charge_route_or_model_unconfirmed"
    providerChargeDecimal(amount) == null -> "charge_amount_invalid"
    else -> null
}

/** Exact response-reported money, independent of token-price estimates and invoices. */
@Serializable
data class ProviderReportedCharge(
    val amount: String?,
    val physicalAttemptIdHash: String?,
    val generationIdHash: String?,
    val servingProvider: String?,
    val reportedModel: String?,
    val finalObservation: Boolean,
    val issue: String? = null,
    val upstreamInferenceCost: String? = null,
    val currency: String = "USD",
    val source: String = OPENROUTER_REPORTED_CHARGE_SOURCE
)

internal const val OPENROUTER_REPORTED_CHARGE_SOURCE = "openrouter.chat.usage.cost.v1"

/** Parse before arithmetic; bounded exponents cannot allocate an unbounded decimal string. */
internal fun providerChargeDecimal(value: String?): String? = value?.takeIf { it.length in 1..96 && it == it.trim() }
    ?.toBigDecimalOrNull()?.takeIf { it.signum() >= 0 && it.scale() in -18..24 }
    ?.stripTrailingZeros()?.takeIf { it.scale() in -18..24 && it.precision() <= 40 }?.toPlainString()

private fun JsonElement?.chargeDecimal(): String? = (this as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull?.let(::providerChargeDecimal)

internal fun validChargeModel(value: String?): Boolean = value != null &&
    value.length in 1..256 &&
    value.any(Char::isLetterOrDigit) &&
    value.all { it.isLetterOrDigit() || it in "._:/+@-" }

/**
 * One observer per adapter stream. Identity and finish state reset at every physical attempt.
 * Only the transport's observed OpenRouter response route supplies monetary authority.
 * A finish after an interim amount never promotes that amount to final usage.
 */
internal class ProviderReportedChargeObserver {
    private class Attempt(val physical: String?) {
        var route: ProviderServingRouteEvidence? = null
        var model: String? = null
        var generation: String? = null
        var finalMarker = false
        var conflict: String? = null
        var receipt: ProviderReportedCharge? = null
    }
    private var current: Attempt? = null

    fun observe(
        physicalAttemptIdHash: String?,
        route: ProviderServingRouteEvidence?,
        responseId: String?,
        model: String?,
        finalMarker: Boolean,
        cost: JsonPrimitive?,
        upstreamInferenceCost: JsonElement? = null
    ): ProviderReportedCharge? {
        // The caller must carry its current transport identity explicitly. A
        // missing identity is not permission to borrow the preceding attempt.
        if (physicalAttemptIdHash?.matches(Regex("[a-f0-9]{64}")) != true) {
            current = null
            return null
        }
        if (current == null || current?.physical != physicalAttemptIdHash) {
            current = Attempt(physicalAttemptIdHash)
        }
        val attempt = requireNotNull(current)
        if (route != null) {
            if (route.source != OPENROUTER_SERVING_ROUTE_SOURCE) {
                attempt.conflict = "serving_route_source_conflict"
                return attempt.receipt?.copy(issue = attempt.conflict)
            }
            val previous = attempt.route
            if (previous != null && (previous.responseIdHash != null && previous.responseIdHash != route.responseIdHash || previous.servingProvider != null && previous.servingProvider != route.servingProvider)) {
                attempt.conflict = "serving_route_conflict"
            }
            if (route.status in setOf(ProviderServingRouteStatus.INVALID, ProviderServingRouteStatus.CONFLICTING)) attempt.conflict = "serving_route_conflict"
            attempt.route = route
        }
        if (attempt.conflict == "serving_route_source_conflict") return attempt.receipt?.copy(issue = attempt.conflict)
        if (model != null) {
            if (!validChargeModel(model)) {
                attempt.conflict = "reported_model_invalid"
            } else {
                if (attempt.model != null && attempt.model != model) attempt.conflict = "reported_model_conflict"
                attempt.model = attempt.model ?: model
            }
        }
        if (responseId != null) {
            val generation = safeProviderRequestIdentity(responseId)?.let(::providerObservationHash)
            if (generation == null) {
                attempt.conflict = "generation_identity_invalid"
            } else {
                if (attempt.generation != null && attempt.generation != generation) attempt.conflict = "generation_identity_conflict"
                attempt.generation = attempt.generation ?: generation
            }
        }
        attempt.finalMarker = attempt.finalMarker || finalMarker
        val observedRoute = attempt.route ?: return null
        if (attempt.generation != null && observedRoute.responseIdHash != null && attempt.generation != observedRoute.responseIdHash) attempt.conflict = "generation_identity_conflict"
        if (cost != null) {
            attempt.receipt = ProviderReportedCharge(
                amount = cost.chargeDecimal(),
                physicalAttemptIdHash = attempt.physical,
                generationIdHash = observedRoute.responseIdHash,
                servingProvider = observedRoute.servingProvider,
                reportedModel = attempt.model,
                finalObservation = attempt.finalMarker,
                issue = if (cost.chargeDecimal() == null) "charge_amount_invalid" else null,
                upstreamInferenceCost = upstreamInferenceCost.chargeDecimal()
            )
        }
        val receipt = attempt.receipt ?: return null
        return receipt.copy(
            generationIdHash = observedRoute.responseIdHash,
            servingProvider = observedRoute.servingProvider,
            reportedModel = attempt.model,
            issue = attempt.conflict ?: receipt.issue ?: when {
                attempt.physical == null -> "physical_identity_missing"
                observedRoute.status != ProviderServingRouteStatus.OBSERVED -> "serving_route_unconfirmed"
                !validServingProvider(observedRoute.servingProvider) || observedRoute.responseIdHash?.matches(Regex("[a-f0-9]{64}")) != true -> "serving_route_invalid"
                attempt.model == null -> "reported_model_missing"
                else -> null
            }
        )
    }
}

/** Persisted response evidence stays separate from the invocation's token-price estimate. */
@Serializable
internal data class ProviderReportedChargeEvidence(
    val status: String,
    val expectedPhysicalRequests: Int,
    val finalReportedRequests: Int,
    val observedSubtotal: String?,
    val completeTotal: String?,
    val exclusions: Map<String, Int>,
    val receipts: List<ProviderReportedCharge>,
    val captureTruncated: Boolean,
    val currency: String = "USD",
    val policy: String = "invocation-provider-reported-charges-v1",
    val invoiceEvidence: String = "not_observed",
    val componentPolicy: String = "upstream_inference_cost is retained separately and never added to usage.cost"
)

/** One bounded capture per logical invocation; every admitted retry needs its own final receipt. */
internal class ProviderReportedChargeLedger {
    private val receipts = linkedMapOf<String, ProviderReportedCharge>()
    private val conflicts = mutableSetOf<String>()
    private var unbound = false
    private var truncated = false
    var hasObservations = false
        private set

    fun accept(charge: ProviderReportedCharge, finalUsage: Boolean, physicalEvidence: Set<String> = emptySet()) {
        hasObservations = true
        val physical = charge.physicalAttemptIdHash?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }
        if (physical == null) {
            unbound = true
            return
        }
        if (physical !in receipts && receipts.size >= 64) {
            truncated = true
            return
        }
        val problem = charge.validationProblem(physical) ?: when {
            physicalEvidence.any { it != physical } -> "charge_response_evidence_conflict"
            charge.finalObservation && !finalUsage -> "charge_phase_conflict"
            else -> null
        }
        // Keep only bounded, typed metadata; invalid response values cannot become free text in an export.
        val retained = charge.copy(
            amount = providerChargeDecimal(charge.amount),
            upstreamInferenceCost = providerChargeDecimal(charge.upstreamInferenceCost),
            generationIdHash = charge.generationIdHash?.takeIf { it.matches(Regex("[a-f0-9]{64}")) },
            servingProvider = charge.servingProvider?.takeIf(::validServingProvider),
            reportedModel = charge.reportedModel?.takeIf(::validChargeModel),
            source = charge.source.takeIf { it == OPENROUTER_REPORTED_CHARGE_SOURCE } ?: "unsupported",
            currency = charge.currency.takeIf { it == "USD" } ?: "unsupported",
            issue = problem
        )
        val previous = receipts[physical]
        if (previous?.finalObservation == true && previous != retained) conflicts += physical
        if (previous?.finalObservation != true || retained.finalObservation) receipts[physical] = retained
    }

    fun evidence(physicalAttemptIds: List<String?>, provenUnsentAttemptIds: Set<String> = emptySet()): ProviderReportedChargeEvidence {
        val exclusions = linkedMapOf<String, Int>()
        fun exclude(reason: String) {
            exclusions[reason] = (exclusions[reason] ?: 0) + 1
        }
        val admitted = physicalAttemptIds.mapNotNull { safeProviderRequestIdentity(it)?.let(::providerObservationHash) }.toSet()
        val unsent = provenUnsentAttemptIds.mapNotNull { safeProviderRequestIdentity(it)?.let(::providerObservationHash) }.toSet()
        val expected = admitted - unsent
        if (physicalAttemptIds.any { safeProviderRequestIdentity(it) == null }) exclude("physical_identity_missing")
        if (unbound) exclude("charge_owner_unbound")
        if (truncated) exclude("charge_capture_incomplete")
        receipts.keys.filter { it !in expected }.forEach {
            exclude(if (it in unsent) "charge_on_proven_unsent_attempt" else "charge_owner_unbound")
        }
        val candidates = linkedMapOf<String, ProviderReportedCharge>()
        expected.forEach { physical ->
            val charge = receipts[physical]
            when {
                physical in conflicts -> exclude("charge_receipt_conflict")
                charge == null || !charge.finalObservation -> exclude("final_charge_missing")
                charge.validationProblem(physical) != null -> exclude(charge.issue ?: requireNotNull(charge.validationProblem(physical)))
                else -> candidates[physical] = charge
            }
        }
        val replayed = candidates.entries.groupBy { it.value.generationIdHash }.values.filter { it.size > 1 }.flatten().map { it.key }
        replayed.forEach {
            candidates.remove(it)
            exclude("generation_replayed_across_attempts")
        }
        val subtotal = candidates.values.takeIf { it.isNotEmpty() }?.map { requireNotNull(it.amount).toBigDecimal() }
            ?.fold(java.math.BigDecimal.ZERO, java.math.BigDecimal::add)?.stripTrailingZeros()?.toPlainString()?.let(::providerChargeDecimal)
        if (candidates.isNotEmpty() && subtotal == null) exclude("charge_total_out_of_range")
        val complete = subtotal?.takeIf { expected.isNotEmpty() && candidates.size == expected.size && exclusions.isEmpty() }
        return ProviderReportedChargeEvidence(
            status = when {
                complete != null -> "COMPLETE"
                exclusions.keys.any { it.contains("conflict") || it in setOf("generation_replayed_across_attempts", "charge_on_proven_unsent_attempt") } -> "CONFLICTING"
                candidates.isNotEmpty() -> "PARTIAL"
                else -> "NOT_OBSERVED"
            },
            expectedPhysicalRequests = expected.size,
            finalReportedRequests = candidates.size,
            observedSubtotal = subtotal,
            completeTotal = complete,
            exclusions = exclusions,
            receipts = receipts.map { (physical, charge) -> if (physical in conflicts) charge.copy(issue = "charge_receipt_conflict") else charge },
            captureTruncated = truncated
        )
    }
}
