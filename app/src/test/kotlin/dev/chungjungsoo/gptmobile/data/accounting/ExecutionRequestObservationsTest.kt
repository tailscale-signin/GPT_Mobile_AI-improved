package dev.chungjungsoo.gptmobile.data.accounting

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.context.CapacityProvenance
import dev.chungjungsoo.gptmobile.data.context.PromptBudgetReceipt
import dev.chungjungsoo.gptmobile.data.context.RequestAdmissionReceipt
import dev.chungjungsoo.gptmobile.data.context.RequestRejectionReceipt
import dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint
import dev.chungjungsoo.gptmobile.data.context.TokenMeasurementKind
import dev.chungjungsoo.gptmobile.data.context.ToolExecutionMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExecutionRequestObservationsTest {
    @Test fun ordinaryRequestDetailsCarryOnlyTheAcceptedObjectiveReceipt() = runBlocking {
        val objective = dev.chungjungsoo.gptmobile.data.agent.TaskObjectiveLineage.accepted("41:23", "Confidential task wording", "run-a")
        val events = flow<ProviderEvent> { emit(ProviderEvent.Completed) }
            .withExecutionRequestObservations("invocation", "OPENAI", "primary", { listOf(admission) }, { emptyList() }, objective).toList()
        val detail = requireNotNull(events.filterIsInstance<ProviderEvent.Notice>().single().executionRequest)
        assertEquals(objective.receipt(), detail.taskObjective)
        assertFalse(detail.taskObjective.toString().contains("Confidential"))
        assertTrue(detail.admitted)
        assertEquals(1, events.count { it is ProviderEvent.Completed })
    }

    private val runtime = RuntimeFingerprint("local", "native", "1", "model", "model", "runtime", "template", "allocation")
    private val admission = RequestAdmissionReceipt("primary", "native-config-v2", runtime, "authority", 100, 256, 25, 8192, CapacityProvenance.VERIFIED_ROUTE, TokenMeasurementKind.UTF8_ESTIMATE, true)
    private val budget = PromptBudgetReceipt(originalRequestLineage = "a".repeat(64), tokenizerIdentity = "utf8", templateIdentity = "template", toolSchemaHash = "b".repeat(64), measurement = TokenMeasurementKind.UTF8_ESTIMATE, components = emptyList(), promptTokens = 6152, safetyTokens = 1538, toolResultReserveTokens = 1637, attachmentReserveTokens = 0, outputAllowanceTokens = 256, contextTokens = 8192)
    private val rejection = RequestRejectionReceipt(requestSha256 = "a".repeat(64), runtimeSha256 = "b".repeat(64), modelSha256 = "c".repeat(64), templateSha256 = "d".repeat(64), authoritySha256 = "e".repeat(64), physicalRound = 2, candidateOrdinal = 1, earlierRoundDispatched = true, reason = "CONTEXT_CAPACITY_EXCEEDED", promptBudget = budget, capacityProvenance = CapacityProvenance.VERIFIED_ROUTE)

    @Test fun noExtraConfiguredEventOrUsageIsInventedForARejectedPhysicalRound() = runBlocking {
        val admissions = mutableListOf<RequestAdmissionReceipt>()
        val rejections = mutableListOf<RequestRejectionReceipt>()
        val received = mutableListOf<ProviderEvent>()
        val failure = runCatching {
            flow {
                emit(ProviderEvent.RequestConfigured(configuredProfileOutputTokens = 16384, actualRuntime = "LITERT_LM", toolExecutionMode = ToolExecutionMode.PROMPT_BRIDGE))
                admissions += admission
                emit(ProviderEvent.TextDelta("First round"))
                rejections += rejection
                throw IllegalStateException("admission rejected")
            }.withExecutionRequestObservations("invocation", "LITERT_LM", "primary", { admissions }, { rejections }).toList(received)
        }
        assertTrue(failure.isFailure)
        assertEquals(1, received.filterIsInstance<ProviderEvent.RequestConfigured>().size)
        assertTrue(received.filterIsInstance<ProviderEvent.Usage>().isEmpty())
        val detail = requireNotNull(received.filterIsInstance<ProviderEvent.Notice>().last().executionRequest)
        assertFalse(detail.admitted)
        assertEquals(2, detail.physicalRound)
        assertEquals(3175L, detail.safetyTokens)
        assertEquals(8192L, detail.contextTokens)
        assertEquals(256L, detail.outputTokens)
        assertEquals("VERIFIED_ROUTE", detail.capacityProvenance)
        assertEquals(ToolExecutionMode.PROMPT_BRIDGE, detail.toolMode)
    }

    @Test fun sparseToolAndRuntimeUpdatesPreserveTheCurrentInvocationsKnownSettings() = runBlocking {
        val admissions = mutableListOf<RequestAdmissionReceipt>()
        val events = flow {
            emit(ProviderEvent.RequestConfigured(configuredProfileOutputTokens = 16384, actualRuntime = "LITERT_LM", actualAccelerator = "GPU", toolExecutionMode = ToolExecutionMode.PROMPT_BRIDGE))
            admissions += admission
            emit(ProviderEvent.TextDelta("Answer"))
            emit(ProviderEvent.RequestConfigured(toolExecutionMode = ToolExecutionMode.NONE))
            emit(ProviderEvent.RequestConfigured(actualRuntime = "LITERT_LM", actualAccelerator = "CPU"))
            emit(ProviderEvent.Completed)
        }.withExecutionRequestObservations("invocation", "LITERT_LM", "primary", { admissions }, { emptyList() }).toList()
        val detail = requireNotNull(events.filterIsInstance<ProviderEvent.Notice>().last().executionRequest)
        assertEquals(16384, detail.configuredOutputTokens)
        assertEquals("LITERT_LM", detail.runtime)
        assertEquals("CPU", detail.accelerator)
        assertEquals(ToolExecutionMode.NONE, detail.toolMode)
        assertEquals(1, detail.physicalRound)
        assertTrue(detail.admitted)
        assertEquals(3, events.filterIsInstance<ProviderEvent.RequestConfigured>().size)
    }

    @Test fun anotherInvocationCannotReplaceThisRequestsObservedRuntimeOrToolMode() = runBlocking {
        val events = flow {
            emit(ProviderEvent.RequestConfigured(configuredProfileOutputTokens = 2048, actualRuntime = "LITERT_LM", toolExecutionMode = ToolExecutionMode.PROMPT_BRIDGE))
            emit(ProviderEvent.RequestConfigured(invocationId = "private-helper", actualRuntime = "CLOUD", toolExecutionMode = ToolExecutionMode.NATIVE))
            emit(ProviderEvent.Completed)
        }.withExecutionRequestObservations("invocation", "LITERT_LM", "primary", { listOf(admission) }, { emptyList() }).toList()
        val detail = requireNotNull(events.filterIsInstance<ProviderEvent.Notice>().last().executionRequest)
        assertEquals("LITERT_LM", detail.runtime)
        assertEquals(ToolExecutionMode.PROMPT_BRIDGE, detail.toolMode)
        assertEquals(2048, detail.configuredOutputTokens)
    }

    @Test fun aLaterAdmittedCandidateSupersedesTheRejectedCandidateForThatPhysicalRound() = runBlocking {
        val admissions = mutableListOf(admission)
        val rejections = mutableListOf<RequestRejectionReceipt>()
        val events = flow {
            emit(ProviderEvent.TextDelta("First round"))
            rejections += rejection
            emit(ProviderEvent.Notice("Capacity replanned"))
            admissions += admission.copy(outputTokens = 128)
            emit(ProviderEvent.TextDelta("Second round"))
            emit(ProviderEvent.Completed)
        }.withExecutionRequestObservations("invocation", "LITERT_LM", "primary", { admissions }, { rejections }).toList()
        val details = events.filterIsInstance<ProviderEvent.Notice>().mapNotNull { it.executionRequest }
        assertTrue(details.any { it.physicalRound == 2 && !it.admitted })
        assertEquals(2, details.last().physicalRound)
        assertEquals(128L, details.last().outputTokens)
        assertTrue(details.last().admitted)
        assertEquals(null, details.last().blocker)
        assertTrue(events.filterIsInstance<ProviderEvent.Usage>().isEmpty())
    }

    @Test fun cancellationDoesNotResumeAStreamToPublishDetails() = runBlocking {
        val received = mutableListOf<ProviderEvent>()
        val failure = runCatching {
            flow<ProviderEvent> { throw CancellationException("cancelled") }
                .withExecutionRequestObservations("invocation", "LITERT_LM", "primary", { listOf(admission) }, { emptyList() }).toList(received)
        }
        assertTrue(failure.exceptionOrNull() is CancellationException)
        assertTrue(received.isEmpty())
    }
}
