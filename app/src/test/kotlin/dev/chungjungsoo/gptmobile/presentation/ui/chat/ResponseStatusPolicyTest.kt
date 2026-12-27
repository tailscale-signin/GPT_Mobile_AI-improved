package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResponseStatusPolicyTest {
    @Test
    fun onlyReadableRestoredTextOffersHighlighting() {
        val answer = AssistantTimelineItem(AssistantTimelineItemType.TEXT, "Saved passage")
        val notice = answer.copy(outputLineage = OutputLineage(OutputOrigin.PROGRESS_NOTICE))
        val error = answer.copy(outputLineage = OutputLineage(OutputOrigin.SYSTEM_ERROR))
        val replay = error.copy(outputLineage = OutputLineage(OutputOrigin.RETAINED_CONTENT), retainedOutputLineage = error.outputLineage)
        val tools = AssistantTimelineItem(AssistantTimelineItemType.TOOL, toolSequence = 1)
        val controls = listOf(notice, error, replay, tools, answer.copy(delegatedTool = true), answer.copy(progressCheckpoint = true), answer.copy(statusSummary = true))
        assertTrue(controls.none(ResponseStatusPolicy::permitsHighlight))
        assertTrue(ResponseStatusPolicy.permitsHighlight(answer))
        assertFalse(ResponseStatusPolicy.hasTimelineAnswer(controls))
        controls.filter { it.type == AssistantTimelineItemType.TEXT }.forEach {
            assertFalse(ResponseStatusPolicy.permitsAggregateHighlight(listOf(it)))
        }
        assertFalse(ResponseStatusPolicy.permitsAggregateHighlight(controls + answer.copy(content = " ")))
        assertTrue(ResponseStatusPolicy.permitsAggregateHighlight(emptyList()))
        assertTrue(ResponseStatusPolicy.permitsAggregateHighlight(listOf(tools)))
        assertTrue(ResponseStatusPolicy.permitsAggregateHighlight(controls + AssistantTimelineItem(AssistantTimelineItemType.LEGACY_ORDER)))
        assertTrue(ResponseStatusPolicy.permitsAggregateHighlight(controls + answer))
        assertFalse(ResponseStatusPolicy.hasTimelineAnswer(listOf(answer.copy(content = "<think>Hidden</think>"))))
        assertFalse(ResponseStatusPolicy.hasTimelineAnswer(listOf(answer, AssistantTimelineItem(AssistantTimelineItemType.LEGACY_ORDER))))
        assertTrue(ResponseStatusPolicy.hasTimelineAnswer(controls + answer))
        assertNull(ResponseStatusPolicy.restoredMarkup(controls + answer, voice = true))
        val split = listOf(answer.copy(content = "<thi"), tools, notice, answer.copy(content = "nk>Private</think>Public"))
        assertEquals("Public", ResponseStatusPolicy.restoredMarkup(split, voice = true))
        assertEquals("Public", ResponseStatusPolicy.restoredMarkup(split, voice = false))
        assertEquals("", ResponseStatusPolicy.restoredMarkup(split.dropLast(1) + answer.copy(content = "nk>Hidden</think>"), voice = true))
    }

    @Test
    fun aWaitOrOwnedFailureHasOnePresentationAndCompletionDoesNotInventAnAnswer() {
        for (status in listOf(AgentRunStatus.WAITING_FOR_APPROVAL, AgentRunStatus.WAITING_MEMORY, AgentRunStatus.WAITING_PROVIDER_LIMIT, AgentRunStatus.WAITING_REMOTE_JOB)) {
            assertTrue(ResponseStatusPolicy.paused(status))
            assertNull(ResponseStatusPolicy.emptyNotice(status, true, true, false))
        }
        assertNull(ResponseStatusPolicy.emptyNotice(null, true, true, true))
        assertNull(ResponseStatusPolicy.emptyNotice(AgentRunStatus.PARTIAL, true, true, false))
        assertTrue(ResponseStatusPolicy.emptyNotice(AgentRunStatus.COMPLETED, true, false, false)!!.contains("without a visible answer"))
        assertEquals("The response failed before displayable content was returned.", ResponseStatusPolicy.emptyNotice(null, true, true, false))
    }

    @Test
    fun typedWaitSupportsJobInspectionWithoutATerminalError() {
        val run = AgentRun("run", 1, 1, 2, "profile", "provider", "model", status = AgentRunStatus.WAITING_REMOTE_JOB)
        assertTrue(ResponseStatusPolicy.hasQueuedJob(run))
        assertTrue(ResponseStatusPolicy.hasQueuedJob(run.copy(status = AgentRunStatus.FAILED, terminalError = "QUEUE_JOB_PENDING")))
        assertFalse(ResponseStatusPolicy.hasQueuedJob(run.copy(status = AgentRunStatus.COMPLETED)))
    }

    @Test
    fun specificTerminalStateSurvivesAGenericErrorFlag() {
        assertEquals("Partially completed", taskProgressPresentation(AgentRunStatus.PARTIAL, false, true).headline)
        assertEquals("Unable to complete", taskProgressPresentation(AgentRunStatus.BLOCKED, true, true).headline)
        assertEquals("Work stopped", taskProgressPresentation(AgentRunStatus.CANCELED, false, true).headline)
        assertFalse(taskProgressPresentation(AgentRunStatus.COMPLETED, false).headline.contains("verified", ignoreCase = true))
    }

    @Test
    fun setupGuidanceRequiresTypedEvidence() {
        assertNotNull(ResponseStatusPolicy.setup("REQUIRED_TOOL_CAPABILITY_UNAVAILABLE"))
        assertNotNull(ResponseStatusPolicy.setup("REQUIRED_TOOL_EXECUTOR_UNAVAILABLE"))
        assertNotNull(ResponseStatusPolicy.setup("GITHUB_REPOSITORY_TARGET_AMBIGUOUS"))
        assertNull(ResponseStatusPolicy.setup("Please retry REQUIRED_TOOL_EXECUTOR_UNAVAILABLE"))
        assertNull(ResponseStatusPolicy.setup(null))
    }

    @Test
    fun matchingStatusLineageCannotEatPartialAnswersOrTrustStaleTimelines() {
        val status = AssistantTimelineItem(AssistantTimelineItemType.TEXT, "Status", outputLineage = OutputLineage(OutputOrigin.SYSTEM_ERROR))
        val progress = status.copy(content = "...", outputLineage = OutputLineage(OutputOrigin.PROGRESS_NOTICE))
        assertTrue(ResponseStatusPolicy.statusOnly("Status...", listOf(status, progress)))
        assertTrue(ResponseStatusPolicy.statusOnly("Status", listOf(status.copy(outputLineage = OutputLineage(OutputOrigin.RETAINED_CONTENT), retainedOutputLineage = status.outputLineage))))
        assertFalse(ResponseStatusPolicy.statusOnly("Answer Status", listOf(status)))
        assertFalse(ResponseStatusPolicy.statusOnly("Status...", listOf(status, progress.copy(outputLineage = OutputLineage(OutputOrigin.MODEL_TEXT)))))
        assertFalse(ResponseStatusPolicy.statusOnly("Status", emptyList()))
    }

    @Test
    fun failureTextIsBoundedRedactedAndNotRepeated() {
        assertNull(ResponseStatusPolicy.failureDetail(" repeated ", "repeated"))
        val safe = ResponseStatusPolicy.failureDetail("Bearer accidentally-retained-value at https://private.example/path", "")!!
        assertFalse(safe.contains("accidentally-retained-value"))
        assertFalse(safe.contains("private.example"))
        assertFalse(ResponseStatusPolicy.failureDetail("{\"raw\":\"secret\"}", "")!!.contains("secret"))
        assertTrue(ResponseStatusPolicy.failureDetail("x".repeat(10_000), "")!!.length < 200)
    }
}
