package dev.chungjungsoo.gptmobile.data.context

/** A zero/absent app limit is a policy, not a valid physical generation allowance. */
internal object EffectiveOutputAllowance {
    const val DEFAULT_TOKENS = 4096L

    data class Decision(val tokens: Long, val source: String)

    fun resolve(requested: Long?, providerCeiling: Long?, contextCeiling: Long?, measurement: RequestMeasurement, minimumTokens: Long = 1): Decision {
        require(minimumTokens > 0)
        val explicit = requested?.takeIf { it > 0 }
        var tokens = explicit ?: DEFAULT_TOKENS
        var source = if (explicit == null) "adaptive_default" else "explicit_request"
        providerCeiling?.takeIf { it > 0 }?.let {
            if (it < tokens) {
                tokens = it
                source += "+provider_ceiling"
            }
        }
        val minimum = minOf(minimumTokens, tokens)
        contextCeiling?.takeIf { it > 0 }?.let {
            val prompt = Math.addExact(measurement.promptTokens, measurement.uncertaintyTokens)
            if (prompt >= it) {
                throw RequestCapacityException(
                    "CONTEXT_CAPACITY_EXCEEDED",
                    "no output headroom remains; input was retained",
                    measurement.promptTokens,
                    measurement.uncertaintyTokens,
                    tokens,
                    it,
                    measurement.kind
                )
            }
            val headroom = it - prompt
            if (headroom < minimum) {
                throw RequestCapacityException(
                    "CONTEXT_CAPACITY_EXCEEDED",
                    "only $headroom output tokens remain; this stage needs at least $minimum. Replan optional schemas and replay before dispatch; required input is retained",
                    measurement.promptTokens,
                    measurement.uncertaintyTokens,
                    minimum,
                    it,
                    measurement.kind
                )
            }
            if (headroom < tokens) {
                tokens = headroom
                source += "+context_headroom"
            }
        }
        return Decision(tokens, source)
    }
}
