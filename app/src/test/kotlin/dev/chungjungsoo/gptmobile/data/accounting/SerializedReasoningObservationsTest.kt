package dev.chungjungsoo.gptmobile.data.accounting

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SerializedReasoningObservationsTest {
    private fun receipt(id: String) = ReasoningControlReceipt.fromPayload("{\"reasoning\":{\"enabled\":false}}", false).copy(physicalAttemptId = id)

    @Test fun identicalControlsOnPhysicalRetriesAppearAsOwnedSettingsWithoutTokenUsage() = runTest {
        val admitted = mutableListOf<ReasoningControlReceipt>()
        val events = flow<ProviderEvent> {
            admitted += receipt("first-physical")
            emit(ProviderEvent.TextDelta("first"))
            admitted += receipt("retry-physical")
            emit(ProviderEvent.TextDelta("second"))
            emit(ProviderEvent.Completed)
        }.withSerializedReasoningObservations("invocation") { admitted.toList() }.toList()
        val settings = events.filterIsInstance<ProviderEvent.RequestConfigured>()
        assertEquals(listOf("first-physical", "retry-physical"), settings.map { it.reasoningControlReceipt?.physicalAttemptId })
        assertTrue(settings.all { it.invocationId == "invocation" })
        assertEquals(5, events.size)
        assertTrue(events.first() is ProviderEvent.RequestConfigured)
        assertFalse(events.any { it is ProviderEvent.Usage })
    }

    @Test fun admittedFailureBeforeAnyResponsePreservesSettingsAndTheOriginalException() = runTest {
        val admitted = mutableListOf<ReasoningControlReceipt>()
        val seen = mutableListOf<ProviderEvent>()
        val transportFailure = IOException("connection failed")
        val failure = runCatching {
            flow<ProviderEvent> {
                admitted += receipt("failed-physical")
                throw transportFailure
            }.withSerializedReasoningObservations("invocation") { admitted.toList() }.collect { seen += it }
        }.exceptionOrNull()
        assertSame(transportFailure, failure)
        assertEquals("failed-physical", (seen.single() as ProviderEvent.RequestConfigured).reasoningControlReceipt?.physicalAttemptId)
        assertFalse(seen.any { it is ProviderEvent.Usage || it is ProviderEvent.Completed })
    }

    @Test fun noAdapterReceiptNeverManufacturesSettingsFromTheProfile() = runTest {
        val events = flowOf<ProviderEvent>(ProviderEvent.Completed).withSerializedReasoningObservations("invocation") { emptyList() }.toList()
        assertEquals(listOf(ProviderEvent.Completed), events)
    }

    @Test fun canceledCollectionDoesNotResumeToPublishAnotherSettingsEvent() = runTest {
        val admitted = mutableListOf<ReasoningControlReceipt>()
        val seen = mutableListOf<ProviderEvent>()
        val stopped = CancellationException("stopped")
        val failure = runCatching {
            flow<ProviderEvent> {
                admitted += receipt("canceled-physical")
                throw stopped
            }.withSerializedReasoningObservations("invocation") { admitted.toList() }.collect { seen += it }
        }.exceptionOrNull()
        assertSame(stopped, failure)
        assertTrue(seen.isEmpty())
    }

    @Test fun downstreamFailureIsNotMistakenForAProviderRetryOrRetirement() = runTest {
        val admitted = mutableListOf<ReasoningControlReceipt>()
        val storageFailure = IllegalStateException("storage unavailable")
        var responses = 0
        val failure = runCatching {
            flow<ProviderEvent> {
                admitted += receipt("physical")
                emit(ProviderEvent.Completed)
            }.withSerializedReasoningObservations("invocation") { admitted.toList() }.collect {
                responses++
                throw storageFailure
            }
        }.exceptionOrNull()
        assertSame(storageFailure, failure)
        assertEquals(1, responses)
    }
}
