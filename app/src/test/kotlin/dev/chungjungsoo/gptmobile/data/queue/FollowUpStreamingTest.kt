package dev.chungjungsoo.gptmobile.data.queue

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class FollowUpStreamingTest {
    private fun provider(internalTools: Boolean = false, block: suspend FlowCollector<ProviderEvent>.() -> Unit) = object : AgentProviderSession {
        override val handlesToolsInternally = internalTools
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow(block)
    }

    private fun prompt(id: String, text: String) = PendingPrompt(id, 7, text, "{}", 1)

    @Test fun acceptedCorrectionReachesTheSameAnswerBeforeTheOldStreamFinishes() = runTest {
        val pending = MutableStateFlow<List<PendingPrompt>>(emptyList())
        val inbox = FollowUpInbox(backgroundScope, pending, { true }, {
            pending.value = emptyList()
            true
        }, nowMs = { testScheduler.currentTime })
        var cleanedUp = false
        val handoffs = mutableListOf<String>()
        val session = FollowUpAgentSession(
            provider {
                try {
                    emit(ProviderEvent.TextDelta("Already shown"))
                    emit(ProviderEvent.Usage(10, 2, 12))
                    pending.value = listOf(prompt("a", "Actually, use Canadian dollars"))
                    delay(60_000)
                    emit(ProviderEvent.TextDelta("Stale US prices"))
                    emit(ProviderEvent.Completed)
                } finally {
                    cleanedUp = true
                }
            },
            inbox
        ) { instruction, tail, _ ->
            assertTrue(cleanedUp)
            assertEquals("Already shown", tail)
            handoffs += instruction
            provider {
                emit(ProviderEvent.TextDelta("CAD prices"))
                emit(ProviderEvent.Usage(14, 3, 17))
                emit(ProviderEvent.Completed)
            }
        }
        val events = mutableListOf<ProviderEvent>()
        val job = launch { session.streamRound(emptyList(), emptyList()).toList(events) }
        advanceTimeBy(2999)
        assertFalse(cleanedUp)
        advanceTimeBy(1)
        runCurrent()
        assertTrue("The superseded stream must be closed at admission", job.isCompleted)
        assertTrue(handoffs.single().contains("Canadian dollars"))
        assertTrue(handoffs.single().contains("supersedes"))
        assertEquals("Already shown\n\nCAD prices", events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
        assertEquals(29, events.filterIsInstance<ProviderEvent.Usage>().sumOf { it.totalTokens ?: 0 })
        assertEquals(1, events.count { it == ProviderEvent.Completed })
    }

    @Test fun consecutiveUpdatesDuringThinkingAndStreamingPreserveOrderAndExcludeHiddenReasoning() = runTest {
        val first = prompt("a", "Include dates")
        val second = prompt("b", "Use a table")
        val pending = MutableStateFlow(listOf(first))
        val inbox = FollowUpInbox(backgroundScope, pending, { true }, {
            pending.value = emptyList()
            true
        }, nowMs = { testScheduler.currentTime })
        val requests = mutableListOf<Pair<String, String>>()
        val session = FollowUpAgentSession(
            provider {
                emit(ProviderEvent.ThinkingDelta("private thought"))
                delay(30_000)
                emit(ProviderEvent.Completed)
            },
            inbox
        ) { instruction, tail, _ ->
            requests += instruction to tail
            provider {
                if (requests.size == 1) {
                    emit(ProviderEvent.TextDelta("Intro"))
                    pending.value = listOf(second)
                    delay(30_000)
                    emit(ProviderEvent.TextDelta("obsolete"))
                } else {
                    emit(ProviderEvent.TextDelta("Table"))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertEquals(6000L, testScheduler.currentTime)
        assertEquals(2, requests.size)
        assertEquals("", requests.first().second)
        assertEquals("Intro", requests.last().second)
        assertTrue(requests.last().first.indexOf(first.text) in 0 until requests.last().first.indexOf(second.text))
        assertFalse(requests.toString().contains("private thought"))
        assertEquals("Intro\n\nTable", events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
        assertEquals(1, events.count { it == ProviderEvent.Completed })
    }

    @Test fun toolAndNativeRoundsKeepTheirOwnerUntilASafeBoundary() = runTest {
        for (internal in listOf(false, true)) {
            val pending = MutableStateFlow(listOf(prompt("a", "Add citations")))
            val inbox = FollowUpInbox(backgroundScope, pending, { true }, {
                pending.value = emptyList()
                true
            }, nowMs = { testScheduler.currentTime })
            var finished = false
            val call = ProviderEvent.ToolCall("read", "read_url", JsonObject(emptyMap()))
            val session = FollowUpAgentSession(
                provider(internal) {
                    emit(ProviderEvent.TextDelta("Intro"))
                    if (!internal) emit(call)
                    delay(5000)
                    finished = true
                    emit(ProviderEvent.Completed)
                },
                inbox
            ) { _, _, _ ->
                assertTrue(finished && internal)
                provider { emit(ProviderEvent.Completed) }
            }
            val result = session.streamRound(emptyList(), emptyList()).toList()
            assertTrue(finished)
            assertEquals(if (internal) 0 else 1, result.count { it == call })
            assertEquals(1, result.count { it == ProviderEvent.Completed })
            inbox.close()
        }
    }

    @Test fun eligibleWriterCanRedirectWhileWaitingForItsFirstToken() = runTest {
        val correction = prompt("a", "Actually, compare Canadian prices")
        val pending = MutableStateFlow(listOf(correction))
        val inbox = FollowUpInbox(backgroundScope, pending, { true }, {
            pending.value = emptyList()
            true
        }, nowMs = { testScheduler.currentTime })
        var closed = false
        val waiting = object : AgentProviderSession {
            override val supportsIntelligenceRunControl = true
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                try {
                    emit(ProviderEvent.RequestConfigured(requestedOutputTokens = 512))
                    delay(60_000)
                    emit(ProviderEvent.Failed("Stale request timed out"))
                } finally {
                    closed = true
                }
            }
        }
        val session = FollowUpAgentSession(waiting, inbox) { instruction, draft, _ ->
            assertTrue(closed)
            assertTrue(draft.isEmpty())
            assertTrue(correction.text in instruction)
            provider {
                emit(ProviderEvent.TextDelta("Canadian prices"))
                emit(ProviderEvent.Completed)
            }
        }
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertEquals(FollowUpInbox.GRACE_MS, testScheduler.currentTime)
        assertEquals("Canadian prices", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertTrue(events.none { it is ProviderEvent.Failed })
        assertEquals(1, events.count { it == ProviderEvent.Completed })
    }

    @Test fun controllableWriterWithPendingToolsWaitsForTheToolCall() = runTest {
        val pending = MutableStateFlow(listOf(prompt("a", "Add citations")))
        val inbox = FollowUpInbox(backgroundScope, pending, { true }, { true }, nowMs = { testScheduler.currentTime })
        val call = ProviderEvent.ToolCall("r", "read", JsonObject(emptyMap()))
        val waiting = object : AgentProviderSession {
            override val supportsIntelligenceRunControl = true
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                delay(5000)
                emit(call)
                emit(ProviderEvent.Completed)
            }
        }
        val session = FollowUpAgentSession(waiting, inbox) { _, _, _ -> error("The pending tool must finish first") }
        val read = AgentToolDefinition("read", "Read source", JsonObject(emptyMap()))
        val events = session.streamRound(listOf(read), emptyList()).toList()
        assertEquals(5000L, testScheduler.currentTime)
        assertEquals(call, events.filterIsInstance<ProviderEvent.ToolCall>().single())
        inbox.close()
    }

    @Test fun handoffKeepsReasoningUsageAndStopReasonSeparateFromPrivateWork() = runTest {
        val pending = MutableStateFlow(listOf(prompt("a", "Include a summary")))
        val inbox = FollowUpInbox(backgroundScope, pending, { true }, {
            pending.value = emptyList()
            true
        }, nowMs = { testScheduler.currentTime })
        val advisor = ProviderEvent.Usage(100, 15, 115, invocationId = "private", advisoryRole = "review")
        val session = FollowUpAgentSession(
            provider {
                emit(ProviderEvent.TextDelta("Draft"))
                emit(ProviderEvent.Usage(10, 2, 12, reasoningTokens = 1, invocationId = "first"))
                emit(advisor)
                emit(ProviderEvent.Usage(10, 4, 14, reasoningTokens = 3, invocationId = "first"))
                delay(60_000)
            },
            inbox
        ) { _, _, _ ->
            provider {
                emit(ProviderEvent.Usage(21, 8, 29, reasoningTokens = 5, invocationId = "second"))
                emit(ProviderEvent.TextDelta("Summary"))
                emit(ProviderEvent.Usage(invocationId = "second", finishReason = "length"))
                emit(ProviderEvent.Completed)
            }
        }
        val usage = session.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.Usage>()
        assertEquals(advisor, usage.single { it.advisoryRole != null })
        val public = usage.filter { it.advisoryRole == null }
        assertEquals(listOf("first", "second"), public.map { it.invocationId })
        assertEquals(listOf(14, 29), public.map { it.totalTokens })
        assertEquals(listOf(3, 5), public.map { it.reasoningTokens })
        assertEquals("length", public.last().finishReason)
    }

    @Test fun userStopWhileStreamingNeverRestartsTheProvider() = runTest {
        val pending = MutableStateFlow(listOf(prompt("a", "More details")))
        val inbox = FollowUpInbox(backgroundScope, pending, { true }, { true }, nowMs = { testScheduler.currentTime })
        val session = FollowUpAgentSession(
            provider {
                emit(ProviderEvent.TextDelta("Partial"))
                awaitCancellation()
            },
            inbox
        ) { _, _, _ -> error("Stop must win") }
        val job = launch { session.streamRound(emptyList(), emptyList()).toList() }
        advanceTimeBy(2999)
        job.cancelAndJoin()
        inbox.close()
        advanceTimeBy(5000)
        assertTrue(inbox.snapshot().isEmpty())
    }
}
