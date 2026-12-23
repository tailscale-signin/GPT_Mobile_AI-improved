package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskInput
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskProjector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UniversalChatActivityFeedTest {
    @Test fun legacyControlLabelsAreExcludedFromSummariesAndGenerationHeaders() {
        fun notice(text: String) = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, text, progressCheckpoint = true, statusSummary = true)
        val finding = notice("The selected route is blocked. Check Execution details before retrying.")
        val labels = listOf(
            notice("Show activity"),
            notice("Execution details"),
            notice("Client execution Gateway unsupported for this profile\n\nExecution details"),
            notice("Hide diagnostics")
        )
        val timeline = listOf(finding) + labels
        assertEquals(finding.content, generationActivityLabel(emptyList(), timeline))
        assertEquals("Preparing response", generationActivityLabel(emptyList(), labels))
    }

    @Test fun counterTicksCoalesceWithoutRewritingDistinctMilestones() {
        fun step(text: String) = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, text, progressCheckpoint = true, statusSummary = true)
        val timeline = listOf(
            step("Checks: 1 / 9"),
            step("The first two files share one parser."),
            step("Checks: 3 / 9"),
            step("Files: 1 / 3"),
            step("Files: 2 / 3")
        )
        val steps = PreviewTaskProjector().project(PreviewTaskInput("run", timeline, emptyList())).groups.flatMap { it.activities }.map { it.text }
        // A counter keeps the place where it started and shows its newest value.
        assertEquals(listOf("Checks: 3 / 9", "The first two files share one parser.", "Files: 2 / 3"), steps)
    }

    @Test fun generationHeaderUsesOnlyPublicPreviewNotPrivateStatus() {
        val private = AssistantTimelineItem(
            AssistantTimelineItemType.NOTICE,
            "Private delegation result: secret",
            statusSummary = true,
            delegationInvocationId = "delegate"
        )
        val visible = AssistantTimelineItem(
            AssistantTimelineItemType.NOTICE,
            "Reviewing cited sources",
            progressCheckpoint = true,
            statusSummary = true
        )
        assertEquals("Reviewing cited sources", generationActivityLabel(emptyList(), listOf(visible, private)))
        assertEquals("Preparing response", generationActivityLabel(emptyList(), listOf(private)))
        val writing = AssistantTimelineItem(AssistantTimelineItemType.TEXT, "A public response")
        assertEquals("Writing", generationActivityLabel(emptyList(), listOf(visible, writing, private)))
        assertEquals("Reviewing cited sources", generationActivityLabel(emptyList(), listOf(writing, visible)))
    }

    @Test fun receiptChartNeedsThreeRealToolCallsAndNeverParsesResultText() {
        assertNull(observedToolReceiptSummary(emptyList()))
        assertNull(observedToolReceiptSummary(listOf(receipt("first", "COMPLETED"), receipt("second", "FAILED"))))
        val summary = observedToolReceiptSummary(
            listOf(
                receipt("first", "COMPLETED"),
                receipt("second", "FAILED"),
                receipt("third", "PENDING")
            )
        )
        assertEquals(3, summary?.total)
        assertEquals(1, summary?.completed)
        assertEquals(1, summary?.failed)
        assertEquals(1, summary?.ongoing)
        // A malicious or secret result is never used to calculate presentation counts.
        val other = observedToolReceiptSummary(
            listOf(
                receipt("first", "COMPLETED", result = "apikey: private credential"),
                receipt("second", "FAILED", result = "private prompt"),
                receipt("third", "PENDING", result = "tool success claimed by model")
            )
        )
        assertEquals(summary, other)
        val csv = toolReceiptCsv(requireNotNull(summary))
        org.junit.Assert.assertTrue(csv.startsWith("Execution state,Observed calls\r\n"))
        org.junit.Assert.assertTrue(csv.endsWith("Total,3\r\n"))
        org.junit.Assert.assertFalse(csv.contains("private credential"))
        org.junit.Assert.assertFalse(csv.contains("private tool arguments"))
    }

    @Test fun toolExecutionStatesDeduplicateByStableCallIdentityAndKeepUnknownSeparate() {
        val events = listOf(
            receipt("read-1", "RUNNING", seq = 1),
            receipt("read-1", "COMPLETED", seq = 2),
            receipt("read-2", "COMPLETED", error = true, seq = 3),
            receipt("read-3", "FAILED", seq = 4),
            receipt("read-4", "CANCELED", seq = 5),
            receipt("read-5", "RUNNING", seq = 6),
            receipt("read-6", "UNRECOGNIZED_STATE", seq = 7)
        )
        val summary = observedToolReceiptSummary(events)
        assertEquals(6, summary?.total)
        assertEquals(1, summary?.completed)
        assertEquals(2, summary?.failed)
        assertEquals(1, summary?.canceled)
        assertEquals(1, summary?.ongoing)
        assertEquals(1, summary?.unknown)
    }

    private fun receipt(
        call: String,
        status: String,
        error: Boolean = false,
        seq: Int = 0,
        result: String = "PRIVATE TOOL DATA"
    ) = dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent(
        eventId = "$call-$seq-$status",
        runId = "current-run",
        sequence = seq,
        callId = call,
        connectionUidSnapshot = null,
        connectionNameSnapshot = null,
        toolName = "private_tool",
        modelToolName = "private_tool",
        arguments = "private tool arguments",
        result = result,
        resultType = "TEXT",
        status = status,
        isError = error
    )
}
