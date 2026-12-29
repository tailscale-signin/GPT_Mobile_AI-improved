package dev.chungjungsoo.gptmobile.presentation.ui.studio

import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.presentation.ui.chat.allowsDraftPrivacy
import dev.chungjungsoo.gptmobile.presentation.ui.chat.meshPrompt
import dev.chungjungsoo.gptmobile.presentation.ui.chat.reviewMeshInChat
import dev.chungjungsoo.gptmobile.presentation.ui.chat.studioTimeline
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshDraft
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.editDetails
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioJob
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioReceipt
import dev.chungjungsoo.gptmobile.studio.StudioRequest
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.StudioStage
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshInput
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.arr
import dev.chungjungsoo.gptmobile.studio.mesh.checkStudioSources
import dev.chungjungsoo.gptmobile.studio.mesh.confirmPhotoUpload
import dev.chungjungsoo.gptmobile.studio.mesh.payload
import dev.chungjungsoo.gptmobile.studio.mesh.str
import dev.chungjungsoo.gptmobile.studio.mesh.trackStudioSources
import dev.chungjungsoo.gptmobile.studio.mesh.tripoBody
import dev.chungjungsoo.gptmobile.studio.mesh.tripoCommand
import dev.chungjungsoo.gptmobile.studio.mesh.tripoEngine
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TripoImagesTest {
    private val request = StudioRequest(StudioModel(StudioRoute.DEVICE, "local", "Local"), "Never forward my image prompt")
    private val receipt = StudioReceipt("local", "fixture")
    private val images = List(5) { i ->
        StudioImage("img$i", 7, "local-$i.png", request, receipt, 512, 512, 123L, 456L, jobId = "origin")
    }
    private val job = StudioJob("origin", 7, 87L, 4, request, stage = StudioStage.COMPLETE, images = images)
    private val engine = tripoEngine("revision")

    @Test
    fun onlyCompletedOwnedOutputsAreEligibleAndTheSelectionMustStillMatch() {
        assertTrue(tripoImages(listOf(job.copy(stage = StudioStage.RUNNING))).isEmpty())
        val first = images.first()
        val bad = listOf(first.copy(jobId = "other"), first.copy(roomId = 9), first.copy(path = ""))
        assertTrue(tripoImages(listOf(job.copy(images = bad))).isEmpty())
        val current = tripoImages(listOf(job, job))
        assertEquals(images, current)
        assertNull(tripoDraft(emptyList(), current))
        assertNull(tripoDraft(images, current))
        assertNull(tripoDraft(listOf(first, first), current))
        assertNull(tripoDraft(listOf(first), current.drop(1)))
        assertNull(tripoDraft(listOf(first.copy(path = "new")), current))
        assertNull(tripoDraft(listOf(first.copy(jobId = "new")), current))
    }

    @Test
    fun stagedViewsRetainOwnershipAcrossRestartWithoutForwardingChatMetadata() {
        val root = File("image-studio/library")
        val image = images.first().copy(path = File(root, "origin/scene.png").path)
        val current = job.copy(images = listOf(image))
        val chosen = listOf(MeshInput(image.path), MeshInput("photo.png"))
        val draft = MeshRecord(title = "Object", engine = engine, operation = "generate", refs = 2)
        val staged = draft.trackStudioSources(chosen, root, File("private"), listOf(current))
        assertEquals(1, staged.tripoSources.size)
        assertThrows(IllegalStateException::class.java) { draft.trackStudioSources(chosen, root, File("private"), emptyList()) }
        val saved = Json.encodeToString(MeshRecord.serializer(), staged)
        assertFalse(saved.contains("scene.png") || saved.contains(request.prompt))
        val restored = Json.decodeFromString(MeshRecord.serializer(), saved)
        assertEquals(staged.copy(tripoSources = emptyList()).tripoBody(listOf("a", "b")), restored.tripoBody(listOf("a", "b")))
        val room = ChatRoomV2(id = 7, title = "Source", createdAt = 87L)
        fun verify(chat: ChatRoomV2?, live: StudioJob = current) = runBlocking {
            restored.checkStudioSources({ listOf(live) }) { chat }
        }
        verify(room)
        val invalidRooms = listOf(
            null,
            room.copy(id = 8),
            room.copy(createdAt = 88L),
            room.copy(isTemporary = true),
            room.copy(privacyModeLocked = true),
            room.copy(privacyModeEnabled = true)
        )
        for (changed in invalidRooms) {
            assertThrows(IllegalStateException::class.java) { verify(changed) }
        }
        assertThrows(IllegalStateException::class.java) { verify(room, current.copy(images = emptyList())) }
        assertThrows(IllegalStateException::class.java) { verify(room, current.copy(stage = StudioStage.STOPPED)) }
        val home = current.copy(roomId = 0, roomCreated = 0L, images = listOf(image.copy(roomId = 0)))
        val local = draft.trackStudioSources(chosen, root, File("private"), listOf(home))
        runBlocking { local.checkStudioSources({ listOf(home) }) { error("Home has no source room") } }
    }

    @Test
    fun everyEngineChecksSavedPhotosUntilSubmissionButNeverReuploadsAcceptedJobs() {
        val root = File("image-studio/library")
        val privateRoot = File("cache/studio-private")
        val image = images.first().copy(path = File(root, "origin/scene.png").path)
        val current = job.copy(images = listOf(image))
        val room = ChatRoomV2(id = 7, title = "Source", createdAt = 87L)
        val gateway = MeshEngine("pc", "paired", "Gateway", false, listOf("generate"))
        val router = MeshEngine("router", "profile", "Cloud", true, listOf("generate"), imagePrice = "1.00")
        for (target in listOf(gateway, router, engine)) {
            val draft = MeshRecord(title = "Object", roomId = 9, roomCreated = 99, engine = target, operation = "generate", refs = 1)
            fun stage(path: String) = draft.trackStudioSources(listOf(MeshInput(path)), root, privateRoot, listOf(current))
            assertThrows(IllegalStateException::class.java) { stage(File(privateRoot, "other/secret.png").path) }
            assertTrue(stage("device/photo.png").tripoSources.isEmpty())
            val saved = Json.encodeToString(MeshRecord.serializer(), stage(image.path))
            val row = Json.decodeFromString(MeshRecord.serializer(), saved)
            assertEquals(1, row.tripoSources.size)
            if (!target.tripo) assertEquals(draft.payload(listOf("photo")), row.payload(listOf("photo")))
            var photos = listOf(current)
            fun checkSource(chat: ChatRoomV2?, deleteDuringLookup: Boolean = false) = runBlocking {
                row.checkStudioSources({ photos }) {
                    assertEquals(room.id, it)
                    if (deleteDuringLookup) photos = emptyList()
                    chat
                }
            }
            checkSource(room)
            assertThrows(IllegalStateException::class.java) { checkSource(null) }
            assertThrows(IllegalStateException::class.java) { checkSource(room.copy(isTemporary = true)) }
            assertThrows(IllegalStateException::class.java) { checkSource(room.copy(privacyModeEnabled = true)) }
            assertThrows(IllegalStateException::class.java) { checkSource(room, deleteDuringLookup = true) }
            val accepted = row.copy(phase = "running", remote = if (target.cloud) "accepted" else row.id)
            runBlocking {
                accepted.checkStudioSources({ error("No second upload") }) { error("Polling needs only the destination") }
            }
            if (!target.tripo) {
                val sending = row.copy(phase = "sending", remote = if (target.cloud) "" else row.id)
                row.confirmPhotoUpload(sending, listOf(current))
                assertThrows(IllegalStateException::class.java) { row.confirmPhotoUpload(sending, emptyList()) }
                assertThrows(IllegalStateException::class.java) { row.confirmPhotoUpload(sending.copy(phase = "paused"), listOf(current)) }
                assertThrows(IllegalStateException::class.java) { row.confirmPhotoUpload(sending.copy(tripoSources = emptyList()), listOf(current)) }
            }
        }
    }

    @Test
    fun anySubsetWithFrontSurvivesSerializationAndKeepsTokensPaired() {
        val optional = listOf("Back", "Left", "Right")
        for (mask in 1..7) {
            val labels = listOf("Front") + optional.filterIndexed { index, _ -> (mask and (1 shl index)) != 0 }
            val selected = images.reversed().take(labels.size)
            var form = requireNotNull(tripoDraft(selected, images))
            labels.forEachIndexed { i, label -> form = form.assignView(i, label) }
            assertEquals(selected.map { it.path }, form.photos.map { it.path })
            val row = form.copy(photoName = "Private name").proposal(engine, 9)
            val encoded = Json.encodeToString(MeshRecord.serializer(), row)
            val restored = Json.decodeFromString(MeshRecord.serializer(), encoded)
            assertEquals(labels, restored.tripoViews)
            assertEquals(9, restored.afterTurn)
            val body = restored.tripoBody(labels.indices.map { "token_$it" })
            assertFalse("prompt" in body)
            assertFalse(body.toString().contains("Private name"))
            assertFalse(encoded.contains(request.prompt) || encoded.contains(".png"))
            labels.forEachIndexed { i, label ->
                val view = body.arr("inputs")[i].jsonObject
                assertEquals(1, view.size)
                assertEquals("token_$i", view.str(label.lowercase()))
            }
        }
    }

    @Test
    fun changingViewsSwapsOccupiedSlotsAndRejectsCorruptRecords() {
        val form = requireNotNull(tripoDraft(images.take(4), images)).assignView(1, "Right")
        assertEquals(listOf("Front", "Right", "Left", "Back"), form.viewOrder)
        assertEquals(form, form.assignView(0, "Right"))
        assertEquals(form, form.assignView(1, "Front"))
        assertEquals(listOf("Front", "Left", "Back"), form.removePhoto(0).proposal(engine, 1).tripoViews)
        assertEquals(listOf("Front", "Right", "Back"), form.removePhoto(2).proposal(engine, 1).tripoViews)
        val two = requireNotNull(tripoDraft(images.take(2), images)).proposal(engine, 1)
        val tokens = listOf("a", "b")
        val legacy = two.copy(tripoViews = emptyList()).tripoBody(tokens)
        assertEquals("b", legacy.arr("inputs")[1].jsonObject.str("back"))
        for (invalid in listOf(listOf("Back", "Left"), listOf("Front", "Front"), listOf("Front"), listOf("Front", "Top"))) {
            assertThrows(IllegalArgumentException::class.java) { two.copy(tripoViews = invalid).tripoBody(tokens) }
        }
    }

    @Test
    fun favouriteCannotRewriteAnApprovedPromptOrUnrelatedMetadata() {
        val prompt = "brushed bronze ".repeat(60).trim()
        val queued = MeshRecord(title = prompt, engine = engine, operation = "generate", collection = "Props")
        val saved = queued.editDetails(favourite = true)
        assertEquals(queued.copy(favourite = true), saved)
        assertEquals(prompt, saved.editDetails(name = "changed").tripoBody(emptyList()).str("prompt"))
        val done = saved.copy(phase = "done")
        assertEquals("New title", done.editDetails(name = " New title ").title)
        assertEquals(prompt, done.editDetails(group = "Objects").title)
    }

    @Test
    fun reopeningAStudioOnlyChatNeverOffersTheEmptyDraftPrivacySwitch() {
        val empty = studioTimeline(emptyList(), emptyList())
        assertTrue(empty.allowsDraftPrivacy(0, false, false))
        assertFalse(empty.allowsDraftPrivacy(job.roomId, false, true))
        assertFalse(empty.allowsDraftPrivacy(job.roomId, true, false))
        assertTrue(empty.allowsDraftPrivacy(job.roomId, true, true))
        val model = MeshRecord(title = "Result", roomId = job.roomId, roomCreated = job.roomCreated, engine = engine)
        assertFalse(studioTimeline(listOf(job), emptyList()).allowsDraftPrivacy(job.roomId, true, true))
        assertFalse(studioTimeline(emptyList(), listOf(model)).allowsDraftPrivacy(job.roomId, true, true))
        assertFalse(studioTimeline(emptyList(), listOf(model.copy(phase = "done"))).allowsDraftPrivacy(job.roomId, true, true))
    }

    @Test
    fun sourcePrecedesModelEvenWithoutTextMessagesAndAfterProgressUpdates() {
        val first = job.copy(id = "same", afterTurn = 0, created = 10)
        val second = job.copy(id = "second", afterTurn = 0, created = 12)
        val model = MeshRecord(id = "same", title = "Result", engine = engine, afterTurn = 0, created = 11)
        val next = model.copy(id = "next", afterTurn = 42, created = 15)
        val order = studioTimeline(listOf(second, first), listOf(next, model))
        assertEquals(listOf("image-same", "mesh-same", "image-second", "mesh-next"), order.map { it.key })
        assertEquals(listOf(0, 0, 0, 42), order.map { it.afterTurn })
        assertEquals("image-same", studioTimeline(listOf(first), listOf(model.copy(created = 10, phase = "done"))).first().key)
    }

    @Test
    fun paidCommandsKeepTheFullDescriptionUntilTheUserShortensIt() {
        val limit = "a".repeat(1024)
        for (command in listOf("/tripo", "/3d")) {
            val valid = MeshDraft(text = meshPrompt("$command $limit"))
            assertEquals(limit, valid.proposal(engine, 1).tripoBody(emptyList()).str("prompt"))
            for (input in listOf(limit + "b", "a".repeat(1023) + "🌍")) {
                val draft = MeshDraft(text = meshPrompt("$command $input"))
                assertEquals(input, draft.text)
                assertFalse(draft.canSubmit(engine))
                assertThrows(IllegalArgumentException::class.java) { draft.proposal(engine, 1) }
            }
        }
    }

    @Test
    fun explicitCommandIsReviewedWithoutCapturingSimilarNames() {
        assertTrue(reviewMeshInChat(" /TRIPO\tcoffee cup", false))
        assertTrue(reviewMeshInChat("/tripo", true))
        assertEquals("coffee cup", meshPrompt(" /TRIPO\tcoffee cup"))
        assertEquals("", meshPrompt("/tripo"))
        assertFalse(tripoCommand("/tripod"))
        assertFalse(tripoCommand("What does /tripo do?"))
    }
}
