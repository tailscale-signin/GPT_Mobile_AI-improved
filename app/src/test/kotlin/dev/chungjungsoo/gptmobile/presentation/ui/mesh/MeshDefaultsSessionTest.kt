package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.app.Application
import android.os.Looper
import androidx.lifecycle.viewModelScope
import dev.chungjungsoo.gptmobile.studio.StudioDefaults
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.tripoEngine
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
            tripoAccess = tripo
        )
    )

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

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
