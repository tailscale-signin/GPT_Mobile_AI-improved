package dev.chungjungsoo.gptmobile.studio

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioIntegrationTest {
    private val device = StudioModel(
        StudioRoute.DEVICE,
        "sd",
        "SD",
        operations = StudioOperation.entries,
        maxReferences = 1,
        supportsSteps = true,
        resolutions = listOf("4K", "1K", "1.5K", "512", "2K")
    )
    private val request = StudioRequest(device, "a snowy street")
    private val job = StudioJob(roomId = 42, roomCreated = 8800, afterTurn = 91, request = request)

    @Test fun distinguishesCreationFromInspectionAndImplementation() {
        listOf("Please generate an image of Toronto", "Create a photorealistic portrait", "Draw me a picture", "Render a 3D image", "/image garden").forEach {
            assertEquals(it, StudioOperation.CREATE, StudioPolicy.intent(it, false))
        }
        listOf("Describe this photograph", "Make a photo editor", "Build an image generator", "Generate an image prompt", "What is in this photo?", "Add logging").forEach {
            assertNull(it, StudioPolicy.intent(it, false))
        }
        assertEquals(StudioOperation.EDIT, StudioPolicy.intent("Change the lighting to sunset.", true))
        assertEquals(StudioOperation.REMOVE_BACKGROUND, StudioPolicy.intent("Remove the background", true))
        assertNull(StudioPolicy.intent("Remove the background", false))
    }

    @Test fun qualityPresetsRespectOverridesAndDistilledModels() {
        val defaults = StudioQuality.entries.map { StudioPolicy.prepare(request.copy(quality = it)) }
        assertEquals(listOf("512", "1K", "1.5K", "2K", "4K", "4K"), defaults.map { it.resolution })
        assertEquals(listOf(8, 14, 20, 30, 40, 50), defaults.map { it.steps })
        assertEquals(4, StudioPolicy.prepare(request.copy(model = device.copy(family = "flux2"))).steps)
        val custom = StudioPolicy.prepare(request.copy(steps = 9, resolution = "2K", style = "Ink"))
        assertEquals(9, custom.steps)
        assertEquals("2K", custom.resolution)
        assertTrue("Ink" in custom.prompt)
    }

    @Test fun privateModeRejectsEveryRemoteDestination() {
        StudioPolicy.validate(request, true)
        StudioRoute.entries.filter { it != StudioRoute.DEVICE }.forEach { route ->
            assertTrue(runCatching { StudioPolicy.validate(request.copy(model = device.copy(route = route)), true) }.isFailure)
        }
    }

    @Test fun rejectsBadParametersAndMissingPhotos() {
        listOf(
            request.copy(steps = 0), request.copy(resolution = "4k+"), request.copy(count = 2),
            request.copy(operation = StudioOperation.EDIT), request.copy(seed = 10), request.copy(mask = "a.png"),
            request.copy(operation = StudioOperation.INPAINT, references = listOf("a.png")),
            request.copy(negative = "unsupported"), request.copy(guidance = Float.NaN),
            request.copy(references = listOf("a", "b"))
        ).forEach { assertTrue(runCatching { StudioPolicy.validate(it, false) }.isFailure) }
        StudioPolicy.validate(request.copy(operation = StudioOperation.INPAINT, references = listOf("a.png"), mask = "mask.png"), false)
    }

    @Test fun resumeNeverRepeatsUncertainCloudCharge() {
        val paid = job.copy(request = request.copy(model = device.copy(route = StudioRoute.OPENROUTER)))
        assertTrue(paid.resumable)
        assertFalse(paid.copy(stage = StudioStage.RUNNING).resumable)
        assertTrue(paid.copy(stage = StudioStage.RUNNING, remoteId = "saved").resumable)
        assertTrue(job.copy(stage = StudioStage.RUNNING).resumable)
    }

    private fun inStore(block: suspend (StudioJournal, File) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("studio").toFile()
        try {
            val journal = StudioJournal(root)
            journal.load()
            block(journal, root)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun queueSurvivesProcessDeathAndCancellationWinsLateCompletion() = inStore { store, root ->
        store.add(job)
        store.active(job.id) { it.copy(stage = StudioStage.RUNNING, remoteId = "exact-remote-id") }
        val reopened = StudioJournal(root)
        reopened.load()
        assertEquals("exact-remote-id", reopened.jobs.value.single().remoteId)
        assertEquals(91, reopened.jobs.value.single().afterTurn)
        reopened.active(job.id) { it.copy(stage = StudioStage.STOPPED) }
        assertNull(reopened.active(job.id) { it.copy(stage = StudioStage.COMPLETE) })
        assertEquals(StudioStage.STOPPED, reopened.jobs.value.single().stage)
        reopened.remove(job.id)
        assertTrue(root.list().orEmpty().isEmpty())
    }

    @Test fun aRendererTimeoutEndsTheJobAndRespectsAnEarlierStop() = inStore { store, _ ->
        store.add(job.copy(stage = StudioStage.RUNNING, preview = "temp.jpg", eta = 100))
        store.renderTimedOut(job.id)
        val failed = store.jobs.value.single()
        assertEquals(StudioStage.FAILED, failed.stage)
        assertFalse(failed.active)
        assertNull(failed.preview)
        assertNull(failed.eta)
        val stopped = job.copy(id = java.util.UUID.randomUUID().toString(), stage = StudioStage.STOPPED)
        store.add(stopped)
        store.renderTimedOut(stopped.id)
        assertTrue(stopped in store.jobs.value)
    }

    @Test fun followUpUsesLastSuccessfulImageOnlyInTheCurrentTurn() {
        val image = StudioImage("one", 42, "one.png", request, StudioReceipt("sd", "local"), 10, 20, 8, 9000)
        val ready = job.copy(stage = StudioStage.COMPLETE, images = listOf(image))
        val history = listOf(job.copy(stage = StudioStage.FAILED), job, ready)
        assertEquals(image, StudioPolicy.lastImage(history, job.afterTurn))
        assertNull(StudioPolicy.lastImage(history, job.afterTurn + 1))
    }

    @Test fun savedPhotosRetainEditsAndDeleteOnlySelectedSibling() = inStore { store, root ->
        store.add(job)
        val images = listOf("one", "two").map { id ->
            val file = File(store.directory(job.id), "$id.png").apply { writeText("original") }
            StudioImage(id, 42, file.path, request, StudioReceipt("sd", "local"), 10, 20, 8, 9000, jobId = job.id)
        }
        store.active(job.id) { it.copy(stage = StudioStage.COMPLETE, images = images) }
        store.update(images.last().copy(favourite = true, collection = "Art", path = "/outside/path"))
        val reopened = StudioJournal(root)
        reopened.load()
        reopened.remove(job.id, "one")
        assertFalse(File(images.first().path).exists())
        val kept = reopened.jobs.value.single().images.single()
        assertTrue(kept.favourite)
        assertEquals("Art", kept.collection)
        assertEquals(images.last().path, kept.path)
        reopened.remove(job.id, "two")
        assertFalse(File(images.last().path).exists())
    }

    @Test fun privateSessionNeverWritesJobOrPrompt() = inStore { _, root ->
        val session = StudioJournal(root, true)
        session.load()
        session.add(job)
        assertTrue(root.list().orEmpty().isEmpty())
        assertTrue(runCatching { session.directory("../foo") }.isFailure)
        assertTrue(runCatching { session.add(job) }.isFailure)
    }

    @Test fun maskPreservesEveryChannelOutsideAndBlendsPartialSelection() {
        assertEquals(0x12003456, StudioPixels.blend(0x12003456, -1, 0))
        assertEquals(-1, StudioPixels.blend(0, -1, 255))
        assertEquals(0x80808080.toInt(), StudioPixels.blend(0, -1, 128))
    }

    @Test fun cutoutPreservesEnclosedPixelsAndSharpenKeepsAlpha() {
        val pixels = IntArray(25) { -1 }
        listOf(6, 7, 8, 11, 13, 16, 17, 18).forEach { pixels[it] = 0xff000000.toInt() }
        StudioPixels.cutout(pixels, 5)
        assertEquals(0, pixels[0])
        assertEquals(-1, pixels[12])
        assertEquals(0xff000000.toInt(), pixels[6])
        val row = intArrayOf(0, 0x6000cc00, 0)
        val result = IntArray(3)
        StudioPixels.sharpen(row, row, row, result)
        assertEquals(0x6000ff00, result[1])
    }

    @Test fun overlappingDeliveryAndMissingCompletedAssetsCannotStartAnotherCharge() = inStore { store, root ->
        store.add(job)
        var dispatches = 0
        assertTrue(
            store.singleExecution(job.id) {
                dispatches++
                assertFalse(
                    store.singleExecution(job.id) {
                        dispatches++
                        true
                    }
                )
                true
            }
        )
        assertEquals(1, dispatches)
        val output = File(store.directory(job.id), "lost.png").apply { writeText("short") }
        val image = StudioImage("lost", 42, output.path, request, StudioReceipt("sd", "local"), 10, 20, 80, 9000, jobId = job.id)
        store.active(job.id) { it.copy(stage = StudioStage.COMPLETE, images = listOf(image)) }
        val restored = StudioJournal(root)
        restored.load()
        val failed = restored.jobs.value.single()
        assertEquals(StudioStage.FAILED, failed.stage)
        assertTrue(failed.images.isEmpty())
        assertFalse(failed.active)
        assertNull(restored.active(job.id) { it.copy(stage = StudioStage.RUNNING) })
    }
}
