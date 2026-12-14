package dev.chungjungsoo.gptmobile.data.network

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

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
