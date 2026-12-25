package dev.chungjungsoo.gptmobile.data.preview

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.data.dto.ApiState
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.event
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewSummaryNarratorTest {
    private val published = ArrayList<ApiState.ProgressCheckpoint>()
    private val prompts = ArrayList<String>()

    private class Reply(private val events: Flow<ProviderEvent>) : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = events
    }

    private fun says(text: String) = Reply(flowOf(ProviderEvent.TextDelta(text), ProviderEvent.Completed))

    private fun narrator(
        events: () -> Flow<List<ToolEvent>> = { emptyFlow() },
        admit: Boolean = true,
        reply: ((String) -> AgentProviderSession)? = { says(FOUND) }
    ) = PreviewSummaryNarrator(
        PreviewFixtures.RUN,
        "Compare three phones",
        events,
        reply?.let { answer ->
            { prompt ->
                prompts += prompt
                answer(prompt)
            }
        },
        admit = { admit },
        validate = {},
        publish = { published += it }
    )

    /** Every step is its own task, because searching and reading alternate. */
    private fun steps(count: Int, running: Boolean = true): List<ToolEvent> = (1..count).map { index ->
        event(index, if (index % 2 == 1) "web_search" else "read_url", """{"url":"https://example.org/$index"}""", if (running && index == count) ToolEventStatus.RUNNING else ToolEventStatus.COMPLETED)
            .copy(result = "Phone $index costs 299 euros")
    }

    @Test fun aSummaryFollowsThreeFinishedTasksAndNamesTheLastOne() = runTest {
        val narrator = narrator()
        for (count in 1..3) narrator.update(steps(count))
        assertTrue("Too little is finished", published.isEmpty())
        narrator.update(steps(4))
        assertEquals(listOf(FOUND), published.map { it.text })
        assertEquals(PreviewNotes.summaryId(3), published.single().progressId)
        assertTrue(published.single().modelAuthored)
        assertTrue(prompts.single().contains("Phone 2 costs 299 euros"))
        for (count in 4..6) narrator.update(steps(count))
        assertEquals("The next one needs three more tasks", 1, published.size)
        narrator.update(steps(7))
        assertEquals(PreviewNotes.summaryId(6), published.last().progressId)
    }

    @Test fun modelCallsAreLimitedAndTheAppWritesTheRest() = runTest {
        val narrator = narrator()
        for (count in 1..25) narrator.update(steps(count))
        assertEquals(8, published.size)
        assertEquals(PreviewSummaryNarrator.MAXIMUM_MODEL_CALLS, prompts.size)
        assertTrue(published.drop(4).none { it.modelAuthored })
    }

    @Test fun withoutAModelTheAppStatesOnlyRecordedFacts() = runTest {
        val events = steps(4).toMutableList()
        events[1] = events[1].copy(status = ToolEventStatus.FAILED, isError = true, error = "NETWORK_TIMEOUT")
        narrator(reply = null).update(events)
        val text = published.single().text
        assertFalse(published.single().modelAuthored)
        assertEquals("Done so far: web search. 1 of the 3 steps did not finish: the source did not answer in time. Now: reading a web page · example.org.", text)
    }

    @Test fun aRejectedReplyFallsBackAndStopsFurtherRequests() = runTest {
        val replies = listOf(
            says("Phone 9 costs 777 euros today. It is the best one of them all by far."),
            Reply(flowOf(ProviderEvent.TextDelta("Half a sentence without an end"))),
            Reply(flowOf(ProviderEvent.Failed("busy"))),
            Reply(flow { error("network") }),
            Reply(flow { awaitCancellation() })
        )
        for (reply in replies) {
            published.clear()
            prompts.clear()
            val narrator = narrator { reply }
            for (count in 1..7) narrator.update(steps(count))
            assertEquals(2, published.size)
            assertTrue(published.none { it.modelAuthored })
            assertEquals("One failure ends the extra requests", 1, prompts.size)
        }
    }

    @Test fun aSpentAllowanceSendsNoRequest() = runTest {
        narrator(admit = false).update(steps(4))
        assertTrue(prompts.isEmpty())
        assertEquals(1, published.size)
    }

    @Test fun theModelsOwnFindingReplacesASummary() = runTest {
        val narrator = narrator()
        narrator.observe(ApiState.ProgressCheckpoint("The first phone is out of stock.", modelAuthored = true))
        narrator.update(steps(4))
        assertTrue(published.isEmpty())
    }

    @Test fun nothingIsPublishedOnceTheAnswerIsOnScreen() = runTest {
        val narrator = narrator()
        narrator.observe(ApiState.Success("The answer"))
        narrator.update(steps(4))
        assertTrue(published.isEmpty())
    }

    @Test fun aSlowSummaryNeverHoldsUpTheAnswer() = runTest {
        val asked = CompletableDeferred<Unit>()
        val slow = narrator({ MutableStateFlow(steps(4)) }) {
            Reply(
                flow {
                    asked.complete(Unit)
                    awaitCancellation()
                }
            )
        }
        val sent = ArrayList<ApiState>()
        PreviewSummaryNarrator.forward(
            flow {
                asked.await()
                emit(ApiState.Success("The answer"))
                emit(ApiState.Done)
            },
            slow
        ) { sent += it }
        assertEquals(listOf(ApiState.Success("The answer"), ApiState.Done), sent)
        assertTrue(published.isEmpty())
        assertEquals("No time was spent waiting", 0L, testScheduler.currentTime)
    }

    @Test fun unreadableRecordsCostASummaryAndNeverTheAnswer() = runTest {
        for (broken in listOf<() -> Flow<List<ToolEvent>>>({ error("no database") }, { flow { error("lost while reading") } })) {
            val sent = ArrayList<ApiState>()
            PreviewSummaryNarrator.forward(flowOf(ApiState.Success("The answer"), ApiState.Done), narrator(broken)) { sent += it }
            assertEquals(listOf(ApiState.Success("The answer"), ApiState.Done), sent)
        }
    }

    @Test fun anotherRunsStepsAreIgnored() = runTest {
        narrator({ flowOf(steps(4).map { it.copy(runId = "run-2") }) }).run()
        assertTrue(published.isEmpty())
    }

    private companion object {
        const val FOUND = "All three phones cost 299 euros. Only the second one is sold without a contract."
    }
}
