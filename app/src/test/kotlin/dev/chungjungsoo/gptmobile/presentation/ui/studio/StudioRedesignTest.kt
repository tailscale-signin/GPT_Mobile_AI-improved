package dev.chungjungsoo.gptmobile.presentation.ui.studio

import android.app.Application
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioJob
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.StudioReceipt
import dev.chungjungsoo.gptmobile.studio.StudioRequest
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.StudioStage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w390dp-h844dp-mdpi")
class StudioRedesignTest {
    @get:Rule val compose = createComposeRule()

    private val cloud = StudioModel(
        StudioRoute.OPENROUTER,
        "model",
        "Cloud model",
        operations = listOf(StudioOperation.CREATE, StudioOperation.EDIT),
        maxReferences = 2,
        ratios = listOf("1:1"),
        resolutions = listOf("2K")
    )
    private val request = StudioRequest(cloud, "Make an image of a man", style = "Cinematic", ratio = "1:1", resolution = "2K")
    private val image = StudioImage("one", 1, "/missing.png", request, StudioReceipt("Cloud model", "Provider", durationMs = 10824), 1024, 1024, 300L, 10L)
    private val job = StudioJob(roomId = 1, roomCreated = 1, afterTurn = 0, request = request)
    private var draft: StudioForm? = null
    private var updated: StudioImage? = null
    private var submitted: StudioRequest? = null
    private var opened: StudioImage? = null
    private var stopped = false

    @Before
    fun loadPreferences() {
        runBlocking(Dispatchers.IO) { StudioPreferences.read(RuntimeEnvironment.getApplication()) }
    }

    @Test
    fun tripoSelectionPreservesTapOrderAndIsClearedByPrivateMode() {
        val front = image.copy(jobId = job.id)
        val right = front.copy(id = "two", path = "/right.png")
        val choices = listOf(right, front)
        var reviewed = emptyList<StudioImage>()
        val tripo = TripoImages(choices) { reviewed = it }
        val privateChat = mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalTripoImages provides tripo) {
                    StudioLibrary(choices, privateChat.value, {}, { opened = it }, {})
                }
            }
        }
        compose.onNodeWithTag("tripo.select").performClick()
        compose.onNodeWithTag("tripo.review").assertIsNotEnabled()
        compose.onNodeWithTag("studio.image.one").performClick()
        compose.onNodeWithTag("studio.image.two").performClick()
        assertTrue(reviewed.isEmpty())
        assertNull(opened)
        compose.onNodeWithTag("tripo.review").performClick()
        assertEquals(listOf(front, right), reviewed)
        compose.runOnIdle { privateChat.value = true }
        compose.onNodeWithTag("tripo.select").assertDoesNotExist()
        compose.onNodeWithTag("tripo.review").assertDoesNotExist()
        compose.runOnIdle { privateChat.value = false }
        compose.onNodeWithTag("tripo.select").performClick()
        compose.onNodeWithTag("tripo.review").assertIsNotEnabled()
    }

    private fun showJob(job: StudioJob) {
        compose.setContent {
            MaterialTheme {
                Surface {
                    StudioResult(
                        job,
                        compact = false,
                        onStop = { stopped = true },
                        onDismiss = { error("Unexpected deletion") },
                        onEditPrompt = { draft = it.retryForm() },
                        onOpen = { opened = it },
                        onUpdate = { updated = it },
                        onDraft = { draft = it }
                    )
                }
            }
        }
    }

    @Test
    fun successfulImageKeepsReceiptCollapsedAndActionsIndependent() {
        showJob(job.copy(stage = StudioStage.COMPLETE, images = listOf(image)))
        compose.onNodeWithText("Created in 11s").assertIsDisplayed()
        compose.onNodeWithText("Cloud model").assertDoesNotExist()
        compose.onNodeWithTag("studio.actions").assertDoesNotExist()
        compose.onNodeWithTag("studio.image").performClick()
        compose.onNodeWithText("Edit").assertDoesNotExist()
        compose.onNodeWithContentDescription("Add to favourites").performClick()
        compose.onNodeWithContentDescription("Save original image").assertIsEnabled()
        compose.onNodeWithContentDescription("Regenerate").performClick()
        compose.runOnIdle { assertNull(draft) }
        compose.onNodeWithText("Original settings").performClick()
        compose.runOnIdle {
            assertNull(opened)
            assertEquals(image.copy(favourite = true), updated)
            assertEquals(request.copy(parentId = image.id), draft?.request(cloud))
        }
        compose.onNodeWithContentDescription("Edit image").performClick()
        compose.runOnIdle {
            assertEquals(StudioOperation.EDIT, draft?.operation)
            assertEquals(listOf(image.path), draft?.references)
        }
        compose.onNodeWithTag("studio.receipt").performClick()
        compose.onNodeWithText("Render details").assertIsDisplayed()
        compose.onNodeWithText("Cloud model").assertIsDisplayed()
    }

    @Test
    fun bodyOnlyRevealsSelectedImageAndRetapClosesTheRow() {
        val wide = image.copy(width = 2048)
        val other = wide.copy(id = "second", path = "/second.png")
        showJob(job.copy(stage = StudioStage.COMPLETE, images = listOf(wide, other)))
        val targets = compose.onAllNodesWithTag("studio.image")
        targets[0].performClick()
        compose.onNodeWithTag("studio.actions").assertIsDisplayed()
        targets[1].performClick()
        compose.onNodeWithTag("studio.actions").assertIsDisplayed()
        compose.onNodeWithContentDescription("Edit image").performClick()
        compose.runOnIdle {
            assertEquals(listOf(other.path), draft?.references)
            assertNull(opened)
        }
        targets[1].performClick()
        compose.onNodeWithTag("studio.actions").assertDoesNotExist()
        compose.onNodeWithContentDescription("Edit image").assertDoesNotExist()
    }

    @Test
    fun cornerOpensFitViewerWithoutTogglingActionsOrReplacingTheChat() {
        showJob(job.copy(stage = StudioStage.COMPLETE, images = listOf(image)))
        compose.onNodeWithContentDescription("View image full screen").performClick()
        compose.onNodeWithTag("studio.fullscreen").assertIsDisplayed()
        compose.onNodeWithText("100%").assertIsDisplayed()
        compose.onNodeWithContentDescription("Zoom in").performClick()
        compose.onNodeWithText("150%").performClick()
        compose.onNodeWithText("100%").assertIsDisplayed()
        compose.onNodeWithContentDescription("Exit full screen").performClick()
        compose.onNodeWithTag("studio.fullscreen").assertDoesNotExist()
        compose.onNodeWithTag("studio.actions").assertDoesNotExist()
        compose.onNodeWithTag("studio.image").performClick()
        compose.onNodeWithTag("studio.expand").performClick()
        compose.onNodeWithContentDescription("Exit full screen").performClick()
        compose.onNodeWithTag("studio.actions").assertIsDisplayed()
        compose.runOnIdle { assertNull(opened) }
        compose.onNodeWithContentDescription("More image actions").performClick()
        compose.onNodeWithText("Open in library").performClick()
        compose.runOnIdle { assertEquals(image, opened) }
    }

    @Test
    fun advancedCaptionIsBoundedAndKeptSeparateFromThePrompt() {
        val renderer = StudioModel(StudioRoute.DEVICE, "local", "Device model")
        val form = mutableStateOf(StudioForm(route = StudioRoute.DEVICE, prompt = "A mountain"))
        compose.setContent {
            MaterialTheme {
                StudioComposer(form.value, listOf(renderer), true, false, { form.value = it }, {}, { submitted = it }, null)
            }
        }
        compose.onNodeWithTag("studio.addCaption").performClick()
        val caption = compose.onNodeWithTag("studio.localCaption")
        caption.performTextReplacement("x".repeat(251))
        compose.runOnIdle { assertEquals(240, form.value.localCaption.length) }
        caption.performTextReplacement("")
        caption.performTextReplacement("Summit at sunrise")
        compose.onNodeWithTag("studio.submit").performClick()
        compose.runOnIdle {
            assertEquals("Summit at sunrise", submitted?.localCaption)
            assertEquals("A mountain", submitted?.prompt)
        }
    }

    @Test
    fun skippedCaptionKeepsOriginalAvailableAndReportsTheFallback() {
        val original = image.copy(request = request.copy(localCaption = "My caption"), captionSkipped = true)
        showJob(job.copy(stage = StudioStage.COMPLETE, images = listOf(original)))
        compose.onNodeWithTag("studio.captionSkipped").assertIsDisplayed()
        compose.onNodeWithTag("studio.actions").assertDoesNotExist()
        compose.onNodeWithTag("studio.image").performClick()
        compose.onNodeWithContentDescription("Save original image").assertIsEnabled()
        compose.onNodeWithTag("studio.receipt").performClick()
        compose.onNodeWithText("Original saved without caption").assertExists()
        compose.onNodeWithText("Added on device").assertDoesNotExist()
    }

    @Test
    fun letterboxIsInertAndExpandStaysOnThePhysicalBottomRightOfThePicture() {
        var taps = 0
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    StudioImageTarget(
                        image.copy(width = 2048),
                        false,
                        false,
                        { taps++ },
                        Modifier.size(320.dp, 400.dp).testTag("frame"),
                        512
                    )
                }
            }
        }
        val frame = compose.onNodeWithTag("frame")
        frame.performTouchInput { click(Offset(width / 2f, 24f)) }
        compose.runOnIdle { assertEquals(0, taps) }
        val picture = compose.onNodeWithTag("studio.image")
        picture.assertWidthIsEqualTo(320.dp).assertHeightIsEqualTo(160.dp)
        val bounds = picture.fetchSemanticsNode().boundsInRoot
        val corner = compose.onNodeWithTag("studio.expand")
        val button = corner.fetchSemanticsNode().boundsInRoot
        assertTrue(button.left > bounds.center.x && button.top > bounds.center.y)
        assertTrue(button.right <= bounds.right && button.bottom <= bounds.bottom)
        corner.performTouchInput { click() }
        compose.onNodeWithContentDescription("Exit full screen").performClick()
        compose.runOnIdle { assertEquals(0, taps) }
        picture.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, taps) }
    }

    private fun openLibrary(restoration: StateRestorationTester, startInLibrary: Boolean, privateMode: Boolean = false) {
        restoration.setContent {
            MaterialTheme {
                StudioDialog(
                    onDismiss = { error("Unexpected dismissal") },
                    images = listOf(image),
                    models = listOf(cloud, StudioModel(StudioRoute.DEVICE, "local", "Device model")),
                    loading = false,
                    error = null,
                    onLoad = {},
                    onSubmit = { submitted = it },
                    onUpdate = {},
                    onDelete = {},
                    startInLibrary = startInLibrary,
                    privateMode = privateMode,
                    initialForm = StudioForm(route = StudioRoute.DEVICE, style = "Illustration")
                )
            }
        }
        if (!startInLibrary) {
            compose.onNodeWithTag("studio.prompt").performTextReplacement("My new sketch")
            compose.onNodeWithText("Library").performClick()
        }
        compose.onNodeWithTag("studio.image.one").performClick()
        compose.onNodeWithTag("studio.image").performClick()
    }

    @Test
    fun privateRotationCannotRestoreAnEditorWithoutItsPhoto() {
        val restoration = StateRestorationTester(compose)
        openLibrary(restoration, startInLibrary = true, privateMode = true)
        compose.onNodeWithContentDescription("Edit image").performClick()
        compose.onNodeWithTag("studio.prompt").performTextReplacement("Private brush instructions")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("studio.editor").assertDoesNotExist()
        compose.onNodeWithText("Private brush instructions").assertDoesNotExist()
        compose.onNodeWithTag("studio.image.one").assertIsDisplayed()
        compose.runOnIdle { assertNull(submitted) }
    }

    @Test
    fun leavingAnEditReturnsToACleanCreateFormAfterRotation() {
        val restoration = StateRestorationTester(compose)
        openLibrary(restoration, true)
        compose.onNodeWithContentDescription("Edit image").performClick()
        compose.onNodeWithTag("studio.editor").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithContentDescription("Cancel edit").performClick()
        compose.onNodeWithContentDescription("Go back").performClick()
        compose.onNodeWithText("Create").performClick()
        compose.onNodeWithTag("studio.editor").assertDoesNotExist()
        compose.onNodeWithTag("studio.prompt").performTextReplacement("New landscape")
        compose.onNodeWithTag("studio.submit").performClick()
        compose.runOnIdle {
            val actual = requireNotNull(submitted)
            assertEquals(StudioOperation.CREATE, actual.operation)
            assertEquals("New landscape", actual.prompt)
            assertEquals("Illustration", actual.style)
            assertEquals(StudioRoute.DEVICE, actual.model.route)
            assertTrue(actual.references.isEmpty())
            assertNull(actual.parentId)
        }
    }

    @Test
    fun abandonedCloudRegenerationRestoresTheUnrelatedLocalDraft() {
        val restoration = StateRestorationTester(compose)
        openLibrary(restoration, false)
        compose.onNodeWithContentDescription("Regenerate").performClick()
        compose.onNodeWithText("Original settings").performClick()
        compose.onNodeWithText(request.prompt).assertExists()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithContentDescription("Close Create image").performClick()
        compose.onNodeWithContentDescription("Go back").performClick()
        compose.onNodeWithText("Create").performClick()
        compose.onNodeWithTag("studio.review.advanced").assertDoesNotExist()
        compose.onNodeWithTag("studio.submit").performClick()
        compose.runOnIdle {
            assertEquals("My new sketch", submitted?.prompt)
            assertEquals(StudioRoute.DEVICE, submitted?.model?.route)
            assertNull(submitted?.parentId)
        }
    }

    @Test
    fun choosingActiveProviderOrModelPreservesThePinnedAccountAndOutputOptions() {
        val first = cloud.copy(profileUid = "first", label = "First account")
        val selected = cloud.copy(profileUid = "second", label = "Second account", supportsSeed = true)
        val original = request.copy(model = selected, seed = 151).retryForm()
        val form = mutableStateOf(original)
        compose.setContent {
            MaterialTheme {
                StudioComposer(form.value, listOf(first, selected), false, false, { form.value = it }, {}, { submitted = it }, null)
            }
        }
        compose.onNode(hasText("OpenRouter") and isSelected()).performClick()
        compose.runOnIdle { assertEquals(original, form.value) }
        compose.onNodeWithContentDescription("Choose model").performClick()
        compose.onNodeWithContentDescription("Selected model").performClick()
        compose.runOnIdle { assertEquals(original, form.value) }
        compose.onNodeWithContentDescription("Choose model").performClick()
        compose.onNodeWithText("First account").performClick()
        compose.runOnIdle {
            assertEquals(first.key, form.value.key)
            assertEquals(original.seed, form.value.seed)
            assertTrue(form.value.requireSupportedOptions)
            assertTrue("Seed" in form.value.incompatibleSettings(first))
            assertNull(submitted)
        }
    }

    @Test
    fun narrowWindowKeepsEveryActionReachable() {
        compose.setContent {
            MaterialTheme {
                Surface(Modifier.width(188.dp)) {
                    StudioImageActions(image, {}, {}, {}, {}, {}, privateMode = false)
                }
            }
        }
        for (label in listOf("Edit image", "Save original image", "Add to favourites", "Regenerate", "More image actions")) {
            compose.onNodeWithContentDescription(label).assertIsDisplayed().assertWidthIsAtLeast(48.dp)
        }
        compose.onNodeWithContentDescription("More image actions").performClick()
        compose.onNodeWithText("Render details").assertIsDisplayed()
    }

    @Test
    fun privateViewerClosesWhenAnImageIsReplacedInTheSameSlot() {
        val selected = mutableStateOf(image)
        compose.setContent {
            MaterialTheme {
                StudioImageTarget(selected.value, true, false, {}, Modifier.size(160.dp), 512)
            }
        }
        compose.onNodeWithTag("studio.expand").performClick()
        compose.onNodeWithTag("studio.fullscreen").assertIsDisplayed()
        compose.runOnIdle { selected.value = image.copy(id = "replacement", path = "/other.png") }
        compose.onNodeWithTag("studio.fullscreen").assertDoesNotExist()
    }

    @Test
    fun restoredViewerOnlyReopensForTheSamePublicImage() {
        val restoration = StateRestorationTester(compose)
        var selected = image
        restoration.setContent {
            MaterialTheme {
                StudioImageTarget(selected, false, false, {}, Modifier.size(160.dp), 512)
            }
        }
        compose.onNodeWithTag("studio.expand").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("studio.fullscreen").assertIsDisplayed()
        selected = image.copy(roomId = 2, jobId = "different-job")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("studio.fullscreen").assertDoesNotExist()
    }

    @Test
    fun fullscreenDoubleTapZoomsAndHiddenControlsCanBeRestored() {
        showJob(job.copy(stage = StudioStage.COMPLETE, images = listOf(image)))
        compose.onNodeWithTag("studio.expand").performClick()
        val viewer = compose.onNodeWithTag("studio.fullscreen")
        viewer.performTouchInput { doubleClick() }
        compose.onNodeWithText("250%").assertIsDisplayed()
        viewer.performTouchInput { click() }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithContentDescription("Exit full screen").assertDoesNotExist()
        viewer.performTouchInput { click() }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("250%").assertIsDisplayed()
        compose.onNodeWithContentDescription("Exit full screen").performClick()
        compose.onNodeWithTag("studio.actions").assertDoesNotExist()
    }

    @Test
    fun disabledStudiosLeaveOldResultsViewableWithoutOfferingCreation() {
        val context = RuntimeEnvironment.getApplication()
        val original = StudioPreferences.read(context)
        try {
            runBlocking { StudioPreferences.update(context) { it.copy(imageEnabled = false, meshEnabled = false) } }
            showJob(job.copy(stage = StudioStage.COMPLETE, images = listOf(image)))
            compose.onNodeWithTag("studio.expand").assertIsEnabled()
            compose.onNodeWithTag("studio.image").performClick()
            compose.onNodeWithContentDescription("Save original image").assertIsEnabled()
            compose.onNodeWithContentDescription("Edit image").assertDoesNotExist()
            compose.onNodeWithContentDescription("Regenerate").assertDoesNotExist()
            compose.onNodeWithContentDescription("More image actions").performClick()
            compose.onNodeWithText("Edit prompt").assertDoesNotExist()
            compose.onNodeWithText("Make 3D").assertDoesNotExist()
            compose.onNodeWithText("Create a variation").assertDoesNotExist()
            compose.onNodeWithText("Render details").assertIsDisplayed()
        } finally {
            runBlocking { StudioPreferences.update(context) { original } }
        }
    }

    @Test
    fun declinedPromptIsRecoverableAndDismissSupportsUndo() {
        showJob(job.copy(stage = StudioStage.FAILED, status = "Image provider declined the request. Check the prompt and selected options."))
        compose.onNodeWithText("The provider declined this request.").assertIsDisplayed()
        compose.onNodeWithText("Edit prompt").performClick()
        compose.runOnIdle { assertEquals(request, draft?.request(cloud)) }
        compose.onNodeWithContentDescription("Dismiss request").performClick()
        compose.onNodeWithText("Undo").performClick()
        compose.onNodeWithText("Edit prompt").assertIsDisplayed()
    }

    @Test
    fun activeCloudJobDistinguishesStoppingFromCancellation() {
        showJob(job.copy(percent = 22))
        compose.onNodeWithText("Queued · 22%").assertIsDisplayed()
        compose.onNodeWithTag("studio.pending").assertIsDisplayed()
        compose.onNodeWithText("Stop waiting").performClick()
        compose.runOnIdle { assertTrue(stopped) }
    }

    @Test
    fun reviewShowsCostAndRequiresExplicitCloudSubmission() {
        compose.setContent {
            MaterialTheme {
                StudioReview(request.retryForm(), listOf(cloud), false, false, null, {}, {}, { submitted = it }, null)
            }
        }
        compose.onNodeWithText("Charges may apply", substring = true).assertIsDisplayed()
        compose.runOnIdle { assertNull(submitted) }
        compose.onNodeWithText("Send and render").performClick()
        compose.runOnIdle { assertEquals(request, submitted) }
    }

    @Test
    fun privateReviewCannotSubmitCloudChoiceAndOffersText() {
        var text: String? = null
        compose.setContent {
            MaterialTheme {
                StudioReview(request.retryForm(), listOf(cloud), true, false, null, {}, {}, { submitted = it }, { text = it })
            }
        }
        compose.onNodeWithTag("studio.submit").assertIsNotEnabled()
        compose.onNodeWithText("Send as text").performClick()
        compose.runOnIdle {
            assertEquals(request.prompt, text)
            assertNull(submitted)
        }
    }

    @Test
    fun focusedEditorCanCompareWithoutLosingPrompt() {
        compose.setContent {
            var form by remember { mutableStateOf(image.draft(StudioOperation.EDIT)) }
            MaterialTheme {
                StudioFocusedEditor(form, null, false, { form = it }, {}, {}, {}, {})
            }
        }
        compose.onNodeWithText("Closer crop").performClick()
        compose.onNodeWithText("Show original").performClick()
        compose.onNodeWithText("Show edit").performClick()
        compose.onNodeWithText("Show original").assertIsDisplayed()
    }
}
