package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.context.CapacityProvenance
import dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot
import dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary
import dev.chungjungsoo.gptmobile.data.context.PreparedTurnScope
import dev.chungjungsoo.gptmobile.data.context.PromptBudgets
import dev.chungjungsoo.gptmobile.data.context.PromptTextOrigin
import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
import dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard
import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext
import dev.chungjungsoo.gptmobile.data.context.RequestRejectionReceipt
import dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.currentCoroutineContext

/** The native serializer owns the bytes; this owner applies the same invariant to every candidate and dispatch. */
internal class LocalNativeRequestAdmission(
    private val runtime: RuntimeFingerprint,
    private val contextTokens: Int,
    private val templateIdentity: String,
    private val originalRequestLineage: String,
    private val fallbackPermissionRevision: String,
    private val role: String,
    private val onDispatched: () -> Unit
) {
    data class Envelope(
        val payload: String,
        val outputTokens: Int,
        val imageReserve: Long,
        val remainingResultBytes: Int,
        val toolSchema: String,
        val embeddedToolSchema: String?,
        val compactions: List<String>,
        val inputOrigins: List<PromptTextOrigin>,
        val historyOrigins: Map<Int, List<PromptTextOrigin>>
    )

    private val dispatchedRounds = AtomicLong()
    private val candidates = AtomicLong()

    suspend fun admit(envelope: Envelope, earlierRoundDispatched: Boolean, dispatch: Boolean): Int {
        val context = currentCoroutineContext()
        val guard = context[RequestAuthorizationGuard]
        guard?.validate?.invoke()
        val permission = guard?.revision ?: fallbackPermissionRevision
        val estimate = RequestAdmission.estimate(envelope.payload)
        val measured = estimate.copy(promptTokens = Math.addExact(estimate.promptTokens, envelope.imageReserve))
        val budget = PromptBudgets.capture(
            envelope.payload, measured, envelope.outputTokens.toLong(), contextTokens.toLong(), templateIdentity, originalRequestLineage,
            toolResultReserveTokens = (envelope.remainingResultBytes.coerceAtLeast(0).toLong() + 1) / 2,
            attachmentReserveTokens = envelope.imageReserve,
            toolSchema = envelope.toolSchema,
            embeddedToolSchema = envelope.embeddedToolSchema,
            deliberateCompactions = envelope.compactions,
            nativeInputOrigins = envelope.inputOrigins,
            nativeHistoryOrigins = envelope.historyOrigins
        )
        val ordinal = candidates.incrementAndGet()
        val admitted = try {
            RequestAdmission.prepare(
                envelope.payload, role,
                CapacitySnapshot(runtime, contextTokens.toLong(), provenance = CapacityProvenance.VERIFIED_ROUTE),
                measured, envelope.outputTokens.toLong(), permission,
                requireKnownCapacity = true,
                serializerRevision = "native-config-v2",
                promptBudget = budget,
                preparedTurnPlan = context[PreparedTurnScope]?.forRequest(role)
            )
        } catch (rejected: RequestCapacityException) {
            context[RequestDispatchContext]?.rejected(
                RequestRejectionReceipt.capture(envelope.payload, runtime, permission, dispatchedRounds.get() + 1, ordinal, earlierRoundDispatched, rejected),
                role
            )
            throw rejected
        }
        if (dispatch) {
            admitted.dispatchPayload(runtime, permission)
            val attemptId = PhysicalAttemptBoundary.dispatch(admitted.receipt)
            dispatchedRounds.incrementAndGet()
            onDispatched()
            context[RequestDispatchContext]?.serialized(envelope.payload, admitted.receipt.copy(physicalAttemptId = attemptId))
        }
        return Math.toIntExact(admitted.receipt.safetyTokens)
    }
}
