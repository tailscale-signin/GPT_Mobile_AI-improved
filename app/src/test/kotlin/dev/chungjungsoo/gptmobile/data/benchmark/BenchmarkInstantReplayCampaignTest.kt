package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation
import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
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
                    emit(ProviderEvent.TextDelta("A fictional result was announced. [Source]($url)", OutputLineage(OutputOrigin.MODEL_TEXT)))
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
                        emit(ProviderEvent.TextDelta("<think>private reasoning</think>", OutputLineage(OutputOrigin.MODEL_TEXT)))
                    } else {
                        emit(ProviderEvent.TextDelta("A fictional result was announced. [Source]($url)", OutputLineage(OutputOrigin.MODEL_TEXT)))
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
                        emit(ProviderEvent.TextDelta("Fictional news.", OutputLineage(OutputOrigin.MODEL_TEXT)))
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

    @Test
    fun ledgerTotalsRequireCompleteRunBoundTerminalInventory() {
        val sample = BenchmarkInstantReplaySample(
            "run", 0, BenchmarkInstantVariant.DUAL, "fixture", 100L, 200L, "COMPLETED",
            listOf("writer", "reader"), listOf("request"), true
        )
        fun row(id: String, status: String, input: Long?, output: Long?) = ModelInvocation(
            id = id,
            parentRunId = "run",
            turnKey = "run",
            provider = "OPENROUTER",
            model = "model",
            kind = if (id == "reader") "instant-reader" else "benchmark",
            inputTokens = 100,
            outputTokens = 30,
            status = status,
            profileUid = "profile",
            inputTokenSource = "provider_reported",
            outputTokenSource = "provider_reported",
            observedInputTokens = input,
            observedOutputTokens = output
        )
        val writer = row("writer", "COMPLETED", 100, 20)
        val reader = row("reader", "CANCELED", null, null)
        fun usage(records: List<ModelInvocation>) = requireNotNull(sample.withLedgerUsage(records, "OPENROUTER", "model", "profile").usage)
        val unknown = usage(listOf(writer, reader))
        assertTrue(unknown.inventoryComplete)
        assertEquals(120, unknown.measuredSubtotalTokens)
        assertNull(unknown.totalTokens)
        assertNull(unknown.canceledTotalTokens)
        val measured = usage(listOf(writer, reader.copy(observedInputTokens = 30, observedOutputTokens = 5)))
        assertEquals(155, measured.totalTokens)
        assertEquals(35, measured.canceledTotalTokens)
        assertNull(usage(listOf(writer)).totalTokens)
        assertNull(usage(listOf(writer, reader.copy(status = "RUNNING"))).totalTokens)
        assertNull(usage(listOf(writer, reader.copy(parentRunId = "another-run"))).totalTokens)
    }

    @Test
    fun comparisonExcludesUnqualifiedAndIncompletePairs() {
        val single = BenchmarkInstantReplaySample(
            "single", 0, BenchmarkInstantVariant.SINGLE, "fixture", 2000, 2500, "COMPLETED",
            listOf("single-i"), listOf("single-p"), true
        )
        val dual = single.copy(
            runId = "dual",
            variant = BenchmarkInstantVariant.DUAL,
            firstVisibleModelTextMs = 1000,
            invocationIds = listOf("dual-i"),
            physicalRequestIds = listOf("dual-p")
        )
        val report = BenchmarkInstantReplayExport(
            campaignId = "campaign",
            appCommit = "revision",
            provider = "provider",
            model = "model",
            profileDigest = "profile",
            plannedTrials = 4,
            samples = listOf(
                single,
                dual,
                single.copy(runId = "incomplete", repeatIndex = 1, invocationIds = listOf("incomplete-i"), physicalRequestIds = listOf("incomplete-p"))
            )
        )
        assertEquals(listOf(single to dual), report.qualifiedPairs())
        assertTrue(report.copy(samples = listOf(single, dual.copy(fixtureMarkerAndCitationMatched = false))).qualifiedPairs().isEmpty())
        assertTrue(report.copy(samples = listOf(single, dual.copy(fixtureDigest = "other"))).qualifiedPairs().isEmpty())
        assertTrue(report.copy(samples = listOf(single, dual.copy(invocationIds = single.invocationIds))).qualifiedPairs().isEmpty())
        assertTrue(report.copy(samples = listOf(single, dual.copy(physicalRequestIds = single.physicalRequestIds))).qualifiedPairs().isEmpty())
        assertTrue(report.copy(samples = listOf(single, dual.copy(physicalRequestIds = listOf("dual-p", "dual-p")))).qualifiedPairs().isEmpty())
        assertTrue(report.copy(samples = listOf(single, dual.copy(firstVisibleModelTextMs = 3000L))).qualifiedPairs().isEmpty())
        assertTrue(report.copy(samples = listOf(single.copy(repeatIndex = 2), dual.copy(repeatIndex = 2))).qualifiedPairs().isEmpty())
        assertTrue(report.copy(samples = listOf(single, dual), complete = true).qualifiedPairs().isEmpty())
    }
}
