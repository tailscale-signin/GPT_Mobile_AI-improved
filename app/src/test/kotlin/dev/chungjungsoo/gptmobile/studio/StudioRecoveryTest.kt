package dev.chungjungsoo.gptmobile.studio

import dev.chungjungsoo.gptmobile.studio.mesh.MeshLibrary
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.afterFailure
import dev.chungjungsoo.gptmobile.studio.mesh.bindTripoKey
import dev.chungjungsoo.gptmobile.studio.mesh.checkTripo
import dev.chungjungsoo.gptmobile.studio.mesh.tripoEngine
import dev.chungjungsoo.gptmobile.studio.mesh.tripoProgress
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StudioRecoveryTest {
    @get:Rule val folder = TemporaryFolder()

    private val request = StudioRequest(StudioModel(StudioRoute.GEMINI, "image", "Example"), "fixture")
    private val job = StudioJob(roomId = 0, roomCreated = 0, afterTurn = 0, request = request)
    private val model = MeshRecord(title = "A mug", operation = "generate", engine = tripoEngine("old-revision"))

    @Test fun submittedTaskSurvivesPricingChangesAndOnlyTheOriginalKeyCanPoll() {
        val key = "tsk_" + "fixture".repeat(4)
        val old = model.copy(engine = model.engine!!.copy(textPrice = "0.25"))
        val paid = old.copy(phase = "running", remote = "task-123", tripoKeyBinding = old.bindTripoKey(key))
        assertTrue(runCatching { old.checkTripo("old-revision", key) }.isFailure)
        paid.checkTripo("new-revision", key)
        assertTrue(runCatching { paid.checkTripo("new-revision", key + "2") }.isFailure)
        assertTrue(runCatching { paid.checkTripo(null, key) }.isFailure)
        assertNotEquals(paid.tripoKeyBinding, old.copy(id = UUID.randomUUID().toString()).bindTripoKey(key))
        val legacy = paid.copy(tripoKeyBinding = "")
        legacy.checkTripo("old-revision", key)
        assertTrue(runCatching { legacy.checkTripo("new-revision", key) }.isFailure)
        val doc = Json.parseToJsonElement(
            """{"status":"success","task_id":"task-123","type":"text_to_model","input":{"model_version":"v3.6-20261201"},"output":{"model_url":"https://assets.invalid/abc"},"credits_consumed":40}"""
        ).jsonObject
        val next = paid.tripoProgress(doc)
        assertEquals("downloading", next.phase)
        assertTrue(next.receipt.contains("40 credits"))
        assertTrue(next.receipt.contains("version differs"))
        assertFalse(next.toString().contains(key))
        assertFalse(next.toString().contains("assets.invalid"))
    }

    @Test fun unsentQueueCanWaitButUnknownSubmissionNeverRetries() {
        val error = IOException()
        assertTrue(job.waitForNetwork(error, 6))
        assertFalse(job.waitForNetwork(error, 12))
        assertFalse(job.waitForNetwork(StudioHttpFailure(403), 0))
        val sent = job.copy(stage = StudioStage.RUNNING)
        assertFalse(sent.waitForNetwork(error, 0))
        assertTrue(sent.copy(remoteId = "task-123").waitForNetwork(error, 0))
        assertTrue(model.afterFailure(null, true, 6, "Offline").active)
        assertFalse(model.copy(phase = "sending").afterFailure(null, true, 0, "Offline").canResume)
        assertTrue(StudioRoute.OPENROUTER.paidRender && StudioRoute.GEMINI.paidRender)
        assertFalse(StudioRoute.GATEWAY.paidRender || StudioRoute.DEVICE.paidRender)
        assertTrue(STUDIO_PAID_TIMEOUT_MS < 600_000L)
    }

    @Test fun resumePollsTheExistingIdAndCannotReplayAnUncertainCharge() = runBlocking {
        val library = StudioJournal(folder.newFolder())
        library.load()
        library.add(job.copy(stage = StudioStage.PAUSED, remoteId = "accepted-job"))
        val resumed = library.resumeRemote(job.id)
        assertEquals(StudioStage.RUNNING, resumed.stage)
        assertEquals("accepted-job", resumed.remoteId)
        assertTrue(runCatching { library.resumeRemote(job.id) }.isFailure)
        val uncertain = job.copy(id = UUID.randomUUID().toString(), stage = StudioStage.PAUSED)
        library.add(uncertain)
        assertTrue(runCatching { library.resumeRemote(uncertain.id) }.isFailure)
    }

    @Test fun disconnectedMeshRetainsReferencesUntilItIsStopped() = runBlocking {
        val root = folder.newFolder()
        val library = MeshLibrary(root)
        library.load()
        val row = model.copy(refs = 1).afterFailure(503, false, 12, "Offline")
        assertEquals("unsent", row.phase)
        assertTrue(row.canResume)
        val dir = library.directory(row.id).apply { mkdirs() }
        val source = File(dir, "ref-0").apply { writeText("reference") }
        library.insert(row)
        library.purgeInputs(row)
        val restarted = MeshLibrary(root)
        restarted.load()
        assertTrue(source.isFile)
        assertTrue(restarted.records.value.single().canResume)
        library.purgeInputs(row.copy(phase = "stopped"))
        assertFalse(source.exists())
    }

    @Test fun privateCleanupRunsAtStartupButPreservesFilesCreatedThisSession() {
        val cache = folder.newFolder()
        val first = PrivateStudioCleanup()
        for (name in listOf("studio-private", "mesh-private", "studio-masks", "other")) {
            File(File(cache, name).apply { mkdirs() }, "orphan").writeText("fixture")
        }
        first.run(cache)
        assertEquals(listOf("other"), cache.list().orEmpty().toList())
        val fresh = File(File(cache, "mesh-private").apply { mkdirs() }, "model.glb").apply { writeText("fixture") }
        first.run(cache)
        assertTrue(fresh.isFile)
        PrivateStudioCleanup().run(cache)
        assertFalse(fresh.exists())
    }

    @Test fun imageCorruptionRecoversOnlyLastCommittedReceiptAndNeverExportsReferences() = runBlocking {
        val root = folder.newFolder()
        var store = StudioJournal(root)
        store.load()
        store.add(job)
        store.active(job.id) { it.copy(stage = StudioStage.RUNNING, remoteId = "receipt") }
        val dir = store.directory(job.id)
        File(dir, "job.json").writeText("{")
        store = StudioJournal(root).apply { load() }
        assertEquals("receipt", store.jobs.value.single().remoteId)
        assertTrue(File(dir, "job.json").readText().contains("receipt"))
        File(dir, "job.json").writeText("{")
        File(dir, "job.json.safe").writeText("{")
        File(dir, "reference-0.png").writeText("secret")
        File(dir, "preview-17.jpg").writeText("unfinished")
        val name = "${UUID.randomUUID()}.png"
        File(dir, name).writeText("output")
        store = StudioJournal(root).apply { load() }
        assertEquals(StudioStage.DAMAGED, store.jobs.value.single().stage)
        assertFalse(store.jobs.value.single().active)
        val out = ByteArrayOutputStream()
        dir.exportDamagedMedia(false, out)
        ZipInputStream(out.toByteArray().inputStream()).use {
            assertEquals(name, it.nextEntry.name)
            assertEquals("output", it.readBytes().decodeToString())
            assertNull(it.nextEntry)
        }
        store.remove(job.id)
        assertFalse(dir.exists())
    }

    @Test fun meshCorruptionCannotRewindToQueuedOrHideStoredModel() = runBlocking {
        val root = folder.newFolder()
        var library = MeshLibrary(root)
        library.load()
        library.insert(model)
        library.change(model.id) { it.copy(phase = "sending") }
        val dir = library.directory(model.id)
        File(dir, "asset.json").writeText("broken")
        library = MeshLibrary(root).apply { load() }
        assertEquals("sending", library.records.value.single().phase)
        File(dir, "asset.json").writeText("broken")
        File(dir, "asset.json.safe").writeText("broken")
        File(dir, "model.glb").writeText("output")
        library = MeshLibrary(root).apply { load() }
        val damaged = library.records.value.single()
        assertEquals("damaged", damaged.phase)
        assertFalse(damaged.active || damaged.canResume)
        assertEquals("model.glb", dir.recoverableMedia(true).single().name)
        library.remove(damaged.id)
        assertFalse(dir.exists())
    }

    @Test fun restoringModelsNeverReclaimsConcurrentUploadsOrDownloads() = runBlocking {
        val root = folder.newFolder()
        val store = MeshLibrary(root).apply { load() }
        val active = model.copy(phase = "downloading", remote = "paid-task")
        store.insert(active)
        val transfer = File(store.directory(active.id), "receiving.789.glb").apply { writeText("partial") }
        val staging = store.directory(UUID.randomUUID().toString()).apply { mkdirs() }
        val input = File(staging, "ref-0").apply { writeText("private input") }
        val restored = MeshRecord(title = "Restored", phase = "done", file = "model.glb")
        val dir = store.directory(restored.id).apply { mkdirs() }
        File(dir, restored.file).writeText("output")
        File(dir, "asset.json").writeText(Json.encodeToString(MeshRecord.serializer(), restored))
        store.reload(setOf(restored.id))
        assertEquals(setOf(restored.id, active.id), store.records.value.map { it.id }.toSet())
        assertEquals(active, store.records.value.single { it.id == active.id })
        assertEquals("partial", transfer.readText())
        assertEquals("private input", input.readText())
    }

    @Test fun restoringImagesDoesNotAdoptUncommittedDirectoriesOrReloadOtherJobs() = runBlocking {
        val store = StudioJournal(folder.newFolder()).apply { load() }
        store.add(job)
        val staging = store.directory(UUID.randomUUID().toString()).apply { mkdirs() }
        File(staging, "reference-0.png").writeText("in progress")
        val restored = job.copy(id = UUID.randomUUID().toString(), stage = StudioStage.COMPLETE)
        val dir = store.directory(restored.id).apply { mkdirs() }
        File(dir, "job.json").writeText(Json.encodeToString(StudioJob.serializer(), restored))
        store.reload(emptySet())
        assertEquals(listOf(job), store.jobs.value)
        store.reload(setOf(restored.id))
        assertEquals(setOf(restored.id, job.id), store.jobs.value.map { it.id }.toSet())
        assertEquals(job, store.jobs.value.single { it.id == job.id })
        assertTrue(runCatching { store.reload(setOf("../foreign")) }.isFailure)
    }

    @Test fun storageAndResolutionLimitsRejectImpossibleJobsBeforeRendering() {
        assertTrue(runCatching { requireStudioSpace(folder.newFolder(), Long.MAX_VALUE) }.isFailure)
        assertEquals(4096 to 3072, photoOutputSize(4096, 3072, StudioOperation.ENHANCE))
        assertEquals(4096 to 3072, photoOutputSize(4096, 3072, StudioOperation.REMOVE_BACKGROUND))
        assertEquals(8192 to 2048, photoOutputSize(4096, 1024, StudioOperation.UPSCALE))
        val resized = checkNotNull(photoOutputSize(4096, 3072, StudioOperation.UPSCALE))
        assertTrue(resized.first > 4096 && resized.second > 3072 && resized.first * resized.second <= 16_777_216)
        assertNull(photoOutputSize(4096, 4096, StudioOperation.UPSCALE))
        assertNull(photoOutputSize(Int.MAX_VALUE, Int.MAX_VALUE, StudioOperation.ENHANCE))
    }

    @Test fun oldGatewayExplainsHowToEnableAutomaticModelSwitching() {
        val legacy = "GPU memory is low. Unload an idle model before rendering."
        assertEquals(
            "Update Gateway on your PC for automatic model switching, then retry this image.",
            gatewayImageMessage(legacy)
        )
        assertNull(gatewayImageMessage("$legacy Bearer value"))
    }

    @Test fun gatewayAdviceKeepsTheUsefulReasonAndDropsPathsAndCredentials() {
        listOf(
            "Waiting for GPU memory on the Gateway. 320 MiB free, 768 MiB to start.",
            "Rendering in smaller sections to save GPU memory.",
            "The model ran out of GPU memory. Try one image at a smaller size."
        ).forEach { assertEquals(it, gatewayImageMessage(it)) }
        listOf("https://example.invalid/a", "C:\\users\\example", "API key hidden", "Bearer value", "GPU\nsecret", "x".repeat(200))
            .forEach { assertNull(gatewayImageMessage(it)) }
    }
}
