package dev.chungjungsoo.gptmobile.data.queue

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class FollowUpAdmissionTest {
    private val prompt = PendingPrompt("one", 7, "Only compare Canadian prices", "{}", 1)

    @Test fun preparationWithoutAWriterCannotConsumeTheMessage() = runTest {
        val pending = MutableStateFlow(listOf(prompt))
        val inbox = FollowUpInbox(backgroundScope, pending, { true }, {
            pending.value = emptyList()
            true
        }, nowMs = { testScheduler.currentTime }, deferUntilDelivery = true)
        advanceTimeBy(10_000)
        assertTrue(inbox.hasPendingAddition())
        assertTrue(inbox.snapshot().isEmpty())
        inbox.close()
        assertEquals(listOf(prompt), pending.value)
    }

    @Test fun additionDuringSearchIsAppliedBeforeTheFirstWriterRequestWithoutAnotherGracePeriod() = runTest {
        val pending = MutableStateFlow(listOf(prompt))
        var transfers = 0
        val inbox = FollowUpInbox(backgroundScope, pending, { true }, {
            transfers++
            pending.value = emptyList()
            true
        }, nowMs = { testScheduler.currentTime }, deferUntilDelivery = true)
        advanceTimeBy(5000)
        assertEquals(0, transfers)
        val called = mutableListOf<String>()
        fun session(request: String) = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) =
                flowOf(ProviderEvent.TextDelta("Prices in CAD"), ProviderEvent.Completed).also { called += request }
        }
        val writer = FollowUpAgentSession(session("original only"), inbox) { additions, draft, exchanges ->
            assertTrue(exchanges.isEmpty())
            session(followUpRequestText("Compare prices", additions, draft))
        }
        val events = writer.streamRound(emptyList(), emptyList()).toList()
        assertEquals(5000L, testScheduler.currentTime)
        assertEquals(1, transfers)
        assertTrue(called.single().startsWith("Compare prices"))
        assertTrue(called.single().contains(prompt.text))
        assertEquals(1, events.count { it == ProviderEvent.Completed })
    }

    @Test fun cancelledDraftCannotSteerAfterPreparationCompletes() = runTest {
        val pending = MutableStateFlow(listOf(prompt))
        val inbox = FollowUpInbox(backgroundScope, pending, { true }, {
            error("Withdrawn draft was consumed")
        }, nowMs = { testScheduler.currentTime }, deferUntilDelivery = true)
        advanceTimeBy(1000)
        pending.value = emptyList()
        runCurrent()
        advanceTimeBy(5000)
        inbox.beginDelivery()
        assertFalse(inbox.hasPendingAddition())
        assertTrue(inbox.snapshot().isEmpty())
        inbox.close()
    }
}
