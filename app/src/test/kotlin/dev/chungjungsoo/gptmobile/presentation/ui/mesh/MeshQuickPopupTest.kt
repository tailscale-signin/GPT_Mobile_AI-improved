package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import dev.chungjungsoo.gptmobile.presentation.ui.chat.AdaptiveComposerLayout
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ComposerOverlayAnchor
import dev.chungjungsoo.gptmobile.presentation.ui.chat.MeshComposerControl
import dev.chungjungsoo.gptmobile.presentation.ui.chat.trackComposerAnchor
import dev.chungjungsoo.gptmobile.studio.mesh.MeshCloudBlocked
import dev.chungjungsoo.gptmobile.studio.mesh.MeshCloudRestriction
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshInput
import dev.chungjungsoo.gptmobile.studio.mesh.MeshLibrary
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.tripoEngine
import java.io.File
import java.util.UUID
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MeshQuickPopupTest {
    @get:Rule val compose = createComposeRule()
    private val probes = mutableListOf<Boolean>()
    private var paused = 0
    private var jobs = 0
    private var submitted: List<MeshInput>? = null
    private var routerOffers: List<MeshEngine>? = null
    private var submittedModel: String? = null
    private var tripoRevision: String? = null
    private var tripoReads = 0
    private var resumeError: String? = null
    private lateinit var session: MeshSession
    private lateinit var root: File

    private val tripoEnabled = kotlinx.coroutines.flow.MutableStateFlow(true)

    private fun mount(privateChat: Boolean = false, blocked: Boolean = false, compact: Boolean = false, onConcept: ((String) -> Unit)? = null, constrainedComposer: Boolean = false) {
        val app = ApplicationProvider.getApplicationContext<Context>()
        root = File(app.cacheDir, "quick-" + UUID.randomUUID())
        val library = MeshLibrary(root)
        val boundary = MeshJobs(
            { library },
            library::load,
            { cloud ->
                probes.add(cloud)
                if (blocked && cloud) throw MeshCloudBlocked(setOf(MeshCloudRestriction.ZERO_RETENTION))
                routerOffers?.takeIf { cloud }
                    ?: listOf(MeshEngine("profile", "example.invalid", "Example", cloud, listOf("generate"), "1.4", "1.3", pbr = true))
            },
            { row, inputs ->
                submittedModel = row.engine?.modelId
                submitted = inputs
                jobs++
            },
            {},
            { resumeError?.let { error(it) } },
            {
                tripoReads++
                tripoRevision?.let(::tripoEngine)
            },
            { key ->
                tripoRevision = key?.let { "fixture" }
                tripoRevision?.let(::tripoEngine)
            },
            tripoAccess = tripoEnabled
        )
        session = MeshSession(app, boundary)
        compose.runOnUiThread { session.bind(privateChat) }
        compose.setContent {
            val anchor = remember { ComposerOverlayAnchor() }
            val density = LocalDensity.current
            val text = if (compact) 2f else 1f
            CompositionLocalProvider(LocalDensity provides Density(density.density, text)) {
                MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF8EE8DD), surface = Color(0xFF040A0E))) {
                    Box(Modifier.fillMaxSize(), contentAlignment = if (compact) Alignment.TopCenter else Alignment.BottomCenter) {
                        val prompt = "A brass camera"
                        val cube: @Composable () -> Unit = {
                            MeshComposerControl(anchor, session, 0, { paused++ }) { target ->
                                session.review(MeshDraft(prompt, composer = true), target)
                            }
                        }
                        Box(
                            Modifier.padding(16.dp).fillMaxWidth().height(if (constrainedComposer) 56.dp else 64.dp).trackComposerAnchor(anchor),
                            contentAlignment = Alignment.CenterEnd
                        ) {
                            if (constrainedComposer) {
                                AdaptiveComposerLayout(
                                    progress = 1f,
                                    text = prompt,
                                    textStyle = MaterialTheme.typography.bodyLarge,
                                    maxHeight = 180.dp,
                                    attachmentsEnabled = true,
                                    extraTrailingWidth = with(LocalDensity.current) { 44.dp.roundToPx() },
                                    editor = { Text(prompt, style = MaterialTheme.typography.bodyLarge) },
                                    actions = { Box(Modifier.fillMaxWidth().height(56.dp), contentAlignment = Alignment.CenterEnd) { cube() } }
                                )
                            } else {
                                cube()
                            }
                        }
                        MeshStudio(session, onConcept = onConcept)
                    }
                }
            }
        }
        if (!constrainedComposer) open()
    }

    private fun open() {
        compose.onNodeWithTag("mesh.open").performClick()
        compose.onNodeWithTag("mesh.quick.panel").assertIsDisplayed()
    }

    private fun tap(key: String) = compose.onNodeWithTag("mesh.quick.$key").performScrollTo().performClick()

    @After
    fun release() {
        if (::session.isInitialized) {
            compose.runOnUiThread {
                session.dismiss()
                session.viewModelScope.cancel()
            }
        }
        if (::root.isInitialized) root.deleteRecursively()
    }

    @Test fun doneAndOutsideKeepOptionsWithoutContactingAnEngine() {
        mount()
        tap("faces.50000")
        tap("texture.2048")
        tap("pbr")
        compose.onNodeWithTag("mesh.quick.done").performClick()
        compose.onNodeWithTag("mesh.quick.panel").assertDoesNotExist()
        open()
        compose.onNodeWithTag("mesh.quick.faces.50000").assertIsSelected()
        compose.onNodeWithTag("mesh.quick.texture.2048").assertIsSelected()
        compose.onNodeWithTag("mesh.quick.pbr").assertIsOff()
        // The full-window scrim extends under the card. Tap in the exposed area above it.
        compose.onNodeWithTag("mesh.quick.outside").performTouchInput { click(Offset(center.x, height / 8f)) }
        compose.onNodeWithTag("mesh.quick.panel").assertDoesNotExist()
        open()
        tap("review")
        compose.onNodeWithTag("mesh.studio").assertIsDisplayed()
        val draft = requireNotNull(session.draft)
        assertEquals("A brass camera", draft.text)
        assertEquals(50000, draft.options.faces)
        assertEquals(2048, draft.options.texture)
        assertFalse(draft.options.pbr)
        assertEquals(3, paused)
        assertTrue(probes.isEmpty())
        assertEquals(0, jobs)
    }

    @Test fun createTabAndLibraryRoundTripRetainOnlyDraftData() {
        mount()
        tap("faces.50000")
        tap("cloud")
        val reviewed = requireNotNull(session.draft)
        val initialOffer = requireNotNull(session.engine)
        compose.onNodeWithText("Create").performClick()
        compose.runOnIdle {
            assertEquals(reviewed, session.draft)
            assertEquals(listOf(true), probes)
        }
        compose.onNodeWithText("Library").performClick()
        compose.runOnIdle {
            assertNull(session.draft)
            assertFalse(session.cloudEnabled)
            assertNull(session.engine)
        }
        compose.onNodeWithText("Create").performClick()
        compose.runOnIdle {
            assertEquals(reviewed, session.draft)
            // Restore the route, but discover a fresh offer before any paid confirmation.
            assertEquals(listOf(true, true), probes)
            val refreshed = requireNotNull(session.engine)
            assertEquals(initialOffer.uid, refreshed.uid)
            assertTrue(initialOffer !== refreshed)
        }
        compose.onNodeWithTag("mesh.submit").assertDoesNotExist()
        compose.onNodeWithTag("mesh.close").performClick()
        compose.runOnIdle { session.show() }
        compose.onNodeWithText("Create").performClick()
        compose.runOnIdle {
            assertEquals("", session.draft?.text)
            assertFalse(session.cloudEnabled)
            assertNull(session.engine)
        }
        assertEquals(listOf(true, true), probes)
        assertEquals(0, jobs)
    }

    @Test fun focusedComposerWithKeyboardSizedSpaceKeepsCubeTouchable() {
        mount(compact = true, constrainedComposer = true)
        compose.onNodeWithTag("mesh.open").assertIsDisplayed().assertHeightIsAtLeast(44.dp).performTouchInput { click() }
        compose.onNodeWithTag("mesh.quick.panel").assertIsDisplayed()
        tap("review")
        compose.onNodeWithTag("mesh.studio").assertIsDisplayed()
        assertEquals("A brass camera", session.draft?.text)
        assertTrue(probes.isEmpty())
        assertEquals(0, jobs)
    }

    @Test fun blockedCloudKeepsSettingsAndAllowsGatewayReview() {
        mount(blocked = true, compact = true)
        tap("faces.3000")
        tap("cloud")
        compose.onNodeWithTag("mesh.privacy").assertExists()
        assertFalse(session.cloudEnabled)
        assertEquals(3000, session.draft?.options?.faces)
        compose.onNodeWithTag("mesh.gateway").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf(true, false), probes)
        assertEquals(false, session.engine?.cloud)
        assertEquals(0, jobs)
    }

    @Test fun gatewayProbeIsOneShotAndNeverPosts() {
        mount()
        tap("gateway")
        compose.onNodeWithTag("mesh.studio").assertIsDisplayed()
        assertEquals(listOf(false), probes)
        assertFalse(session.consumeGatewayCheck())
        assertFalse(session.cloudEnabled)
        assertEquals(0, jobs)
    }

    @Test
    @Config(sdk = [34, 36])
    fun choosingAnotherModelOnOneProfileUpdatesReviewWithoutDispatching() {
        val first = MeshEngine("account", "example.invalid", "Studio", true, listOf("generate"), "1.4", "1.3", pbr = true)
        val second = first.copy(modelName = "Sculpt", modelId = "example/sculpt", textPrice = "0.80", supportsFaces = false, pbr = false)
        routerOffers = listOf(first, second)
        mount()
        tap("cloud")
        compose.onNodeWithTag("mesh.submit").assertDoesNotExist()
        compose.onNodeWithTag("mesh.models").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.model.1").performClick()
        compose.onNodeWithText(second.modelId).assertExists()
        compose.onNodeWithText("Target faces").assertDoesNotExist()
        compose.onNodeWithText("PBR materials").assertDoesNotExist()
        compose.onNodeWithText("Estimated base USD 0.80", substring = true).assertExists()
        compose.runOnIdle {
            assertEquals(0, jobs)
            routerOffers = listOf(second, first)
        }
        compose.onNodeWithTag("mesh.models.refresh").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.submit").performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, jobs)
            assertEquals(second.modelId, submittedModel)
        }
    }

    @Test fun cloudReviewStillNeedsASeparatePaidConfirmation() {
        mount()
        tap("cloud")
        compose.onNodeWithTag("mesh.submit").assertExists()
        assertEquals(listOf(true), probes)
        assertTrue(session.cloudEnabled)
        assertEquals(0, jobs)
        compose.runOnIdle { session.dismiss() }
        open()
        tap("review")
        compose.onNodeWithTag("mesh.submit").assertDoesNotExist()
        assertFalse(session.cloudEnabled)
        assertEquals(listOf(true), probes)
    }

    @Test fun resumeFailureBelongsOnlyToThePausedModelAndClearsOnRetry() {
        mount(constrainedComposer = true)
        compose.waitUntil { session.tripoAvailable }
        val paused = MeshRecord(title = "Cup", engine = tripoEngine("fixture"), roomId = 1, phase = "paused", remote = "job")
        val other = paused.copy(id = "another", phase = "done", file = "model.glb")
        compose.runOnIdle {
            resumeError = "3D · Profile changed"
            session.resume(paused)
        }
        compose.runOnIdle {
            assertEquals("Profile changed", session.errorFor(paused))
            assertNull(session.errorFor(other))
            resumeError = null
            session.resume(paused)
        }
        compose.runOnIdle { assertNull(session.errorFor(paused)) }
        assertEquals(0, jobs)
    }

    @Test fun turningOffTripoWithdrawsAnOpenOfferAndKeepsOtherRoutes() {
        tripoRevision = "fixture"
        mount()
        tap("tripo")
        compose.onNodeWithTag("mesh.submit").assertIsEnabled()
        compose.runOnIdle { tripoEnabled.value = false }
        compose.waitForIdle()
        compose.onNodeWithTag("mesh.tripo").assertDoesNotExist()
        compose.onNodeWithTag("mesh.submit").assertDoesNotExist()
        compose.onNodeWithTag("mesh.cloud").assertExists()
        compose.onNodeWithTag("mesh.gateway").assertExists()
        compose.runOnIdle {
            assertNull(session.engine)
            assertFalse(session.tripoSelected)
            session.toggleTripo()
            session.dismiss()
        }
        open()
        compose.onNodeWithTag("mesh.quick.tripo").assertDoesNotExist()
        assertEquals(1, tripoReads)
        assertEquals(0, jobs)
    }

    @Test fun directTripoProfileNeverUsesTheChatKeyOrSubmitsDuringSetup() {
        mount(compact = true)
        tap("faces.50000")
        tap("tripo")
        compose.onNodeWithTag("mesh.tripo.key").performScrollTo().performTextReplacement("tsk_" + "fixture".repeat(4))
        compose.onNodeWithTag("mesh.submit").assertDoesNotExist()
        compose.onNodeWithTag("mesh.tripo.save").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.tripo.terms").assertExists()
        compose.onNodeWithText("Send to Tripo · Paid").assertExists()
        assertTrue(session.engine?.tripo == true)
        assertEquals("A brass camera", session.draft?.text)
        assertEquals(50000, session.draft?.options?.faces)
        assertTrue(probes.isEmpty())
        assertEquals(0, jobs)
        compose.runOnIdle { session.dismiss() }
        open()
        tap("review")
        assertFalse(session.cloudEnabled)
        compose.onNodeWithTag("mesh.submit").assertDoesNotExist()
        compose.onNodeWithTag("mesh.review").performClick()
        compose.onNodeWithTag("mesh.tripo").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.tripo.replace").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.submit").assertIsNotEnabled()
        compose.onNodeWithTag("mesh.tripo.cancel").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.submit").assertIsEnabled()
        assertEquals(2, tripoReads)
        compose.onNodeWithTag("mesh.cloud").performScrollTo().performClick()
        compose.onNodeWithText("Send to OpenRouter · Paid").assertExists()
        assertEquals(listOf(true), probes)
        assertFalse(session.tripoSelected)
        compose.onNodeWithTag("mesh.tripo").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.tripo.remove").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.submit").assertIsNotEnabled()
        compose.onNodeWithTag("mesh.tripo.confirmRemove").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.submit").assertDoesNotExist()
        assertNull(tripoRevision)
        assertEquals(0, jobs)
    }

    @Test fun privatePopupOnlyOpensLocalLibrary() {
        mount(privateChat = true, compact = true)
        for (key in listOf("gateway", "cloud", "tripo", "pbr", "texture.2048", "faces.50000")) {
            compose.onNodeWithTag("mesh.quick.$key").assertDoesNotExist()
        }
        tap("review")
        compose.onNodeWithTag("mesh.import").assertExists()
        compose.onNodeWithTag("mesh.cloud").assertDoesNotExist()
        compose.onNodeWithTag("mesh.tripo").assertDoesNotExist()
        compose.runOnIdle { session.toggleTripo() }
        assertEquals(0, tripoReads)
        assertNull(session.draft)
        assertTrue(probes.isEmpty())
        assertEquals(0, jobs)
    }

    @Test fun conceptReferenceKeepsReviewedOptionsButNeverTheCloudApproval() {
        var concept: String? = null
        mount(onConcept = { concept = it })
        tap("faces.50000")
        tap("texture.2048")
        tap("pbr")
        tap("cloud")
        compose.onNodeWithTag("mesh.submit").assertExists()
        compose.onNodeWithText("Create a reference in Image Studio").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.studio").assertDoesNotExist()
        assertEquals("A brass camera", concept)
        compose.runOnIdle { session.showReference("/fixture/generated-reference.png") }
        compose.onNodeWithTag("mesh.studio").assertIsDisplayed()
        val draft = requireNotNull(session.draft)
        assertEquals(50000, draft.options.faces)
        assertEquals(2048, draft.options.texture)
        assertFalse(draft.options.pbr)
        assertEquals("/fixture/generated-reference.png", draft.photos.single().path)
        assertFalse(session.cloudEnabled)
        assertNull(session.engine)
        assertEquals(listOf(true), probes)
        assertEquals(0, jobs)
    }

    @Test fun presetsPhotosAndLibraryPreserveTheOriginalPromptWithoutPosting() {
        mount()
        tap("review")
        compose.onNodeWithTag("mesh.preset.DETAIL").performScrollTo().performTouchInput { click() }
        compose.onNodeWithTag("mesh.preset.DETAIL").assertIsSelected()
        val front = MeshInput(path = "/fixture/front.png")
        val back = MeshInput(path = "/fixture/back.png")
        compose.runOnIdle {
            val form = requireNotNull(session.draft)
            assertEquals(100000, form.options.faces)
            assertEquals(2048, form.options.texture)
            session.draft = form.copy(photos = listOf(back, front))
        }
        compose.onNodeWithTag("mesh.photo.name").performScrollTo().performTextReplacement("Personal label")
        compose.onNodeWithTag("mesh.photo.move.1").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.library").performClick()
        compose.onNodeWithTag("mesh.create").performClick()
        compose.runOnIdle {
            assertEquals(listOf(front, back), session.draft?.photos)
            assertEquals("Personal label", session.draft?.displayName)
        }
        compose.onNodeWithTag("mesh.photo.remove.1").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.photo.remove.0").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.prompt").assertExists()
        compose.runOnIdle { assertEquals("A brass camera", session.draft?.text) }
        assertTrue(probes.isEmpty())
        assertEquals(0, jobs)
    }

    @Test
    fun viewportKeepsSourceSelectionSeparateFromConsent() {
        mount()
        tap("review")
        compose.onNodeWithTag("mesh.create.viewport").assertExists()
        compose.onNodeWithTag("mesh.mode.IMAGE").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.review").assertIsNotEnabled()
        compose.onNodeWithTag("mesh.prompt").assertDoesNotExist()
        compose.onNodeWithTag("mesh.view.Front").assertExists()
        compose.onNodeWithTag("mesh.mode.MULTI").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.step.0").assertIsSelected()
        compose.onNodeWithTag("mesh.next").performClick()
        compose.onNodeWithTag("mesh.step.2").assertIsNotEnabled()
        compose.onNodeWithTag("mesh.next").performClick()
        compose.onNodeWithTag("mesh.guided.mode").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.mode.TEXT").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.mode.TEXT").assertIsSelected()
        compose.runOnIdle { assertEquals("A brass camera", session.draft?.text) }
        compose.onNodeWithTag("mesh.idea").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.providers").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.cloud").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.submit").assertDoesNotExist()
        compose.onNodeWithTag("mesh.review").performClick()
        compose.onNodeWithTag("mesh.submit").assertIsEnabled()
        assertEquals(0, jobs)
        compose.onNodeWithTag("mesh.submit").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, jobs)
            assertEquals(emptyList<MeshInput>(), submitted)
        }
    }

    @Test
    fun incomingMultiViewShowsSettingsAndReviewBeforeTripoReceivesOnlyTheApprovedViews() {
        mount()
        tap("review")
        val views = listOf(MeshInput(path = "front.png"), MeshInput(path = "back.png"))
        compose.runOnIdle {
            session.dismiss()
            tripoRevision = "fixture"
            session.review(MeshDraft(photos = views), MeshReview.TRIPO)
        }
        compose.onNodeWithTag("mesh.step.0").assertIsSelected()
        compose.onNodeWithTag("mesh.next").performClick()
        compose.onNodeWithTag("mesh.preset.BALANCED").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.submit").assertDoesNotExist()
        compose.onNodeWithTag("mesh.review").performClick()
        compose.onNodeWithTag("mesh.step.2").assertIsSelected()
        compose.onNodeWithTag("mesh.tripo.terms").assertExists()
        compose.runOnIdle {
            assertEquals(0, jobs)
            assertEquals(20000, session.draft?.options?.faces)
        }
        compose.onNodeWithTag("mesh.submit").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, jobs)
            assertEquals(views, submitted)
        }
    }
}
