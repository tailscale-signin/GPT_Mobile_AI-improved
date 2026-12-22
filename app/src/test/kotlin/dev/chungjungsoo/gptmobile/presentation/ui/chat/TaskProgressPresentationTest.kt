package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.ActiveAgentRun
import dev.chungjungsoo.gptmobile.data.agent.CombinedDeliveryPhase
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceLatencyEstimate
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceLatencyHistory
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.localruntime.LocalInferencePhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskProgressPresentationTest {
    @Test fun deeperFollowUpRequiresAnExactCompletedOrdinaryAnswer() {
        val user = MessageV2(id = 11, chatId = 7, content = "Explain a concept", platformType = null)
        val answer = MessageV2(id = 12, chatId = 7, content = "A short explanation", platformType = "profile", linkedMessageId = 11, currentRunId = "run", ownershipFence = 3)
        val run = AgentRun("run", 7, 11, 12, "profile", "OPENAI", "model", status = AgentRunStatus.COMPLETED, completedAt = 10L, ownershipFence = 3)
        fun target(reply: MessageV2 = answer, attempt: AgentRun = run) =
            deeperFollowUpTarget(7, user, listOf(reply), mapOf("run" to attempt), emptyMap())
        assertEquals(DeeperFollowUpTarget(user, answer, run), target())
        assertTrue(DEEPER_FOLLOW_UP_DRAFT.contains("previous answer"))
        assertTrue(DEEPER_FOLLOW_UP_DRAFT.contains("Do not repeat previous actions"))
        assertFalse(DEEPER_FOLLOW_UP_DRAFT.contains(user.content))
        for (status in AgentRunStatus.terminal - AgentRunStatus.COMPLETED + AgentRunStatus.RUNNING + AgentRunStatus.WAITING_REMOTE_JOB + AgentRunStatus.QUEUED) {
            assertNull(target(attempt = run.copy(status = status)))
        }
        val invalidRuns = listOf(
            run.copy(chatId = 8),
            run.copy(userMessageId = 99),
            run.copy(assistantMessageId = 99),
            run.copy(profileUid = "other"),
            run.copy(ownershipFence = 4),
            run.copy(completedAt = null),
            run.copy(terminalError = "Incomplete"),
            run.copy(gatewayJobId = "remote"),
            run.copy(synthesisSnapshot = "{}")
        )
        for (invalid in invalidRuns) {
            assertNull(target(attempt = invalid))
        }
        val invalidReplies = listOf(
            answer.copy(chatId = 8),
            answer.copy(linkedMessageId = 99),
            answer.copy(content = ""),
            answer.copy(currentRunId = "other"),
            answer.copy(ownershipFence = 4),
            answer.copy(activeRevisionIndex = 0),
            answer.copy(timeline = listOf(AssistantTimelineItem(AssistantTimelineItemType.TOOL))),
            answer.copy(timeline = listOf(AssistantTimelineItem(AssistantTimelineItemType.LEGACY_ORDER)))
        )
        for (invalid in invalidReplies) {
            assertNull(target(reply = invalid))
        }
        assertNull(deeperFollowUpTarget(7, user, listOf(answer, answer.copy(id = 13)), mapOf("run" to run), emptyMap()))
        assertNull(deeperFollowUpTarget(7, user.copy(id = 99), listOf(answer), mapOf("run" to run), emptyMap()))
        assertNull(deeperFollowUpTarget(7, user, listOf(answer), emptyMap(), emptyMap()))
        assertFalse(target() == target(reply = answer.copy(content = "A changed answer")))
    }

    private fun qualifiedHistory() = IntelligenceLatencyHistory(clockMillis = { 10L }).apply {
        repeat(5) { record("cohort", 2000L) }
    }

    private fun qualifiedForecast() = qualifiedHistory().let { requireNotNull(it.forecast(it.begin("cohort"))) }

    @Test fun visibleEstimateRechecksOriginalEvidenceWithoutChangingAcceptedEffort() {
        val history = qualifiedHistory()
        val forecast = requireNotNull(history.forecast(history.begin("cohort")))
        val run = ActiveAgentRun("run", 1, "profile", intelligenceEstimate = forecast.initialEstimate, intelligenceEstimateStartedNanos = 10, acceptedIntelligenceEffort = IntelligenceEffort.PRO, intelligenceForecast = forecast)
        val statuses = mapOf("run" to AgentRunStatus.RUNNING)
        val progress = requireNotNull(intelligenceRunProgress(listOf(run), statuses, emptySet()))
        assertEquals("PRO · Running · Recent comparable runs: 2–2s (5) · Elapsed: 0s · Indicative remaining: 2–2s", intelligenceRunEstimateText(progress, 0L))
        history.discard(history.begin("cohort"))
        assertEquals("PRO · Running", intelligenceRunEstimateText(progress, 1000L))
        repeat(5) { history.record("cohort", 2000L) }
        assertEquals("PRO · Running", intelligenceRunEstimateText(progress, 1000L))
        val snapshotOnly = run.copy(intelligenceForecast = null)
        assertEquals("PRO · Running", intelligenceRunProgress(listOf(snapshotOnly), statuses, emptySet())?.headline)
    }

    @Test fun taskProgressKeepsObservedStateWithoutUnknownEstimatePlaceholder() {
        for (effort in IntelligenceEffort.entries) {
            val run = ActiveAgentRun("run", 1, "profile", acceptedIntelligenceEffort = effort)
            val progress = requireNotNull(intelligenceRunProgress(listOf(run), mapOf("run" to AgentRunStatus.RUNNING), emptySet()))
            assertEquals("${effort.title} · Running", progress.headline)
            assertNull(progress.estimateRun)
            assertNull(intelligenceRunProgress(listOf(run.copy(acceptedIntelligenceEffort = null)), emptyMap(), emptySet()))
        }
    }

    @Test fun waitingQueuedAndTerminalStatesCannotReuseAnActiveEta() {
        val run = ActiveAgentRun("run", 1, "profile", intelligenceEstimate = IntelligenceLatencyEstimate(1000, 2000, 5), intelligenceEstimateStartedNanos = 10, acceptedIntelligenceEffort = IntelligenceEffort.PRO, intelligenceForecast = qualifiedForecast())
        val waits = mapOf(
            AgentRunStatus.QUEUED to "Queued",
            AgentRunStatus.WAITING_MEMORY to "Waiting for available memory",
            AgentRunStatus.WAITING_PROVIDER_LIMIT to "Waiting to resume",
            AgentRunStatus.WAITING_REMOTE_JOB to "Waiting for the remote job",
            AgentRunStatus.WAITING_FOR_APPROVAL to "Waiting for your choice"
        )
        for ((status, expected) in waits) {
            val progress = requireNotNull(intelligenceRunProgress(listOf(run), mapOf("run" to status), setOf("run")))
            assertEquals("PRO · $expected", progress.headline)
            assertNull(progress.estimateRun)
        }
        for (status in AgentRunStatus.terminal - AgentRunStatus.WAITING_FOR_APPROVAL) {
            assertNull(intelligenceRunProgress(listOf(run), mapOf("run" to status), emptySet()))
        }
        val running = requireNotNull(intelligenceRunProgress(listOf(run), mapOf("run" to AgentRunStatus.RUNNING), emptySet()))
        assertEquals("PRO · Running", running.headline)
        assertEquals(run, running.estimateRun)
        val unknown = requireNotNull(intelligenceRunProgress(listOf(run), emptyMap(), emptySet()))
        assertNull(unknown.estimateRun)
        assertEquals("PRO · Awaiting run status", unknown.headline)
    }

    @Test fun liveNativeAndCombinedStagesAndConcurrentRunsNeverInventAGroupEta() {
        val run = ActiveAgentRun("run", 1, "profile", intelligenceEstimate = IntelligenceLatencyEstimate(1000, 2000, 5), intelligenceEstimateStartedNanos = 10, acceptedIntelligenceEffort = IntelligenceEffort.DEEP, intelligenceForecast = qualifiedForecast())
        val running = mapOf("run" to AgentRunStatus.RUNNING)
        assertEquals("Extra High · Using tools", intelligenceRunProgress(listOf(run), running, setOf("run"))?.headline)
        val native = intelligenceRunProgress(listOf(run.copy(phase = LocalInferencePhase.QUEUED)), running, emptySet())
        assertEquals("Extra High · Waiting for local inference", native?.headline)
        assertNull(native?.estimateRun)
        val combined = intelligenceRunProgress(listOf(run.copy(combinedStage = CombinedDeliveryPhase.CHECKING)), running, emptySet())
        assertEquals("Extra High · Checking Combined coverage", combined?.headline)
        assertNull(combined?.estimateRun)
        val other = run.copy(runId = "other", acceptedIntelligenceEffort = IntelligenceEffort.FAST)
        val group = requireNotNull(intelligenceRunProgress(listOf(run, other), running + ("other" to AgentRunStatus.QUEUED), emptySet()))
        assertEquals("Mixed intelligence settings · 2 active runs · Mixed stages", group.headline)
        assertNull(group.estimateRun)
        val sameEffort = requireNotNull(intelligenceRunProgress(listOf(run, other.copy(acceptedIntelligenceEffort = IntelligenceEffort.DEEP)), running + ("other" to AgentRunStatus.RUNNING), emptySet()))
        assertEquals("Extra High · 2 active runs · Running", sameEffort.headline)
        assertNull(sameEffort.estimateRun)
    }

    @Test fun observedToolOwnershipSuppressesOnlyTheActiveRunsForecastAtEveryEffort() {
        val statuses = mapOf("run" to AgentRunStatus.RUNNING)
        for (effort in IntelligenceEffort.entries) {
            val forecast = qualifiedForecast()
            val run = ActiveAgentRun("run", 1, "profile", intelligenceEstimate = forecast.initialEstimate, intelligenceEstimateStartedNanos = 10, acceptedIntelligenceEffort = effort, intelligenceForecast = forecast)
            val activeTool = requireNotNull(intelligenceRunProgress(listOf(run), statuses, setOf("run")))
            assertEquals("${effort.title} · Using tools", activeTool.headline)
            assertNull(activeTool.estimateRun)
            assertEquals(activeTool.headline, intelligenceRunEstimateText(activeTool, 1000L))
            val unrelatedTool = requireNotNull(intelligenceRunProgress(listOf(run), statuses, setOf("other")))
            assertEquals(run, unrelatedTool.estimateRun)
            val settledTool = requireNotNull(intelligenceRunProgress(listOf(run), statuses, emptySet()))
            assertEquals(run, settledTool.estimateRun)
            assertTrue(intelligenceRunEstimateText(settledTool, 1000L).contains("Recent comparable runs"))
            val withoutForecast = requireNotNull(intelligenceRunProgress(listOf(run.copy(intelligenceForecast = null)), statuses, emptySet()))
            assertNull(withoutForecast.estimateRun)
        }
    }

    @Test fun nativePreparationStagesNeverPresentUnqualifiedGenerationEta() {
        val statuses = mapOf("run" to AgentRunStatus.RUNNING)
        val stages = mapOf(
            LocalInferencePhase.INSPECTING to "Inspecting local model",
            LocalInferencePhase.LOADING to "Loading local model",
            LocalInferencePhase.PREFILL to "Processing prompt",
            LocalInferencePhase.QUEUED to "Waiting for local inference",
            LocalInferencePhase.CANCELLING to "Stopping local inference",
            LocalInferencePhase.RESETTING to "Resetting local inference"
        )
        for (effort in IntelligenceEffort.entries) {
            val forecast = qualifiedForecast()
            val run = ActiveAgentRun("run", 1, "profile", intelligenceEstimate = forecast.initialEstimate, intelligenceEstimateStartedNanos = 10, acceptedIntelligenceEffort = effort, intelligenceForecast = forecast)
            for ((phase, label) in stages) {
                val progress = requireNotNull(intelligenceRunProgress(listOf(run.copy(phase = phase)), statuses, emptySet()))
                assertEquals("${effort.title} · $label", progress.headline)
                assertNull(progress.estimateRun)
                assertEquals(progress.headline, intelligenceRunEstimateText(progress, 1000L))
            }
            val generating = run.copy(phase = LocalInferencePhase.GENERATING)
            assertEquals(generating, intelligenceRunProgress(listOf(generating), statuses, emptySet())?.estimateRun)
            assertEquals(run, intelligenceRunProgress(listOf(run), statuses, emptySet())?.estimateRun)
        }
    }

    @Test fun providerAndTransportWaitsUseTheResponsePreview() {
        for (kind in listOf(null, dev.chungjungsoo.gptmobile.data.agent.ProviderWaitKind.GITHUB_TRANSPORT, dev.chungjungsoo.gptmobile.data.agent.ProviderWaitKind.PROVIDER, dev.chungjungsoo.gptmobile.data.agent.ProviderWaitKind.GATEWAY_CAPABILITY)) {
            val wait = taskProgressPresentation(AgentRunStatus.WAITING_PROVIDER_LIMIT, active = true, waitKind = kind)
            assertEquals("", wait.headline)
            assertFalse(wait.working)
            assertFalse(wait.showCollapsed)
        }
    }

    @Test fun activeExecutionHasNoPersistentHeading() {
        val progress = taskProgressPresentation(AgentRunStatus.RUNNING, active = true)
        assertTrue(progress.working)
        assertEquals("", progress.headline)
        assertFalse(progress.showCollapsed)
    }

    @Test fun memoryWaitKeepsSavedWorkPausedEvenWithAnOldFailure() {
        val wait = taskProgressPresentation(AgentRunStatus.WAITING_MEMORY, active = true, hasError = true, waitKind = dev.chungjungsoo.gptmobile.data.agent.ProviderWaitKind.LOCAL_MEMORY)
        assertEquals("Waiting for available memory", wait.headline)
        assertTrue(wait.detail.orEmpty().contains("Completed tool results"))
        assertFalse(wait.working)
        assertFalse(wait.needsAttention)
        assertTrue(wait.showCollapsed)
    }

    @Test fun savedRunningStateDoesNotAnimateWhenNoAttemptIsActive() {
        for (status in listOf(AgentRunStatus.RUNNING, AgentRunStatus.QUEUED)) {
            val presentation = taskProgressPresentation(status, active = false)
            assertFalse(presentation.working)
            assertTrue(presentation.needsAttention)
            assertTrue(presentation.showCollapsed)
            assertEquals("No active execution observed", presentation.headline)
        }
        assertTrue(taskProgressPresentation(AgentRunStatus.RUNNING, active = true).working)
    }

    @Test fun queuedAndSettledAttemptsNeverAnimateAsRunningDuringLoading() {
        for (status in AgentRunStatus.terminal) {
            for (error in listOf(false, true)) {
                val settled = taskProgressPresentation(status, active = false, hasError = error)
                val loading = taskProgressPresentation(status, active = true, hasError = error)
                assertEquals(settled, loading)
                assertFalse(loading.working)
            }
        }
        for (error in listOf(false, true)) {
            val queued = taskProgressPresentation(AgentRunStatus.QUEUED, active = true, hasError = error)
            assertEquals("Queued", queued.headline)
            assertFalse(queued.working)
            assertTrue(queued.showCollapsed)
            assertFalse(queued.needsAttention)
        }
        assertTrue(taskProgressPresentation(AgentRunStatus.QUEUED, active = false).needsAttention)
        assertTrue(taskProgressPresentation(AgentRunStatus.RUNNING, active = true).working)
        assertTrue(taskProgressPresentation(null, active = true).working)
        assertFalse(taskProgressPresentation(AgentRunStatus.RUNNING, active = false).working)
    }

    @Test fun typedWaitsRemainPausedEvenWhileTheConversationIsLoading() {
        val waits = listOf(AgentRunStatus.WAITING_MEMORY, AgentRunStatus.WAITING_PROVIDER_LIMIT, AgentRunStatus.WAITING_FOR_APPROVAL, AgentRunStatus.WAITING_REMOTE_JOB)
        waits.forEach { state ->
            val presentation = taskProgressPresentation(state, active = true)
            assertFalse(presentation.working)
            assertFalse(presentation.needsAttention)
            if (state != AgentRunStatus.WAITING_PROVIDER_LIMIT) {
                assertTrue(presentation.showCollapsed)
                assertTrue(presentation.headline.startsWith("Waiting"))
            } else {
                assertEquals("", presentation.headline)
            }
        }
    }

    @Test fun partialInterruptedAndMissingEvidenceNeverBecomeSuccessfulCompletion() {
        val states = listOf(AgentRunStatus.PARTIAL, AgentRunStatus.INTERRUPTED, AgentRunStatus.EVIDENCE_MISSING, AgentRunStatus.BLOCKED, AgentRunStatus.FAILED)
        val headings = states.map { status ->
            val presentation = taskProgressPresentation(status, active = false)
            assertTrue(presentation.needsAttention)
            assertTrue(presentation.showCollapsed)
            assertFalse(presentation.working)
            presentation.headline
        }
        assertEquals(states.size, headings.distinct().size)
        assertFalse(taskProgressPresentation(AgentRunStatus.COMPLETED, active = false).showCollapsed)
        assertTrue(taskProgressPresentation(AgentRunStatus.COMPLETED, active = false, hasError = true).needsAttention)
    }

    @Test fun unknownOutcomeAndCancellationDoNotClaimCompletionOrContinuation() {
        assertEquals("Saved activity", taskProgressPresentation(null, active = false).headline)
        assertEquals("Saved activity", taskProgressPresentation("IMPORTED", active = false).headline)
        val stopped = taskProgressPresentation(AgentRunStatus.CANCELED, active = false)
        assertEquals("Work stopped", stopped.headline)
        assertFalse(stopped.working)
        assertTrue(stopped.showCollapsed)
    }
}
