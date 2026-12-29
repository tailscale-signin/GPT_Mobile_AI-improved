package dev.chungjungsoo.gptmobile.util

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.dto.ApiState
import dev.chungjungsoo.gptmobile.data.photos.PhotoGroup
import dev.chungjungsoo.gptmobile.data.photos.PhotoHit
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FreePhotoTimelineTest {
    private val owner = OutputLineage(OutputOrigin.APPLICATION_REPORT)
    private val group = PhotoGroup("Paris", listOf(PhotoHit("River", page = "https://example.org/river", creator = "Author", license = "CC0", licenseUrl = "", provider = "Openverse", previewId = "opaque")))

    @Test
    fun gallerySurvivesCompletionStorageAndRetryWithAnIdenticalHeading() = runBlocking {
        var timeline = emptyList<AssistantTimelineItem>()
        repeat(2) { attempt ->
            val first = group.copy(title = "Paris $attempt")
            flowOf(
                ApiState.Success("**Photo results**", owner, photoGroup = first),
                ApiState.Success("", owner, photoGroup = group),
                ApiState.Success(" · 2 photos", owner),
                ApiState.Done
            ).collectApiStateUpdates(
                restoredTimeline = timeline,
                onUpdate = { _, _, items -> timeline = items }
            )
            timeline = Json.decodeFromString<List<AssistantTimelineItem>>(Json.encodeToString(timeline))
            assertEquals(listOf(first, group), timeline.flatMap { it.photoGroups })
            assertEquals("**Photo results** · 2 photos", timeline.joinToString("") { it.content })
        }
    }

    @Test
    fun ordinaryModelOutputsCannotInsertAnImageRow() = runBlocking {
        var timeline = emptyList<AssistantTimelineItem>()
        flowOf(
            ApiState.Success("Text", owner),
            ApiState.Success("", OutputLineage(OutputOrigin.MODEL_TEXT), photoGroup = group),
            ApiState.Done
        ).collectApiStateUpdates(onUpdate = { _, _, items -> timeline = items })
        assertTrue(timeline.isNotEmpty())
        assertTrue(timeline.all { it.photoGroups.isEmpty() })
    }
}
