package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.network.REASONING_WIRE_EFFORTS
import dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/** Public generation controls only. Identity hashes join a physical admission; they do not prove dispatch. */
@Serializable
data class BenchmarkReasoningControlEvidence(
    val invocationIdHash: String?,
    val physicalAttemptIdHash: String?,
    val requestIdHash: String?,
    val generationIdHash: String?,
    val disableRequested: Boolean,
    val transmittedControl: String?,
    val transmitsDisable: Boolean,
    val providerSupport: String,
    val requestedMode: String?,
    val configuredProfileReasoning: Boolean?,
    val serializedControls: JsonObject,
    val profileRevision: String?,
    val policy: String = "benchmark-reasoning-controls-v1",
    val effectiveReasoning: String = "UNVERIFIED",
    val requestedIntelligenceEffort: String? = null,
    val declaredDisableSupport: Boolean? = null,
    val acknowledgedEffort: String? = null,
    val decision: dev.chungjungsoo.gptmobile.data.network.ReasoningDecisionEvidence? = null,
    val reasoningPreferenceSource: String? = null
)

/** Explicit owner of a positive provider observation, distinct from serialized settings. */
@Serializable
data class BenchmarkSettingsConfirmationOwner(
    val invocationIdHash: String,
    val physicalAttemptIdHash: String
)

internal fun BenchmarkSample.withVerifiedRoundSettings(): BenchmarkSample {
    fun matches(ids: List<String>, observed: List<String>): Boolean {
        val hashes = ids.mapNotNull(::benchmarkRequestIdentityHash).toSet()
        return hashes.size == ids.size && hashes.size == observed.size && hashes == observed.toSet()
    }
    val owners = rounds.mapNotNull { round ->
        round.settingsConfirmationOwner.takeIf { round.terminalReceived && round.settingsConfirmedByProvider == true }
    }
    val confirmed = owners.isNotEmpty() &&
        owners.size == rounds.size &&
        matches(physicalRequestIds, owners.map { it.physicalAttemptIdHash }) &&
        matches(invocationIds, owners.map { it.invocationIdHash })
    return copy(effectiveSettingsConfirmed = confirmed)
}

internal fun benchmarkRequestIdentityHash(value: String?): String? =
    value?.takeIf { it.isNotBlank() && it.length <= 256 }?.let(::benchmarkHash)

internal fun benchmarkReasoningControlEvidence(event: ProviderEvent.Usage): BenchmarkReasoningControlEvidence? {
    val receipt = event.reasoningControlReceipt ?: return null
    return benchmarkReasoningControlEvidence(receipt, event.invocationId, event.providerResponseTiming?.serverRequestId, event.providerResponseTiming?.generationId)
}

internal fun benchmarkReasoningControlEvidence(event: ProviderEvent.RequestConfigured): BenchmarkReasoningControlEvidence? {
    val receipt = event.reasoningControlReceipt ?: return null
    return benchmarkReasoningControlEvidence(receipt, event.invocationId, null, null)
}

private fun benchmarkReasoningControlEvidence(receipt: ReasoningControlReceipt, invocationId: String?, requestId: String?, generationId: String?): BenchmarkReasoningControlEvidence {
    val booleans = setOf("reasoning.enabled", "chat_template_kwargs.enable_thinking", "chat_template_kwargs.thinking", "chat_template_kwargs.preserve_reasoning", "reasoning_budget_message_present", "generationConfig.thinkingConfig.includeThoughts")
    val controls = JsonObject(
        receipt.serializedControls.orEmpty().filter { (key, value) ->
            val setting = value as? JsonPrimitive
            when {
                setting == null -> false
                key in booleans -> !setting.isString && setting.booleanOrNull != null
                key in setOf("reasoning.effort", "reasoning_effort") -> setting.isString && setting.content in REASONING_WIRE_EFFORTS
                key == "output_config.effort" -> setting.isString && setting.content in setOf("low", "medium", "high", "xhigh", "max")
                key == "generationConfig.thinkingConfig.thinkingLevel" -> setting.isString && setting.content in setOf("MINIMAL", "LOW", "MEDIUM", "HIGH", "minimal", "low", "medium", "high")
                key == "thinking.type" -> setting.isString && setting.content in setOf("enabled", "adaptive", "disabled")
                key == "reasoning_budget_tokens" -> !setting.isString && setting.intOrNull?.let { it in -1..16_777_216 } == true
                key == "thinking.budget_tokens" -> !setting.isString && setting.intOrNull?.let { it >= 0 } == true
                key == "generationConfig.thinkingConfig.thinkingBudget" -> !setting.isString && setting.intOrNull?.let { it >= -1 } == true
                else -> false
            }
        }
    )
    return BenchmarkReasoningControlEvidence(
        benchmarkRequestIdentityHash(invocationId), benchmarkRequestIdentityHash(receipt.physicalAttemptId),
        benchmarkRequestIdentityHash(requestId), benchmarkRequestIdentityHash(generationId),
        receipt.disableRequested,
        controls.entries.joinToString(";") { (key, value) -> "$key=${(value as JsonPrimitive).content}" }.takeIf { it.isNotEmpty() },
        receipt.transmitsDisable,
        receipt.providerSupport.takeIf { it in setOf("NOT_TRANSMITTED", "EFFORT_ONLY", "VISIBILITY_ONLY", "CONFLICTING", "UNVERIFIED") } ?: "UNVERIFIED",
        receipt.requestedMode?.takeIf { it in setOf("AUTO", "ON", "OFF") }, receipt.configuredProfileReasoning, controls,
        receipt.profileRevision?.takeIf { it.matches(Regex("[a-f0-9]{64}")) },
        requestedIntelligenceEffort = receipt.requestedIntelligenceEffort?.name,
        declaredDisableSupport = receipt.declaredDisableSupport,
        acknowledgedEffort = receipt.acknowledgedEffort?.takeIf { it in REASONING_WIRE_EFFORTS },
        decision = receipt.decision,
        reasoningPreferenceSource = receipt.reasoningPreferenceSource?.takeIf {
            it in setOf("REQUEST_RESTRICTION", "CONVERSATION_OFF", "CONVERSATION_ON", "PROFILE_DEFAULT", "PROFILE_USER", "PROFILE_LEGACY_PROFILE", "PROFILE_LEGACY_LLAMA")
        }
    )
}

/**
 * Count only a uniquely attributed, positively retired provider round with a final usage
 * report and an actual serialized disable request. Zero reported tokens is not proof
 * that reasoning was disabled. Unknown/multi-attempt rounds do not enter the denominator.
 */
internal fun BenchmarkRoundMetrics.reportedReasoningDespiteDisable(): Boolean? {
    if (round < 0 ||
        terminalReceived != true ||
        reasoningControlsTruncated ||
        providerTimingTruncated ||
        reasoningTokenSource != "provider_reported" ||
        reasoningTokenConfidence != "final_reported"
    ) {
        return null
    }
    val control = reasoningControls.singleOrNull() ?: return null
    if (!control.disableRequested ||
        !control.transmitsDisable ||
        control.providerSupport != "UNVERIFIED" ||
        control.transmittedControl.isNullOrBlank() ||
        control.serializedControls.isEmpty() ||
        listOf(control.physicalAttemptIdHash, control.invocationIdHash, control.requestIdHash, control.generationIdHash).any {
            it?.matches(Regex("[a-f0-9]{64}")) != true
        }
    ) {
        return null
    }
    val conflictingTransport = providerTimingObservations.any { timing ->
        timing.invocationIdHash?.let { it != control.invocationIdHash } == true ||
            timing.requestIdHash?.let { it != control.requestIdHash } == true ||
            timing.generationIdHash?.let { it != control.generationIdHash } == true
    }
    val statuses = providerTimingObservations.mapNotNull { it.httpStatus }.toSet()
    if (conflictingTransport || statuses.size > 1 || statuses.any { it !in 200..299 }) return null
    val count = reasoningTokens?.takeIf { it >= 0 } ?: return null
    // An unknown output count can be absent; a final total cannot contradict
    // its reasoning subset or be marked estimated.
    if (outputTokens < 0 || (outputTokenConfidence == "final_reported" && (estimatedOutput || count > outputTokens))) return null
    return count > 0
}
