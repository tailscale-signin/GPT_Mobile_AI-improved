package dev.chungjungsoo.gptmobile.data.context

/** A local request budget rejection, before the prepared request can be dispatched. */
internal class RequestCapacityException(
    val code: String,
    message: String,
    val promptTokens: Long,
    val safetyTokens: Long,
    val outputTokens: Long?,
    val capacityTokens: Long?,
    val measurement: TokenMeasurementKind,
    val budget: PromptBudgetReceipt? = null,
    val capacityObservation: CapacityAdmissionObservation? = null,
    val planningToolResultReserveTokens: Int? = null,
    val planningInput: PlanningInput? = null,
    val planningObservation: PlanningObservation? = null
) : IllegalStateException("$code: $message${budget?.let { " ${it.explain()}." }.orEmpty()}${capacityGuidance(code, promptTokens, safetyTokens, outputTokens, capacityTokens, measurement, planningToolResultReserveTokens ?: 0, planningInput?.provenance ?: capacityObservation?.capacity?.provenance)}") {
    private val explanation = message
    init {
        require(code in CODES)
    }

    data class PlanningInput(val costs: ContextCostBreakdown, val provenance: CapacityProvenance)

    /** Immutable observations from the owning planner; hashes never contain model or profile text. */
    data class PlanningObservation(
        val profileHash: String?,
        val modelHash: String?,
        val configuredOutputTokens: Int?,
        val capacity: dev.chungjungsoo.gptmobile.data.agent.provider.ProviderRouteCapacity.PrimaryContextDecision,
        val planningContextTokens: Int
    )

    fun withPlanningObservation(observation: PlanningObservation): RequestCapacityException {
        if (planningObservation != null || planningInput == null || planningInput.costs.total.toLong() != promptTokens) return this
        if (observation.planningContextTokens !in 1..observation.capacity.tokens) return this
        val direct = capacityTokens == observation.planningContextTokens.toLong()
        val conservative = planningInput.provenance == CapacityProvenance.CONSERVATIVE_POLICY &&
            capacityTokens == 4096L &&
            observation.planningContextTokens == Int.MAX_VALUE &&
            observation.capacity.tokens == Int.MAX_VALUE
        if (!direct && !conservative) return this
        return RequestCapacityException(
            code, explanation, promptTokens, safetyTokens, outputTokens, capacityTokens, measurement, budget,
            capacityObservation, planningToolResultReserveTokens, planningInput, observation
        ).also {
            it.initCause(this)
            it.stackTrace = stackTrace
        }
    }

    companion object {
        val CODES = setOf("CAPACITY_UNVERIFIED", "INPUT_CAPACITY_EXCEEDED", "OUTPUT_CAPACITY_EXCEEDED", "CONTEXT_CAPACITY_EXCEEDED")
    }
}

private fun capacityGuidance(code: String, promptTokens: Long, safetyTokens: Long, outputTokens: Long?, capacityTokens: Long?, measurement: TokenMeasurementKind, toolReserve: Int, provenance: CapacityProvenance?): String {
    if (code !in setOf("CONTEXT_CAPACITY_EXCEEDED", "INPUT_CAPACITY_EXCEEDED") || capacityTokens == null || capacityTokens <= 0 || promptTokens < 0 || safetyTokens < 0 || toolReserve < 0) return ""
    val input = runCatching { Math.addExact(Math.addExact(promptTokens, safetyTokens), toolReserve.toLong()) }.getOrNull() ?: return ""
    val measured = if (measurement == TokenMeasurementKind.UTF8_ESTIMATE) "Estimated input plus safety" else "Input plus safety"
    val label = if (toolReserve > 0) "$measured and reserved tool results" else measured
    val unverified = if (provenance == CapacityProvenance.CONSERVATIVE_POLICY) " The selected model's capacity is unverified. This planning allowance is not a measured model limit." else ""
    val remedy = " Remove optional history or tools while retaining required instructions and evidence, or use an authorized route with a larger verified capacity."
    if (code == "INPUT_CAPACITY_EXCEEDED") {
        if (input <= capacityTokens) return ""
        return " $label: $input tokens. The input exceeds the $capacityTokens-token input limit by ${input - capacityTokens} tokens.$unverified$remedy"
    }
    val capacityLabel = if (provenance == CapacityProvenance.CONSERVATIVE_POLICY) "conservative planning allowance" else "context capacity"
    val deficit = outputTokens?.takeIf { it > 0 && input <= Long.MAX_VALUE - it }
        ?.let { input + it - capacityTokens }?.takeIf { it > 0 }
        ?.let { " With $outputTokens tokens for the answer, this request exceeds the limit by $it tokens." }.orEmpty()
    return if (input >= capacityTokens) {
        " $label: $input tokens, $capacityLabel: $capacityTokens tokens.$unverified$deficit " +
            "No output headroom remains, so lowering the output limit alone cannot make this input fit.$remedy"
    } else {
        " $label: $input tokens, remaining output headroom: ${capacityTokens - input} tokens.$unverified$deficit$remedy"
    }
}
