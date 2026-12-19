package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.research.researchHash
import java.util.Collections
import kotlinx.serialization.Serializable

/** A prepared physical round that never dispatched. No prompt, tool arguments or model path is retained. */
@Serializable
data class RequestRejectionReceipt(
    val schema: Int = 1,
    val requestSha256: String,
    val runtimeSha256: String,
    val modelSha256: String,
    val templateSha256: String,
    val authoritySha256: String,
    val physicalRound: Long,
    val candidateOrdinal: Long,
    val earlierRoundDispatched: Boolean,
    val reason: String,
    val promptBudget: PromptBudgetReceipt,
    val capacityProvenance: CapacityProvenance = CapacityProvenance.UNKNOWN,
    val dispatched: Boolean = false
) {
    fun valid(): Boolean = listOf(requestSha256, runtimeSha256, modelSha256, templateSha256, authoritySha256).all {
        it.matches(Regex("[a-f0-9]{64}"))
    } &&
        physicalRound > 0 &&
        candidateOrdinal > 0 &&
        !dispatched &&
        reason in RequestCapacityException.CODES

    internal fun frozen(): RequestRejectionReceipt = copy(
        promptBudget = promptBudget.copy(
            components = Collections.unmodifiableList(promptBudget.components.toList()),
            deliberateCompactions = Collections.unmodifiableList(promptBudget.deliberateCompactions.toList())
        )
    )

    internal companion object {
        fun capture(payload: String, runtime: RuntimeFingerprint, authority: String, physicalRound: Long, candidateOrdinal: Long, earlierRoundDispatched: Boolean, rejection: RequestCapacityException, capacityProvenance: CapacityProvenance = rejection.capacityObservation?.capacity?.provenance ?: CapacityProvenance.UNKNOWN): RequestRejectionReceipt = RequestRejectionReceipt(
            requestSha256 = researchHash(payload),
            runtimeSha256 = researchHash(runtime.toString()),
            modelSha256 = researchHash(runtime.resolvedModel.orEmpty()),
            templateSha256 = researchHash(runtime.templateRevision.orEmpty()),
            authoritySha256 = researchHash(authority),
            physicalRound = physicalRound,
            candidateOrdinal = candidateOrdinal,
            earlierRoundDispatched = earlierRoundDispatched,
            reason = rejection.code,
            promptBudget = requireNotNull(rejection.budget),
            capacityProvenance = capacityProvenance
        ).frozen()
    }
}
