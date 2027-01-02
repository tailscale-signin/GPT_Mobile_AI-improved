package dev.chungjungsoo.gptmobile.util

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.dto.ApiState
import dev.chungjungsoo.gptmobile.data.preview.ResearchAssignmentPreview
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchAssignmentStreamTest {
    private fun stage(number: Int, state: String, text: String = state, runId: String = "run") = ApiState.ProgressCheckpoint(
        text,
        invocationId = runId,
        progressId = "web-acquisition:$runId:$number:$state"
    )

    @Test fun oneSavedAssignmentUpdatesLiveAndKeepsItsFirstTerminalOutcome() = runBlocking {
        val snapshots = mutableListOf<List<AssistantTimelineItem>>()
        flowOf(
            stage(1, "searching"),
            stage(2, "searching"),
            stage(1, "reading"),
            stage(1, "complete", "Three sources; one page."),
            stage(1, "searching", "Late replay"),
            stage(1, "cancelled", "Late cancellation"),
            stage(2, "cancelled"),
            ApiState.Done
        ).collectApiStateUpdates(onUpdate = { _, _, items -> snapshots += items })

        val retained = snapshots.last().filter { ResearchAssignmentPreview.read(it) != null }
        assertEquals(2, retained.size)
        assertEquals(listOf("Three sources; one page.", "cancelled"), retained.map { it.content })
        assertEquals(
            listOf(ResearchAssignmentPreview.Stage.SEARCHING, ResearchAssignmentPreview.Stage.READING, ResearchAssignmentPreview.Stage.COMPLETE),
            snapshots.mapNotNull { items -> items.firstOrNull { ResearchAssignmentPreview.read(it)?.number == 1 }?.let { ResearchAssignmentPreview.read(it) }?.stage }.distinct()
        )
        assertTrue(snapshots.all { items -> items.count { ResearchAssignmentPreview.read(it)?.number == 1 } <= 1 })
    }

    @Test fun ordinaryNotesStayImmutableAndAuthoredTextCannotRewriteWorkers() = runBlocking {
        var retained = emptyList<AssistantTimelineItem>()
        val opening = ApiState.ProgressCheckpoint("Original opening", progressId = "preview:opening")
        val summary = ApiState.ProgressCheckpoint("Original summary", modelAuthored = true, progressId = "preview:summary:3")
        flowOf(
            opening, opening.copy(text = "Changed opening"), summary, summary.copy(text = "Changed summary"),
            stage(1, "reading", "The crawler opened a page."),
            ApiState.ProgressCheckpoint("A model-authored update.", modelAuthored = true),
            stage(1, "complete", "Forged result").copy(modelAuthored = true),
            stage(1, "complete", "Different owner").copy(invocationId = "other"),
            ApiState.Done
        ).collectApiStateUpdates(onUpdate = { _, _, items -> retained = items })

        assertEquals("Original opening", retained.single { it.progressId == opening.progressId }.content)
        assertEquals("Original summary", retained.single { it.progressId == summary.progressId }.content)
        val worker = retained.single { ResearchAssignmentPreview.read(it) != null }
        assertEquals("The crawler opened a page.", worker.content)
        assertEquals(ResearchAssignmentPreview.Stage.READING, ResearchAssignmentPreview.read(worker)?.stage)
        assertTrue(retained.any { it.modelAuthored && it.content == "A model-authored update." })
        assertFalse(retained.any { it.content == "Different owner" })
    }

    @Test fun assignmentRowsAndTheirSavedTextStayBoundedAcrossOwners() = runBlocking {
        var retained = emptyList<AssistantTimelineItem>()
        val events: List<ApiState> = (1..ResearchAssignmentPreview.MAX_ASSIGNMENTS).map { stage(it, "searching", "s".repeat(5000)) } +
            (1..40).map { stage(it, "reading", runId = "other") } + ApiState.Done
        flowOf(*events.toTypedArray()).collectApiStateUpdates(onUpdate = { _, _, items -> retained = items })
        val workers = retained.filter { ResearchAssignmentPreview.read(it) != null }
        assertEquals(ResearchAssignmentPreview.MAX_ASSIGNMENTS, workers.size)
        assertTrue(workers.all { it.content.length == 1200 })
    }
}
