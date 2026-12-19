package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.context.CapacityProvenance
import dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot
import dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority
import dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary
import dev.chungjungsoo.gptmobile.data.context.PreparedTurnScope
import dev.chungjungsoo.gptmobile.data.context.PromptBudgets
import dev.chungjungsoo.gptmobile.data.context.PromptTextOrigin
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
import dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard
import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext
import dev.chungjungsoo.gptmobile.data.context.RequestRejectionReceipt
import dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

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

    suspend fun admit(
        envelope: Envelope,
        earlierRoundDispatched: Boolean,
        dispatch: Boolean,
        onPhysicalAdmission: suspend (String) -> Unit = {}
    ): Int {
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
            onPhysicalAdmission(attemptId)
        }
        return Math.toIntExact(admitted.receipt.safetyTokens)
    }
}

/** Explicit intent never expands the hard reasoning or schema constraints. */
internal fun nativeThinkingEnabled(
    configured: Boolean,
    advertisedSupport: Boolean?,
    constraints: RequestConstraints
): Boolean = when {
    constraints.finalResponseSchemaJson != null || !constraints.allowReasoning -> false
    constraints.reasoningModeOverride == ReasoningMode.OFF -> false
    constraints.reasoningModeOverride == ReasoningMode.ON -> advertisedSupport == true
    else -> constraints.reasoningEnabled(configured) && advertisedSupport != false
}

/** The native admission envelope records this Boolean, not observed model computation. */
internal fun nativeReasoningControlReceipt(
    platform: PlatformV2,
    constraints: RequestConstraints,
    thinkingEnabled: Boolean,
    attemptId: String
): ReasoningControlReceipt? {
    if (constraints.intelligenceEffort == null && constraints.reasoningModeOverride == null) return null
    val requested = constraints.reasoningModeOverride ?: ReasoningMode.AUTO
    return ReasoningControlReceipt(
        disableRequested = !constraints.allowReasoning || requested == ReasoningMode.OFF,
        transmittedControl = "native_config.thinking=$thinkingEnabled",
        transmitsDisable = !thinkingEnabled,
        providerSupport = "UNVERIFIED",
        profileRevision = ConfiguredDispatchAuthority.profileRevision(platform),
        configuredProfileReasoning = platform.reasoning,
        requestedMode = requested.name,
        requestedAllowReasoning = constraints.allowReasoning,
        requestedMaximizeReasoning = constraints.maximizeReasoning,
        serializedControls = buildJsonObject { put("native_config.thinking", thinkingEnabled) },
        physicalAttemptId = attemptId,
        requestedIntelligenceEffort = constraints.intelligenceEffort,
        reasoningPreferenceSource = constraints.reasoningPreferenceSource
    )
}
