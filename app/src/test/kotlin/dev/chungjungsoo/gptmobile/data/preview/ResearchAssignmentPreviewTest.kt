package dev.chungjungsoo.gptmobile.data.preview

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchAssignmentPreviewTest {
    private fun notice(number: Int, stage: String, text: String = "Observed public work", runId: String = "run") = AssistantTimelineItem(
        type = AssistantTimelineItemType.NOTICE,
        content = text,
        progressCheckpoint = true,
        progressId = "web-acquisition:$runId:$number:$stage"
    )

    private fun input(vararg items: AssistantTimelineItem, active: Boolean = true, status: String? = AgentRunStatus.RUNNING) =
        PreviewTaskInput("run", items.toList(), emptyList(), runStatus = status, active = active)

    @Test fun onlyBoundedKnownAppStagesCreateAssignments() {
        assertEquals(256, ResearchAssignmentPreview.parse("web-acquisition:root:child:256:reading")?.number)
        assertEquals("root:child", ResearchAssignmentPreview.parse("web-acquisition:root:child:256:reading")?.runId)
        for (id in listOf(
            "run:acquisition:1",
            "web-acquisition:run:0:searching",
            "web-acquisition:run:257:searching",
            "web-acquisition:run:01:searching",
            "web-acquisition:run:1:verified",
            "web-acquisition:run:1:SEARCHING",
            "web-acquisition::1:reading",
            "web-acquisition:private task:1:searching",
            "web-acquisition:${"r".repeat(161)}:1:reading"
        )) {
            assertNull(id, ResearchAssignmentPreview.parse(id))
        }

        val valid = notice(1, "reading")
        for (item in listOf(
            valid.copy(modelAuthored = true),
            valid.copy(progressCheckpoint = false),
            valid.copy(statusSummary = true),
            valid.copy(delegationInvocationId = "private-worker"),
            valid.copy(delegationRemote = true),
            valid.copy(runError = "Private diagnostic"),
            valid.copy(toolSequence = 1),
            valid.copy(type = AssistantTimelineItemType.TEXT)
        )) {
            assertNull(ResearchAssignmentPreview.read(item))
        }
    }

    @Test fun restoredStagesKeepStableWorkersAndNeverReopenTerminalWork() {
        val rows = ResearchAssignmentPreview.groups(
            input(
                notice(2, "searching"),
                notice(1, "searching"),
                notice(1, "reading"),
                notice(2, "reading", "The second assignment opened a page."),
                notice(2, "searching", "Late search replay"),
                notice(1, "complete", "Three sources collected; one page read."),
                notice(1, "cancelled", "Late cancellation"),
                notice(1, "searching", "Late search replay"),
                notice(1, "reading", runId = "other"),
                notice(3, "complete").copy(modelAuthored = true)
            )
        )
        assertEquals(listOf("web-acquisition:run:1", "web-acquisition:run:2"), rows.map { it.id })
        assertEquals(listOf(PreviewTaskState.COMPLETED, PreviewTaskState.ACTIVE), rows.map { it.state })
        assertFalse(rows.first().live)
        assertTrue(rows.last().live)
        assertEquals("Research agent 2: Reading sources", rows.last().headline)
        assertEquals("The second assignment opened a page.", rows.last().activities.single().detail)
        assertTrue(rows.none { "verified" in it.headline || it.summary != null })
    }

    @Test fun ownerTerminationStopsAllUnfinishedMotionWithoutInventingCompletion() {
        for (status in AgentRunStatus.terminal) {
            val rows = ResearchAssignmentPreview.groups(input(notice(1, "reading"), notice(2, "complete"), active = true, status = status))
            assertFalse(status, rows.any { it.live })
            assertEquals(PreviewTaskState.COMPLETED, rows.last().state)
            assertEquals(if (status == AgentRunStatus.CANCELED) PreviewTaskState.CANCELLED else PreviewTaskState.INTERRUPTED, rows.first().state)
        }
        val restored = ResearchAssignmentPreview.groups(input(notice(1, "searching"), active = false))
        assertEquals(PreviewTaskState.INTERRUPTED, restored.single().state)
        assertFalse(restored.single().live)
    }

    @Test fun cancellationAndUnavailableOutcomesSettleIndependently() {
        val rows = ResearchAssignmentPreview.groups(input(notice(1, "cancelled"), notice(2, "unavailable"), notice(3, "reading")))
        assertEquals(listOf(PreviewTaskState.CANCELLED, PreviewTaskState.FAILED, PreviewTaskState.ACTIVE), rows.map { it.state })
        assertEquals(listOf(false, false, true), rows.map { it.live })
        assertEquals("Research agent 2: Retrieval incomplete", rows[1].headline)
        assertEquals(PreviewOperation.WEB_READING, rows.last().operation)
    }

    @Test fun detailsUseExistingPrivacyGateAndRecordsRemainBounded() {
        val records = (1..300).map { notice(it, "reading", "Observed SECRET_PERSON on a page.") }
        val rows = ResearchAssignmentPreview.groups(input().copy(timeline = records, privateValues = listOf("SECRET_PERSON")))
        assertEquals(ResearchAssignmentPreview.MAX_ASSIGNMENTS, rows.size)
        assertTrue(rows.all { it.activities.single().detail == null })
        assertTrue(rows.all { "SECRET_PERSON" !in it.headline })
        assertTrue(ResearchAssignmentPreview.groups(input().copy(runId = "other", timeline = records)).isEmpty())
    }
}
