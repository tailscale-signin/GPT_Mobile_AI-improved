package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkInstantReplayCampaignTest {
    @Test
    fun completedTextWithoutPhysicalDispatchReceiptsIsNotAQualifiedSample() = runTest {
        val task = "Latest news in Toronto"
        val url = "https://example.org/news"
        val results = runInstantReplayTrials(task, mapOf(url to "Source: $url\nA fictional result was announced."), 1, 2000, false) { _, run, invocation, _ ->
            invocation("$run-invocation")
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    emit(ProviderEvent.TextDelta("A fictional result was announced. [Source]($url)"))
                    emit(ProviderEvent.Completed)
                }
            }
        }
        assertEquals(2, results.size)
        assertTrue(results.all { it.outcome == "UNVERIFIED_DISPATCH" && it.physicalRequestIds.isEmpty() })
    }

    @Test
    fun pairedTrialsAlternateOrderAndKeepRunAndFixtureIdentities() = runTest {
        val task = "Latest news in Toronto"
        val url = "https://example.org/news"
        val retained = mutableListOf<BenchmarkInstantReplaySample>()
        val results = runInstantReplayTrials(task, mapOf(url to "Source: $url\nA fictional result was announced."), 2, 2000, false, { retained.add(it) }) { turns, run, invocation, physical ->
            val context = requireNotNull(currentCoroutineContext()[BenchmarkRequestContext])
            assertEquals(BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1, context.executionPolicy)
            assertTrue(turns.single().userMessage.content.contains(url))
            invocation("$run-invocation")
            physical("$run-request")
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    if (context.instantRaceControl?.variant == BenchmarkInstantVariant.DUAL) {
                        emit(ProviderEvent.TextDelta("<think>private reasoning</think>"))
                    } else {
                        emit(ProviderEvent.TextDelta("A fictional result was announced. [Source]($url)"))
                    }
                    emit(ProviderEvent.Completed)
                }
            }
        }
        assertEquals(results, retained)
        assertEquals(listOf(BenchmarkInstantVariant.SINGLE, BenchmarkInstantVariant.DUAL, BenchmarkInstantVariant.DUAL, BenchmarkInstantVariant.SINGLE), results.map { it.variant })
        assertEquals(listOf(0, 0, 1, 1), results.map { it.repeatIndex })
        assertEquals(4, results.map { it.runId }.distinct().size)
        assertEquals(1, results.map { it.fixtureDigest }.distinct().size)
        assertTrue(results.all { it.invocationIds == listOf("${it.runId}-invocation") && it.physicalRequestIds == listOf("${it.runId}-request") })
        assertTrue(results.filter { it.variant == BenchmarkInstantVariant.SINGLE }.all { it.outcome == "COMPLETED" && it.firstVisibleModelTextMs != null })
        assertTrue(results.filter { it.variant == BenchmarkInstantVariant.DUAL }.all { it.outcome == "FAILED" })
        assertNull(results.first { it.variant == BenchmarkInstantVariant.DUAL }.firstVisibleModelTextMs)
    }

    @Test
    fun diagnosticFixtureGraderRequiresMarkerAndExactSource() {
        val fixture = InstantReplayDiagnosticFixture
        assertTrue(fixture.matches("Fictional bulletin: ${fixture.MARKER}. [Source](${fixture.URL})"))
        assertTrue(!fixture.matches("Fictional bulletin: ${fixture.MARKER}."))
        assertTrue(!fixture.matches("Fictional bulletin. [Source](${fixture.URL})"))
        assertTrue(!fixture.matches("Fictional bulletin: ${fixture.MARKER}. [Source](${fixture.URL}) [Other](https://example.org/other)"))
    }

    @Test
    fun canceledCampaignRetainsInterruptedTrialIdentitiesAndNeverDispatchesAnotherTrial() = runTest {
        val task = "Latest news in Toronto"
        val url = "https://example.org/news"
        val ready = CompletableDeferred<Unit>()
        val retained = mutableListOf<BenchmarkInstantReplaySample>()
        var opened = 0
        val campaign = launch {
            runInstantReplayTrials(
                task,
                mapOf(url to "Source: $url\nFictional news."),
                2,
                2_000L,
                false,
                { retained.add(it) }
            ) { _, run, invocation, physical ->
                opened++
                invocation("$run-invocation")
                physical("$run-request")
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                        emit(ProviderEvent.TextDelta("Fictional news."))
                        ready.complete(Unit)
                        awaitCancellation()
                    }
                }
            }
        }
        ready.await()
        campaign.cancelAndJoin()
        assertEquals(1, opened)
        val interrupted = retained.single()
        assertEquals("INTERRUPTED", interrupted.outcome)
        assertEquals(listOf("${interrupted.runId}-invocation"), interrupted.invocationIds)
        assertEquals(listOf("${interrupted.runId}-request"), interrupted.physicalRequestIds)
        assertTrue(interrupted.firstVisibleModelTextMs != null)
    }
}
