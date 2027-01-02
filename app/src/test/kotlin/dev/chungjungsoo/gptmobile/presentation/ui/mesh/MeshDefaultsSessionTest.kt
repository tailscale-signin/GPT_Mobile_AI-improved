package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.app.Application
import android.os.Looper
import androidx.lifecycle.viewModelScope
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.studio.StudioDefaults
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioReceipt
import dev.chungjungsoo.gptmobile.studio.StudioRequest
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshInput
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.TripoSource
import dev.chungjungsoo.gptmobile.studio.mesh.tripoEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34, 36])
class MeshDefaultsSessionTest {
    private val defaults = StudioDefaults(
        mesh = MeshOptions(faces = 50000, texture = 2048, seed = 717, frames = 48, samples = 32),
        meshRoute = "OPENROUTER",
        meshProfileUid = "selected"
    )
    private val preferred = MeshEngine("selected", "account", "Cloud", true, listOf("generate"), "1.4", "1.3", pbr = true)
    private val alternate = preferred.copy(uid = "other")
    private val tripo = MutableStateFlow(false)
    private val probes = mutableListOf<Boolean>()
    private val jobs = mutableListOf<MeshRecord>()
    private val checks = mutableListOf<String>()
    private var offers = listOf(alternate, preferred)
    private val session = MeshSession(
        RuntimeEnvironment.getApplication(),
        MeshJobs(
            { error("No library access during review") },
            {},
            { cloud ->
                probes += cloud
                offers.map { it.copy(cloud = cloud) }
            },
            { job, _ -> jobs += job },
            {},
            {},
            tripoOffer = { tripoEngine("fixture") },
            tripoAccess = tripo,
            checkPhoto = { checks += it }
        )
    )

    private val room = ChatRoomV2(id = 7, title = "Studio", createdAt = 101)
    private val photoModel = StudioModel(StudioRoute.GATEWAY, "illustrator", "Studio", "selected", authority = "account")
    private val photo = StudioImage("b", 7, "final.png", StudioRequest(photoModel, "local only"), StudioReceipt("image", "pc"), 512, 512, 2000L, 1L, jobId = "job")
    private val source = TripoSource("job", "b", 7, 101L)

    @Test
    fun reconnectFromChatOnlyChecksTheOriginalPhotoAndKeepsItsViewer() {
        session.applyDefaults(defaults)
        session.bindLinkRoom(room.id, room.createdAt)
        val row = MeshRecord(
            title = "Image Studio model", roomId = room.id, roomCreated = room.createdAt,
            operation = "generate", refs = 1, imageShortcut = true, tripoSources = listOf(source),
            engine = preferred.copy(cloud = false), phase = "running", percent = 85, status = "Waiting to reconnect"
        ).let { it.copy(remote = it.id) }
        session.records.value = listOf(row)
        session.checkPhoto(row)
        idle()
        assertEquals(listOf(row.id), checks)
        assertTrue(jobs.isEmpty())
        assertTrue(probes.isEmpty())
        assertFalse(session.visible)
        assertEquals(row.id, session.inlineModel)
        val done = row.copy(phase = "done", file = "model.glb")
        session.records.value = listOf(done)
        repeat(2) { session.selectInChat(done, false) }
        assertNull(session.inlineModel)
        repeat(2) { session.selectInChat(done, true) }
        assertEquals(done.id, session.inlineModel)
        session.bindLinkRoom(room.id, room.createdAt + 1)
        session.selectInChat(done, true)
        assertNull(session.inlineModel)
        assertEquals(listOf(row.id), checks)
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun oneTapUsesTheImagePcOnceAndExpandsTheResultWithoutOpeningPaidReview() {
        offers = listOf(preferred.copy(idleSwitch = true, modelId = "trellis_2.safetensors"))
        session.applyDefaults(defaults)
        session.bindLinkRoom(room.id, room.createdAt)
        session.afterTurn = 12
        val accepted = mutableListOf<String>()
        fun start() = session.convertImage(photo, defaults.mesh, { source }, { room }, { accepted.add(it.id) }, { error(it) })
        start()
        idle()
        val row = jobs.single()
        assertEquals(listOf(false), probes)
        assertEquals(listOf(row.id), accepted)
        assertEquals(12, row.afterTurn)
        assertEquals(defaults.mesh, row.options)
        assertEquals(listOf(source), row.tripoSources)
        assertTrue(row.imageShortcut)
        assertFalse(session.visible)
        assertEquals(row.id, session.inlineModel)
        session.records.value = listOf(row)
        start()
        idle()
        assertEquals(1, jobs.size)
        assertEquals(row.id, session.detail)
        session.dismiss()
        val done = row.copy(file = "model.glb", phase = "done")
        session.records.value = listOf(done)
        session.previewInChat(done)
        assertNull(session.inlineModel)
        session.previewInChat(done)
        assertEquals(done.id, session.inlineModel)
        assertTrue(session.canExport(done))
        session.bindLinkRoom(room.id, room.createdAt + 1)
        assertFalse(session.canExport(done))
        assertNull(session.inlineModel)
    }

    @Test
    fun cancellingConnectionOrLeavingRoomNeverStartsAnUpload() {
        val pending = CompletableDeferred<List<MeshEngine>>()
        val contacted = mutableListOf<String?>()
        val localSession = MeshSession(
            RuntimeEnvironment.getApplication(),
            MeshJobs(
                { error("Unexpected disk access") },
                {},
                { error("Must not contact unrelated Gateways") },
                { row, _ -> jobs += row },
                {},
                {},
                discoverForImage = { uid ->
                    contacted += uid
                    pending.await()
                }
            )
        )
        try {
            localSession.applyDefaults(defaults)
            localSession.bindLinkRoom(7, 101)
            fun start() = localSession.convertImage(photo, defaults.mesh, { source }, { room }, { error("Unexpected job") }, { error(it) })
            start()
            idle()
            assertTrue(localSession.connectingImage)
            localSession.cancelImageConnection()
            assertFalse(localSession.busy)
            assertNull(localSession.preparingImage)
            start()
            idle()
            localSession.bindLinkRoom(7, 999)
            pending.complete(listOf(preferred.copy(cloud = false, idleSwitch = true)))
            idle()
            assertEquals(listOf("selected", "selected"), contacted)
            assertFalse(localSession.busy)
            assertNull(localSession.preparingImage)
            assertTrue(jobs.isEmpty())
        } finally {
            localSession.viewModelScope.cancel()
        }
    }

    @Test
    fun reviewedLocalSelectionStillReplacesTheTappedPhoto() {
        val first = preferred.copy(cloud = false, idleSwitch = true, modelId = "one.safetensors")
        val second = first.copy(modelId = "two.safetensors")
        offers = listOf(first, second)
        session.applyDefaults(defaults)
        session.bindLinkRoom(7, 101)
        session.convertImage(photo, defaults.mesh, { source }, { room }, { error("Ambiguous auto selection") }, { error(it) })
        idle()
        assertTrue(session.visible)
        assertNull(session.engine)
        assertTrue(jobs.isEmpty())
        session.chooseEngine(second)
        session.submit({ room }) { row, _ -> session.returnToChat(row) }
        idle()
        val row = jobs.single()
        assertTrue(row.imageShortcut)
        assertEquals(listOf(source), row.tripoSources)
        assertEquals(second, row.engine)
        assertEquals(row.id, session.inlineModel)
        assertFalse(session.visible)
    }

    @Test
    fun changedRoomAndDisabledStudioCannotSubmitImageShortcut() {
        offers = listOf(preferred.copy(idleSwitch = true, modelId = "trellis_2.safetensors"))
        session.applyDefaults(defaults)
        session.bindLinkRoom(7, 101)
        val failures = mutableListOf<String>()
        fun start() = session.convertImage(photo, defaults.mesh, { source }, { room.copy(createdAt = 999) }, { error("Wrong room") }, { failures.add(it) })
        start()
        idle()
        assertEquals(1, failures.size)
        session.applyDefaults(defaults.copy(meshEnabled = false))
        start()
        idle()
        assertEquals(listOf(false), probes)
        assertTrue(jobs.isEmpty())
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun savedModelAndDraftOverrideUseBothIdentifiersAcrossReorderingAndRefresh() {
        val second = preferred.copy(modelId = "example/sculpt", modelName = "Sculpt", textPrice = "0.8")
        val otherAccount = second.copy(uid = alternate.uid)
        offers = listOf(otherAccount, preferred, second)
        session.applyDefaults(defaults.copy(meshModelId = second.modelId))
        session.review(MeshDraft("Clay bust"), MeshReview.STUDIO)
        idle()
        assertEquals(second, session.engine)
        session.chooseEngine(preferred)
        session.show()
        val newPrice = preferred.copy(textPrice = "1.9")
        offers = listOf(second, otherAccount, newPrice)
        session.openCreation()
        idle()
        assertEquals(newPrice, session.engine)
        assertTrue(jobs.isEmpty())
        offers = listOf(second)
        session.discover(true)
        idle()
        assertNull(session.engine)
        assertTrue(session.error.orEmpty().contains("unavailable"))
        assertTrue(jobs.isEmpty())
        session.chooseEngine(second)
        session.submit(null) { _, _ -> }
        idle()
        assertEquals(second, jobs.single().engine)
        assertEquals("Clay bust", jobs.single().title)
    }

    @Test
    fun oldProfilePinNeverSilentlySwitchesToAnotherModelOnTheSameAccount() {
        val second = preferred.copy(modelId = "example/sculpt", modelName = "Sculpt")
        offers = listOf(second, preferred)
        session.applyDefaults(defaults)
        session.review(MeshDraft("Stone bowl"), MeshReview.STUDIO)
        idle()
        assertEquals(preferred, session.engine)
        session.dismiss()
        offers = listOf(second)
        session.review(MeshDraft("Stone bowl"), MeshReview.STUDIO)
        idle()
        assertNull(session.engine)
        assertTrue(session.error.orEmpty().contains("unavailable"))
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun disablingImagesDoesNotBlockAnAlreadyAcceptedModelDownload() {
        val held = MeshRecord(title = "Saved reference", phase = "unsent", imageShortcut = true, engine = preferred.copy(cloud = false))
        session.applyDefaults(defaults.copy(imageEnabled = false))
        assertFalse(session.canResume(held))
        assertTrue(session.canResume(held.copy(phase = "paused", remote = held.id)))
        session.applyDefaults(defaults)
        assertTrue(session.canResume(held))
        assertTrue(probes.isEmpty())
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun disabledPluginCanOnlyResumeTrackingAnExistingRemoteJob() {
        val draft = MeshRecord(title = "bird", phase = "unsent", engine = preferred)
        session.applyDefaults(defaults)
        assertTrue(session.canResume(draft))
        session.applyDefaults(defaults.copy(meshEnabled = false))
        assertFalse(session.canResume(draft))
        assertTrue(session.canResume(draft.copy(phase = "paused", remote = "already-accepted")))
    }

    @After
    fun release() = session.viewModelScope.cancel()

    @Test
    fun imageTransferUsesPinnedProfileAndOneJobEditsNeverOverwriteDefaults() {
        session.applyDefaults(defaults)
        session.showReference("photo.png")
        idle()
        assertEquals(listOf(true), probes)
        assertEquals(preferred, session.engine)
        val first = requireNotNull(session.draft)
        assertEquals(defaults.mesh, first.options)
        assertEquals("photo.png", first.photos.single().path)
        assertTrue(jobs.isEmpty())
        val once = first.options.copy(faces = 10000)
        session.draft = first.copy(options = once)
        session.submit(null) { _, _ -> }
        idle()
        assertEquals(once, jobs.single().options)
        session.dismiss()
        session.review(MeshDraft("new model"), MeshReview.STUDIO)
        idle()
        assertEquals(defaults.mesh, session.draft?.options)
        assertEquals(1, jobs.size)
    }

    @Test
    fun unavailableProfileRequiresExplicitChoiceAndUnsupportedFaceCountRequiresReview() {
        val narrow = alternate.copy(minFaces = 10000, maxFaces = 20000)
        offers = listOf(narrow)
        session.applyDefaults(defaults)
        session.review(MeshDraft("toy boat"), MeshReview.STUDIO)
        idle()
        assertNull(session.engine)
        assertTrue(session.error.orEmpty().contains("unavailable"))
        session.chooseEngine(narrow)
        val draft = requireNotNull(session.draft)
        assertEquals(50000, draft.options.faces)
        assertFalse(draft.canSubmit(narrow))
        assertTrue(session.error.orEmpty().contains("50000"))
        val changed = draft.copy(options = draft.options.copy(faces = 20000))
        session.draft = changed
        assertNull(session.error)
        assertTrue(changed.canSubmit(narrow))
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun switchingFromGatewayCannotOverrideTheSavedCloudAccount() {
        session.applyDefaults(defaults)
        offers = listOf(alternate.copy(uid = "pc"))
        session.review(MeshDraft("boat"), MeshReview.GATEWAY)
        assertTrue(session.consumeGatewayCheck())
        session.discover(false)
        idle()
        assertEquals("pc", session.engine?.uid)
        offers = listOf(alternate, preferred)
        session.toggleCloud()
        idle()
        assertEquals(preferred, session.engine)
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun missingOneJobProfileNeverFallsBackAndReopeningUsesTheSavedAccount() {
        session.applyDefaults(defaults)
        session.review(MeshDraft("boat"), MeshReview.STUDIO)
        idle()
        session.chooseEngine(alternate)
        assertEquals(alternate, session.engine)
        offers = listOf(preferred)
        repeat(2) {
            session.toggleCloud()
            assertFalse(session.cloudEnabled)
            session.toggleCloud()
            idle()
            assertNull(session.engine)
            assertTrue(session.error.orEmpty().contains("unavailable"))
        }
        assertTrue(jobs.isEmpty())
        session.dismiss()
        session.review(MeshDraft("new boat"), MeshReview.STUDIO)
        idle()
        assertEquals(preferred, session.engine)
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun libraryDetourRechecksOnlyTheChosenAccountAndNeverSubstitutesAnother() {
        session.applyDefaults(defaults)
        session.review(MeshDraft("boat"), MeshReview.STUDIO)
        idle()
        session.chooseEngine(alternate)
        val draft = session.draft
        session.show()
        assertNull(session.engine)
        assertFalse(session.cloudEnabled)
        offers = listOf(preferred, alternate.copy(name = "Updated account"))
        session.openCreation()
        idle()
        assertEquals(draft, session.draft)
        assertEquals(offers.last(), session.engine)
        session.show()
        offers = listOf(preferred)
        session.openCreation()
        idle()
        assertNull(session.engine)
        assertTrue(session.error.orEmpty().contains("unavailable"))
        assertTrue(jobs.isEmpty())
        session.dismiss()
        session.show()
        session.openCreation()
        idle()
        assertEquals(preferred, session.engine)
        assertEquals("", session.draft?.text)
    }

    @Test
    fun libraryRestoresParkedAnglesAndPromptWithoutReusingTheReviewedOffer() {
        val photos = listOf("front", "back", "left", "right").map { MeshInput(path = "$it.png") }
        val model = MeshDraft("Wooden sailboat", photos, photoName = "Local label")
        val original = alternate.copy(multi = true)
        offers = listOf(preferred, original)
        session.applyDefaults(defaults)
        session.review(model, MeshReview.OPENROUTER)
        idle()
        session.chooseEngine(original)
        val draft = requireNotNull(session.draft)
        assertTrue(draft.canSubmit(original))
        session.draft = draft.switchSource(MeshSource.IMAGE)
        session.page = MeshPage.REVIEW
        session.show()
        assertNull(session.engine)
        val refreshed = alternate.copy(imagePrice = "2.5", multi = false)
        offers = listOf(preferred, refreshed)
        session.openCreation()
        idle()
        assertEquals(MeshPage.SOURCE, session.page)
        assertEquals(listOf(true, true), probes)
        assertEquals(refreshed, session.engine)
        val restored = requireNotNull(session.draft)
        assertEquals(MeshSource.IMAGE, restored.mode)
        assertEquals(listOf(photos.first()), restored.photos)
        assertEquals("Local label", restored.displayName)
        val text = restored.switchSource(MeshSource.TEXT)
        assertEquals(model.text, text.text)
        assertTrue(text.photos.isEmpty())
        val multi = text.switchSource(MeshSource.MULTI)
        assertEquals(photos, multi.photos)
        assertEquals(draft.viewOrder, multi.viewOrder)
        assertFalse(multi.canSubmit(requireNotNull(session.engine)))
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun returningToCreationKeepsGatewayAndCloudChoicesSeparateFromModelTools() {
        session.applyDefaults(defaults)
        session.review(MeshDraft("boat"), MeshReview.STUDIO)
        idle()
        session.chooseEngine(alternate)
        session.clearRemote()
        session.discover(false)
        idle()
        val pc = alternate.copy(cloud = false)
        session.chooseEngine(pc)
        session.show()
        session.show(MeshDraft(operation = "render"))
        session.discover(false)
        idle()
        session.chooseEngine(preferred.copy(cloud = false))
        session.openCreation()
        idle()
        assertFalse(session.cloudEnabled)
        assertTrue(session.consumeGatewayCheck())
        assertFalse(session.consumeGatewayCheck())
        session.discover(false)
        idle()
        assertEquals(pc, session.engine)
        session.toggleCloud()
        idle()
        assertEquals(alternate, session.engine)
        assertEquals(listOf(true, false, false, false, true), probes)
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun disabledTripoAndClearedConnectionsNeverRevertToThePaidDefault() {
        session.applyDefaults(defaults)
        tripo.value = true
        idle()
        session.review(MeshDraft("boat"), MeshReview.TRIPO)
        idle()
        session.show()
        session.openCreation()
        idle()
        assertTrue(session.tripoSelected)
        session.show()
        tripo.value = false
        idle()
        session.openCreation()
        idle()
        assertFalse(session.cloudEnabled)
        assertNull(session.engine)
        assertTrue(session.error.orEmpty().contains("Tripo"))
        session.show()
        session.openCreation()
        idle()
        assertFalse(session.consumeGatewayCheck())
        assertTrue(probes.isEmpty())
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun disablingStudioWhileInTheLibraryDropsTheSuspendedDraft() {
        session.applyDefaults(defaults)
        session.review(MeshDraft("boat"), MeshReview.STUDIO)
        idle()
        session.chooseEngine(alternate)
        session.show()
        session.applyDefaults(defaults.copy(meshEnabled = false))
        session.applyDefaults(defaults)
        session.openCreation()
        idle()
        assertEquals("", session.draft?.text)
        assertEquals(preferred, session.engine)
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun refreshingGatewayDoesNotSelectAnotherPcWhenTheChosenOneDisappears() {
        session.applyDefaults(defaults.copy(meshRoute = "GATEWAY"))
        session.showReference("camera.png")
        assertTrue(session.consumeGatewayCheck())
        session.discover(false)
        idle()
        val local = alternate.copy(cloud = false)
        session.chooseEngine(local)
        assertEquals(local, session.engine)
        offers = listOf(preferred)
        session.discover(false)
        idle()
        assertNull(session.engine)
        assertTrue(session.error.orEmpty().contains("unavailable"))
        session.chooseEngine(session.engines.single())
        assertEquals(preferred.copy(cloud = false), session.engine)
        assertNull(session.error)
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun chooseBeforeSendingWaitsForAnExplicitChoiceWhenMultiplePaidProfilesExist() {
        session.applyDefaults(defaults.copy(meshProfileUid = null))
        session.showReference("camera.png")
        idle()
        assertNull(session.engine)
        assertEquals(listOf(alternate, preferred), session.engines)
        session.chooseEngine(preferred)
        assertEquals(preferred, session.engine)
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun explicitGatewayAndDisabledTripoNeverFallbackOrSubmit() {
        session.applyDefaults(defaults)
        session.review(MeshDraft("boat"), MeshReview.GATEWAY)
        assertTrue(session.consumeGatewayCheck())
        assertFalse(session.consumeGatewayCheck())
        assertFalse(session.cloudEnabled)
        session.dismiss()
        val paid = defaults.copy(meshRoute = "TRIPO", meshProfileUid = null)
        session.applyDefaults(paid)
        session.review(MeshDraft("boat"), MeshReview.STUDIO)
        assertNull(session.engine)
        assertTrue(session.error.orEmpty().contains("Tripo"))
        session.dismiss()
        tripo.value = true
        idle()
        session.review(MeshDraft("boat"), MeshReview.STUDIO)
        idle()
        assertTrue(session.tripoSelected)
        assertEquals(tripoEngine("fixture"), session.engine)
        tripo.value = false
        idle()
        assertNull(session.engine)
        assertFalse(session.tripoSelected)
        session.applyDefaults(paid.copy(meshEnabled = false))
        session.showReference("photo.png")
        session.review(MeshDraft("another"), MeshReview.OPENROUTER)
        assertNull(session.draft)
        assertTrue(probes.isEmpty())
        assertTrue(jobs.isEmpty())
    }
}
