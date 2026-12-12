package dev.chungjungsoo.gptmobile.data.accounting

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.context.ExecutionRequestDetails
import dev.chungjungsoo.gptmobile.data.context.RequestAdmissionReceipt
import dev.chungjungsoo.gptmobile.data.context.RequestRejectionReceipt
import dev.chungjungsoo.gptmobile.data.context.ToolExecutionMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow

/** Observations never create another RequestConfigured event or restart token accounting. */
internal fun Flow<ProviderEvent>.withExecutionRequestObservations(
    invocationId: String,
    provider: String,
    role: String,
    admissions: () -> List<RequestAdmissionReceipt>,
    rejections: () -> List<RequestRejectionReceipt>,
    taskObjective: dev.chungjungsoo.gptmobile.data.agent.TaskObjectiveLineage? = null
): Flow<ProviderEvent> = flow {
    var configured: ProviderEvent.RequestConfigured? = null
    var latest: ExecutionRequestDetails? = null
    fun observation(): ExecutionRequestDetails? {
        val admitted = admissions()
        val rejected = rejections().lastOrNull { it.valid() }
        val last = admitted.lastOrNull()
        val rejectedLatest = rejected != null && rejected.physicalRound > admitted.size
        if (last == null && !rejectedLatest) return null
        val budget = if (rejectedLatest) rejected?.promptBudget else last?.promptBudget
        val settings = configured
        return ExecutionRequestDetails(
            invocationId = invocationId,
            role = role,
            physicalRound = if (rejectedLatest) requireNotNull(rejected).physicalRound.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() else admitted.size,
            runtime = settings?.actualRuntime?.take(120),
            accelerator = settings?.actualAccelerator?.take(40),
            onDevice = provider == "LITERT_LM",
            contextTokens = if (rejectedLatest) budget?.contextTokens else last?.contextTokens,
            outputTokens = if (rejectedLatest) budget?.outputAllowanceTokens else last?.outputTokens,
            promptTokens = if (rejectedLatest) budget?.promptTokens else last?.promptTokens,
            safetyTokens = if (rejectedLatest) budget?.let { Math.addExact(it.safetyTokens, it.toolResultReserveTokens) } else last?.safetyTokens,
            configuredOutputTokens = settings?.configuredProfileOutputTokens,
            capacityProvenance = if (rejectedLatest) rejected?.capacityProvenance?.name else last?.capacityProvenance?.name,
            tokenMeasurement = budget?.measurement?.name ?: last?.measurement?.name,
            toolMode = settings?.toolExecutionMode ?: ToolExecutionMode.UNKNOWN,
            admitted = !rejectedLatest,
            blocker = rejected?.reason.takeIf { rejectedLatest },
            taskObjective = taskObjective?.receipt()
        )
    }
    suspend fun publish() {
        val next = observation() ?: return
        if (next != latest) {
            latest = next
            emit(ProviderEvent.Notice("", executionRequest = next))
        }
    }
    this@withExecutionRequestObservations.catch { cause ->
        // The dispatch context retains a rejected round even if no adapter event followed it.
        if (cause !is CancellationException) publish()
        throw cause
    }.collect { event ->
        if (event is ProviderEvent.RequestConfigured && (event.invocationId == null || event.invocationId == invocationId)) {
            // Adapter updates are sparse: a changed tool mode or final runtime
            // observation does not erase settings already observed in this invocation.
            configured = event.copy(
                configuredProfileOutputTokens = event.configuredProfileOutputTokens ?: configured?.configuredProfileOutputTokens,
                actualRuntime = event.actualRuntime ?: configured?.actualRuntime,
                actualAccelerator = event.actualAccelerator ?: configured?.actualAccelerator,
                toolExecutionMode = event.toolExecutionMode ?: configured?.toolExecutionMode
            )
        }
        publish()
        emit(event)
    }
    publish()
}
