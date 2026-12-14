package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ProviderUsageCounter
import dev.chungjungsoo.gptmobile.data.agent.measuredUsageSource
import dev.chungjungsoo.gptmobile.data.network.ProviderReportedCharge
import kotlinx.serialization.Serializable

/** Independent request usage; private work is never mistaken for public answer tokens. */
@Serializable
data class BenchmarkInvocationUsage(
    val invocationIdHash: String?,
    val physicalAttemptIdHash: String?,
    val advisoryRole: String?,
    val inputTokens: Int?,
    val outputTokens: Int?,
    val reasoningTokens: Int?,
    val inputSource: String,
    val outputSource: String,
    val inputConfidence: String,
    val outputConfidence: String,
    val reportedCharge: ProviderReportedCharge? = null,
    val reportedChargeConflict: Boolean = false
)

internal class BenchmarkInvocationUsageCollector {
    private class Counters(val invocation: String?, var physical: String?, val role: String?) {
        val input = ProviderUsageCounter()
        val output = ProviderUsageCounter()
        val reasoning = ProviderUsageCounter()
        var charge: ProviderReportedCharge? = null
        var chargeConflict = false
    }
    private val owners = linkedMapOf<String, Counters>()
    private val currentPhysicalByInvocation = mutableMapOf<String, String>()
    var truncated: Boolean = false
        private set

    fun accept(event: ProviderEvent.Usage) {
        if (truncated) return
        val invocation = event.invocationId?.takeIf { it.isNotBlank() && it.length <= 256 }?.let(::benchmarkHash)
        val serializedPhysical = event.reasoningControlReceipt?.physicalAttemptId?.takeIf { it.isNotBlank() && it.length <= 256 }?.let(::benchmarkHash)
        val responsePhysical = event.providerResponseTiming?.physicalAttemptIdHash?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }
        if (serializedPhysical != null && responsePhysical != null && serializedPhysical != responsePhysical) {
            truncated = true
            return
        }
        val chargePhysical = event.reportedCharge?.physicalAttemptIdHash?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }
        if (chargePhysical != null && listOfNotNull(serializedPhysical, responsePhysical).any { it != chargePhysical }) {
            truncated = true
            return
        }
        val observedPhysical = serializedPhysical ?: responsePhysical ?: chargePhysical
        val role = event.advisoryRole?.let { if (it in setOf("intelligence-plan", "intelligence-review", "intelligence-repair")) it else "unknown-advisory" }
        val hasTokens = listOf(event.inputTokens, event.outputTokens, event.reasoningTokens).any { it != null && it >= 0 }
        // Transport metadata binds later usage-only frames to the current physical request.
        // A finish/timing-only frame without ownership must not create a second empty bill.
        if (!hasTokens && observedPhysical == null && event.reportedCharge == null) return
        val previousPhysical = invocation?.let(currentPhysicalByInvocation::get)
        val physical = observedPhysical ?: previousPhysical
        val key = physical ?: invocation ?: "unattributed:${role.orEmpty()}"
        if (physical != null && invocation != null && previousPhysical == null) {
            owners.remove(invocation)?.let { unbound ->
                if (key in owners || unbound.role != role) {
                    truncated = true
                } else {
                    unbound.physical = physical
                    owners[key] = unbound
                }
            }
        }
        if (key !in owners && owners.size >= 64) {
            truncated = true
            return
        }
        val owner = owners.getOrPut(key) { Counters(invocation, physical, role) }
        // One identity cannot become a different request or change its public/private role.
        if (owner.invocation != invocation || owner.physical != physical || owner.role != role) {
            truncated = true
            return
        }
        if (invocation != null && observedPhysical != null) currentPhysicalByInvocation[invocation] = observedPhysical
        owner.input.accept(event.inputTokens, event.cumulative, event.inputSource, event.phase)
        owner.output.accept(event.outputTokens, event.cumulative, event.outputSource, event.phase)
        owner.reasoning.accept(event.reasoningTokens, event.cumulative, event.outputSource, event.phase)
        event.reportedCharge?.let { reported ->
            val charge = if (reported.finalObservation && event.phase != dev.chungjungsoo.gptmobile.data.agent.ProviderUsagePhase.FINAL) reported.copy(issue = "charge_phase_conflict") else reported
            val previous = owner.charge
            // A final receipt is immutable. Replays are harmless; later contradictions stay visible.
            if (previous?.finalObservation == true && previous != charge) owner.chargeConflict = true
            if (previous?.finalObservation != true || charge.finalObservation) owner.charge = charge
        }
    }

    fun snapshot(): List<BenchmarkInvocationUsage> = owners.values.map { owner ->
        fun confidence(counter: ProviderUsageCounter): String = when {
            counter.value == null -> "unknown"
            measuredUsageSource(counter.source, counter.phase) -> "final_reported"
            counter.source.contains("estimated") -> "estimated"
            else -> "partial_observation"
        }
        BenchmarkInvocationUsage(
            owner.invocation, owner.physical, owner.role,
            owner.input.value?.toInt(), owner.output.value?.toInt(), owner.reasoning.value?.toInt(),
            owner.input.source, owner.output.source, confidence(owner.input), confidence(owner.output),
            owner.charge, owner.chargeConflict
        )
    }
}

internal fun benchmarkPrimaryFinishReason(previous: String?, event: ProviderEvent.Usage): String? =
    if (event.advisoryRole == null) event.finishReason ?: previous else previous

/** No last-frame or partial subtotal is presented as complete all-in token usage. */
internal fun benchmarkInvocationTokenTotal(sample: BenchmarkSample, input: Boolean): Long? {
    if (!sample.invocationUsageTracked || sample.rounds.any { it.invocationUsageTruncated }) return null
    val repair = sample.assistedOutcome?.repair
    if (repair != null && (!repair.invocationUsageTracked || repair.invocationUsageTruncated)) return null
    val records = (sample.rounds.flatMap { it.invocationUsage } + repair?.invocationUsage.orEmpty()).distinct()
    val physical = (sample.physicalRequestIds + sample.runtimeExecutions.mapNotNull { it.physicalAttemptId }).filter(String::isNotBlank).map(::benchmarkHash).toSet()
    if (records.isEmpty() && physical.isEmpty() && sample.requestDispatched == false && !sample.knownExecuted()) return 0L
    if (records.isEmpty() || physical.isEmpty()) return null
    val assigned = records.map { record ->
        val owner = record.physicalAttemptIdHash ?: physical.singleOrNull()?.takeIf { records.size == 1 && record.invocationIdHash != null } ?: return null
        if (owner !in physical) return null
        owner to record
    }
    if (assigned.map { it.first }.toSet() != physical || assigned.map { it.first }.distinct().size != assigned.size) return null
    val counts = assigned.map { (_, record) ->
        val count = if (input) record.inputTokens else record.outputTokens
        val confidence = if (input) record.inputConfidence else record.outputConfidence
        count?.toLong()?.takeIf { it >= 0 && confidence == "final_reported" } ?: return null
    }
    return counts.sum()
}
