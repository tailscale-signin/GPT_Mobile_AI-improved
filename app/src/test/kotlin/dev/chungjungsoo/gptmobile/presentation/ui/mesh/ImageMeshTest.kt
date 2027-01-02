package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import dev.chungjungsoo.gptmobile.presentation.ui.chat.StudioItem
import dev.chungjungsoo.gptmobile.presentation.ui.chat.studioTimeline
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioJob
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioReceipt
import dev.chungjungsoo.gptmobile.studio.StudioRequest
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.StudioStage
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.OrbitSample
import dev.chungjungsoo.gptmobile.studio.mesh.PHOTO_WATCH_WINDOWS
import dev.chungjungsoo.gptmobile.studio.mesh.afterFailure
import dev.chungjungsoo.gptmobile.studio.mesh.allowSubmission
import dev.chungjungsoo.gptmobile.studio.mesh.canCheckPhoto
import dev.chungjungsoo.gptmobile.studio.mesh.canFollowPhoto
import dev.chungjungsoo.gptmobile.studio.mesh.checkPhotoNow
import dev.chungjungsoo.gptmobile.studio.mesh.confirmCurrentOffer
import dev.chungjungsoo.gptmobile.studio.mesh.converting
import dev.chungjungsoo.gptmobile.studio.mesh.disabledBeforeUpload
import dev.chungjungsoo.gptmobile.studio.mesh.discoverLocalMeshes
import dev.chungjungsoo.gptmobile.studio.mesh.holdPhoto
import dev.chungjungsoo.gptmobile.studio.mesh.lastPhotoUpdate
import dev.chungjungsoo.gptmobile.studio.mesh.missedPhotoStatus
import dev.chungjungsoo.gptmobile.studio.mesh.nextPhotoWindow
import dev.chungjungsoo.gptmobile.studio.mesh.payload
import dev.chungjungsoo.gptmobile.studio.mesh.photoRetryMillis
import dev.chungjungsoo.gptmobile.studio.mesh.reconcile
import dev.chungjungsoo.gptmobile.studio.mesh.reconnectingPhoto
import dev.chungjungsoo.gptmobile.studio.mesh.stopTracking
import dev.chungjungsoo.gptmobile.studio.mesh.str
import java.io.File
import java.nio.IntBuffer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageMeshTest {
    private val journal = Json { encodeDefaults = true }
    private val origin = StudioModel(StudioRoute.GATEWAY, "image", "Model", "pc", authority = "desktop")
    private val request = StudioRequest(origin, "Private description")
    private val image = StudioImage("B", 4, "full.png", request, StudioReceipt("photo", "Gateway"), 1280, 1024, 1024, 10, jobId = "render")
    private val job = StudioJob("render", 4, 12, 7, request, stage = StudioStage.COMPLETE, images = listOf(image.copy(id = "A", path = "other.png"), image))
    private val target = MeshEngine("pc", "desktop", "Gateway", false, listOf("generate"), modelId = "trellis_2_detail.safetensors", idleSwitch = true)
    private val form = image.meshReference(MeshOptions(faces = 50000, texture = 2048))
    private val source = checkNotNull(image.studioSource(listOf(job)))

    private val conversion = form.proposal(target, 99).copy(
        roomId = job.roomId,
        roomCreated = job.roomCreated,
        imageShortcut = true,
        tripoSources = listOf(source)
    )

    @Test
    fun photoComparisonReusesOnlySmallUnchangedPreviewsUntilCleared() = runBlocking {
        val file = File.createTempFile("inline-comparison", ".glb")
        try {
            file.writeBytes(OrbitSample.glb())
            val cache = MeshPreviewCache()
            val first = cache.open(file)
            assertTrue(cache.populated)
            assertSame(first, cache.open(file))
            cache.clear()
            assertFalse(cache.populated)
            val reopened = cache.open(file)
            assertNotSame(first, reopened)
            val tiny = MeshPreviewCache(budget = 64)
            assertNotSame(tiny.open(file), tiny.open(file))
            file.writeBytes(byteArrayOf(1))
            assertTrue(runCatching { cache.open(file) }.isFailure)
        } finally {
            file.delete()
        }
    }

    @Test
    fun conversionReplacesOnlyTheChosenCandidateAndKeepsItsScrollKey() {
        for (phase in listOf("queued", "running", "paused", "downloading", "failed", "done")) {
            val row = conversion.copy(phase = phase)
            val item = studioTimeline(listOf(job), listOf(row)).single() as StudioItem.Image
            assertEquals("image-render", item.key)
            assertEquals(job.afterTurn, item.afterTurn)
            assertEquals(mapOf("B" to row), item.models)
            assertEquals(listOf("A", "B"), item.job.images.map { it.id })
        }
    }

    @Test
    fun previousCopiesAndOrphanedModelsAreNeverHidden() {
        val older = conversion.copy(id = "older", created = 1, phase = "done", file = "model.glb")
        val newer = conversion.copy(id = "newer", created = 2)
        val sibling = conversion.copy(id = "other", tripoSources = listOf(source.copy(imageId = "A")))
        val jobs = listOf(older, newer, sibling)
        val visible = studioTimeline(listOf(job), jobs)
        assertEquals(2, visible.size)
        assertEquals(older, visible.filterIsInstance<StudioItem.Model>().single().job)
        assertEquals(mapOf("B" to newer, "A" to sibling), visible.filterIsInstance<StudioItem.Image>().single().models)
        assertEquals(3, studioTimeline(emptyList(), jobs).filterIsInstance<StudioItem.Model>().size)
        val partial = job.copy(images = listOf(image))
        assertEquals(setOf(older, sibling), studioTimeline(listOf(partial), jobs).filterIsInstance<StudioItem.Model>().map { it.job }.toSet())
    }

    @Test
    fun restoredConversionCannotAttachToReusedRoomIdsOrManualAndCloudJobs() {
        val restored = journal.decodeFromString(MeshRecord.serializer(), journal.encodeToString(MeshRecord.serializer(), conversion))
        assertEquals(conversion, (studioTimeline(listOf(job), listOf(restored)).single() as StudioItem.Image).models[image.id])
        for (other in listOf(
            restored.copy(roomCreated = 8),
            restored.copy(roomId = 8),
            restored.copy(tripoSources = listOf(source.copy(roomCreated = 8))),
            restored.copy(tripoSources = listOf(source.copy(jobId = "different"))),
            restored.copy(imageShortcut = false),
            restored.copy(engine = target.copy(cloud = true)),
            restored.copy(engine = target.copy(tripo = true)),
            restored.copy(operation = "render"),
            restored.copy(refs = 2)
        )) {
            assertEquals(2, studioTimeline(listOf(job), listOf(other)).size)
        }
        assertEquals(2, studioTimeline(listOf(job.copy(stage = StudioStage.RUNNING)), listOf(restored)).size)
        assertEquals(2, studioTimeline(listOf(job.copy(roomCreated = 8)), listOf(restored)).size)
    }

    @Test
    fun exactCompletedCandidateOnlyAndNoPromptInPayload() {
        assertEquals("B", source.imageId)
        assertEquals(12L, source.roomCreated)
        assertNull(image.studioSource(listOf(job.copy(stage = StudioStage.RUNNING))))
        assertNull(image.studioSource(listOf(job.copy(roomId = 8))))
        assertNull(image.copy(path = "preview.png").studioSource(listOf(job)))
        assertNull(image.copy(jobId = "another").studioSource(listOf(job)))
        assertEquals("full.png", form.photos.single().path)
        val payload = form.proposal(target, 9).payload(listOf("image-data"))
        assertEquals("image-data", payload.str("input"))
        assertEquals(target.modelId, payload.str("model"))
        assertEquals("2048", payload.str("texture_size"))
        assertFalse(payload.toString().contains(request.prompt))
    }

    @Test
    fun reviewKeepsOnlyTheExactImageLinkedAndNeverMovesAcrossRooms() {
        val reviewed = image.meshReference(form.options, source).copy(photoName = "Revised title")
        val local = reviewed.proposal(target, 8).copy(roomId = job.roomId, roomCreated = job.roomCreated)
        val linked = local.attachImage(reviewed)
        assertTrue(linked.imageShortcut)
        assertEquals(listOf(source), linked.tripoSources)
        assertEquals(linked, (studioTimeline(listOf(job), listOf(linked)).single() as StudioItem.Image).models["B"])
        assertFalse(local.attachImage(form).imageShortcut)
        assertFalse(local.attachImage(reviewed.copy(photos = listOf(reviewed.photos.single().copy(path = "other.png")))).imageShortcut)
        assertFalse(local.copy(engine = target.copy(idleSwitch = false)).attachImage(reviewed).imageShortcut)
        assertFalse(local.copy(engine = target.copy(cloud = true)).attachImage(reviewed).imageShortcut)
        assertThrows(IllegalStateException::class.java) { local.copy(roomCreated = job.roomCreated + 1).attachImage(reviewed) }
    }

    @Test
    fun lookupPrioritizesTheSourcePcAndOnlyUsesPinnedPcForNonGatewayImages() {
        val other = MeshChoice("pc2", "test")
        assertEquals("pc", image.gatewayForConversion(other))
        val external = image.copy(request = request.copy(model = origin.copy(route = StudioRoute.OPENROUTER)))
        assertEquals("pc2", external.gatewayForConversion(other))
        assertNull(external.gatewayForConversion(null))
    }

    @Test
    fun wireChunksKeepTriangleEdgesAndByteOffsetsAcrossBoundaries() {
        val triangles = IntBuffer.wrap(intArrayOf(3, 1, 0, 2, 1, 3, 0, 1, 2))
        val scratch = IntBuffer.allocate(13)
        val offsets = mutableListOf<Int>()
        val indices = mutableListOf<Int>()
        triangles.wireChunks(scratch) { offset, edges ->
            offsets += offset
            while (edges.hasRemaining()) indices += edges.get()
        }
        assertEquals(listOf(0, 48), offsets)
        assertEquals(listOf(3, 1, 1, 0, 0, 3, 2, 1, 1, 3, 3, 2, 0, 1, 1, 2, 2, 0), indices)
        assertEquals(0, triangles.position())
        assertThrows(IllegalArgumentException::class.java) { triangles.wireChunks(IntBuffer.allocate(5)) { _, _ -> } }
    }

    @Test
    fun aPinnedModelMustBeReadyOnTheOriginalGateway() {
        val other = target.copy(modelId = "trellis_2_lite.safetensors")
        val pc = target.copy(uid = "elsewhere")
        val mixed = listOf(pc, target.copy(cloud = true), other, target)
        assertEquals(target, image.quickGateway(mixed, target.choice))
        assertEquals(target, image.quickGateway(listOf(pc, target), null))
        assertNull(image.quickGateway(mixed, null))
        assertNull(image.quickGateway(listOf(other), target.choice))
        assertNull(image.quickGateway(mixed, pc.choice))
        assertNull(image.quickGateway(listOf(target.copy(authority = "moved")), target.choice))
        assertNull(image.quickGateway(listOf(target.copy(operations = listOf("smoke"))), null))
        assertNull(image.quickGateway(listOf(target.copy(idleSwitch = false)), null))
        assertNull(image.quickGateway(listOf(target.copy(cloud = true)), null))
        assertNull(image.quickGateway(listOf(target.copy(tripo = true)), null))
    }

    @Test
    fun switchCapabilityAndModelMustRemainValidUntilDispatch() {
        val doc = Json.parseToJsonElement(
            """{"schemaVersion":1,"operations":["generate"],"qualified":true,"comfyui":true,
                 "supportsIdleModelSwitch":true,"models":[{"id":"trellis_2_detail.safetensors","ready":true}]}"""
        ).jsonObject
        val current = discoverLocalMeshes(doc, "pc", "desktop", "Gateway").single()
        val row = form.proposal(target, 1).copy(imageShortcut = true)
        row.confirmCurrentOffer(current)
        assertThrows(IllegalStateException::class.java) { row.confirmCurrentOffer(current.copy(idleSwitch = false)) }
        assertThrows(IllegalStateException::class.java) { row.confirmCurrentOffer(current.copy(modelId = "trellis_2_lite.safetensors")) }
        assertThrows(IllegalStateException::class.java) { row.confirmCurrentOffer(current.copy(authority = "changed")) }
    }

    @Test
    fun longRendersFollowOnlyTheAcceptedLocalIdAndNeverResubmit() {
        val sending = conversion.copy(phase = "sending", remote = conversion.id)
        val watching = sending.copy(phase = "running")
        val wrong = listOf(
            conversion, sending, watching.copy(remote = "other"), watching.copy(engine = target.copy(cloud = true)),
            watching.copy(engine = target.copy(tripo = true)), watching.copy(imageShortcut = false),
            watching.copy(operation = "render"), watching.copy(refs = 2), watching.stopTracking(),
            watching.copy(phase = "done", file = "model.glb"), watching.copy(phase = "failed")
        )
        for (row in wrong) {
            assertFalse(row.canFollowPhoto)
            assertNull(row.nextPhotoWindow(0))
        }
        var window = 0
        while (true) {
            window = watching.nextPhotoWindow(window) ?: break
            assertTrue(window < PHOTO_WATCH_WINDOWS)
        }
        assertEquals(PHOTO_WATCH_WINDOWS - 1, window)
        assertNull(watching.nextPhotoWindow(-1))
        val interrupted = sending.afterFailure(null, true, 0, "Offline")
        assertEquals(sending.remote, interrupted.remote)
        assertFalse(interrupted.canFollowPhoto)
        assertEquals("sending", interrupted.phase)
        val disconnected = watching.afterFailure(503, false, 5, "Reconnect")
        assertTrue(disconnected.canResume)
        assertEquals(watching.remote, disconnected.remote)
        assertNull(disconnected.nextPhotoWindow(0))
    }

    @Test
    fun disconnectedPhotoPreservesLastStageAndReturnsToTheSameModel() {
        val live = conversion.copy(phase = "running", remote = conversion.id, status = "Baking occlusion", percent = 85)
        val waiting = live.missedPhotoStatus()
        assertEquals("Baking occlusion · 85%", waiting.lastPhotoUpdate)
        assertTrue(waiting.canCheckPhoto)
        assertEquals(2000L, waiting.photoRetryMillis)
        val checking = waiting.checkPhotoNow()
        assertTrue(checking.reconnectingPhoto)
        assertFalse(checking.canCheckPhoto)
        assertEquals(checking, checking.checkPhotoNow())
        val restored = journal.decodeFromString(MeshRecord.serializer(), journal.encodeToString(MeshRecord.serializer(), checking))
        assertEquals(checking, restored)
        val progress = Json.parseToJsonElement(
            """{"id":"${live.id}","operation":"generate","status":"running","message":"Exporting GLB","progress":95}"""
        ).jsonObject
        val resumed = restored.reconcile(progress)
        assertEquals(live.copy(status = "Exporting GLB", percent = 95), resumed)
        assertNull(resumed.lastPhotoUpdate)
        val completed = Json.parseToJsonElement("""{"id":"${live.id}","operation":"generate","status":"completed"}""").jsonObject
        val saving = waiting.reconcile(completed)
        assertEquals("downloading", saving.phase)
        assertEquals(live.id, saving.remote)
        assertFalse(saving.reconnectingPhoto)
        assertEquals(0, saving.photoFailures)
        assertThrows(IllegalArgumentException::class.java) {
            waiting.reconcile(Json.parseToJsonElement("""{"id":"other","operation":"generate","status":"completed"}""").jsonObject)
        }
    }

    @Test
    fun reconnectIsBoundedAndNeverRestartsAnUnsentCancelledOrPaidJob() {
        val live = conversion.copy(phase = "running", remote = conversion.id, percent = 85)
        val legacy = live.copy(status = "Waiting to reconnect")
        assertTrue(legacy.canCheckPhoto)
        assertEquals("85%", legacy.lastPhotoUpdate)
        var interrupted = live
        repeat(20) {
            interrupted = interrupted.missedPhotoStatus()
            assertTrue(interrupted.canCheckPhoto)
            assertTrue(interrupted.photoRetryMillis in 2000L..30000L)
        }
        val paused = interrupted.missedPhotoStatus()
        assertTrue(paused.canResume)
        assertEquals(live.remote, paused.remote)
        val invalid = listOf(
            conversion, live, paused, legacy.stopTracking(), legacy.copy(remote = "other"),
            legacy.copy(phase = "sending"), legacy.copy(phase = "downloading"),
            legacy.copy(engine = target.copy(cloud = true)), legacy.copy(imageShortcut = false)
        )
        for (row in invalid) {
            assertFalse(row.canCheckPhoto)
            assertEquals(row, row.checkPhotoNow())
        }
    }

    @Test
    fun completedGatewayJobCanPauseDownloadWithoutStartingAnotherConversion() {
        val remote = conversion.copy(phase = "running", remote = conversion.id)
        val doc = Json.parseToJsonElement(
            """{"id":"${remote.id}","operation":"generate","status":"completed","model":"${target.modelId}"}"""
        ).jsonObject
        val saving = remote.reconcile(doc)
        assertTrue(saving.canFollowPhoto)
        assertNull(saving.nextPhotoWindow(1))
        val paused = saving.stopTracking()
        assertEquals("paused", paused.phase)
        assertEquals(remote.id, paused.remote)
        assertTrue(paused.canResume)
        assertTrue(paused.converting(source))
        assertFalse(paused.canFollowPhoto)
        assertEquals("downloading", paused.copy(phase = "running").reconcile(doc).phase)
    }

    @Test
    fun eitherDisabledStudioProtectsUnsentInputAndLeavesAResumableRow() {
        assertFalse(conversion.allowSubmission(meshEnabled = false, imageEnabled = true))
        assertFalse(conversion.allowSubmission(meshEnabled = true, imageEnabled = false))
        assertTrue(conversion.allowSubmission(meshEnabled = true, imageEnabled = true))
        assertTrue(conversion.copy(imageShortcut = false).allowSubmission(meshEnabled = true, imageEnabled = false))
        val pending = conversion.holdPhoto()
        assertTrue(pending.canResume)
        assertFalse(pending.active)
        assertTrue(pending.converting(source))
        assertEquals("", pending.remote)
        assertEquals(pending, conversion.copy(phase = "sending", remote = conversion.id).disabledBeforeUpload())
        assertThrows(IllegalStateException::class.java) { conversion.copy(remote = conversion.id).holdPhoto() }
        assertEquals("stopped", conversion.stopTracking().phase)
    }

    @Test
    fun guardOnlyBlocksRepeatStartsForAnUnfinishedConversion() {
        val row = MeshRecord(title = "B", operation = "generate", engine = target, refs = 1, tripoSources = listOf(source))
        assertTrue(row.converting(source))
        assertTrue(row.copy(phase = "paused", remote = "task").converting(source))
        assertFalse(row.copy(phase = "done", file = "model.glb").converting(source))
        assertFalse(row.converting(source.copy(imageId = "A")))
        assertFalse(row.converting(source.copy(roomCreated = 77)))
        assertFalse(row.copy(engine = target.copy(cloud = true)).converting(source))
    }
}
