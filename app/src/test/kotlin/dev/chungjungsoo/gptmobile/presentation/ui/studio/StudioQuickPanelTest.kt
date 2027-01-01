package dev.chungjungsoo.gptmobile.presentation.ui.studio

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ComposerOverlayAnchor
import dev.chungjungsoo.gptmobile.presentation.ui.chat.trackComposerAnchor
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioQuality
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import org.junit.Assert.assertEquals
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
class StudioQuickPanelTest {
    @get:Rule val compose = createComposeRule()

    private val cloud = StudioModel(
        StudioRoute.OPENROUTER,
        "image",
        "Nano Banana 3",
        operations = listOf(StudioOperation.CREATE, StudioOperation.EDIT),
        maxReferences = 1,
        ratios = listOf("1:1", "9:16"),
        resolutions = listOf("1K", "2K")
    )
    private val gemini = cloud.copy(route = StudioRoute.GEMINI, id = "gemini-image", label = "Gemini direct image")
    private val device = cloud.copy(
        route = StudioRoute.DEVICE,
        id = "sd",
        label = "Stable Diffusion",
        ratios = listOf("1:1"),
        resolutions = listOf("512")
    )
    private val gateway = cloud.copy(route = StudioRoute.GATEWAY, id = "local", label = "Gateway image")
    private val textOnly = StudioModel(StudioRoute.DEVICE, "create", "Generate only")
    private var form by mutableStateOf(StudioForm(StudioRoute.OPENROUTER, cloud.key, prompt = "Draw a portrait"))
    private val loads = mutableListOf<StudioRoute?>()
    private val bottom = mutableStateOf(12.dp)

    private var discoveries = 0

    private fun launch(privateMode: Boolean = false, dark: Boolean = false, cloudDiscovery: Boolean = false) {
        compose.setContent {
            val anchor = remember { ComposerOverlayAnchor() }
            var open by remember { mutableStateOf(false) }
            var page by remember { mutableStateOf(QuickPage.MAIN) }
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else MaterialTheme.colorScheme) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    Box(
                        Modifier.padding(bottom = bottom.value).width(350.dp).height(54.dp)
                            .trackComposerAnchor(anchor).testTag("composer"),
                        contentAlignment = Alignment.CenterEnd
                    ) {
                        StudioQuickButton(true, open, { open = true })
                    }
                    if (open) {
                        StudioAnchoredPanel(anchor, 1f, { open = false }, { open = false }) {
                            StudioQuickPanel(
                                form, privateMode, listOf(textOnly, cloud, device, gateway, gemini), false, null, page,
                                onPage = { page = it }, onLoad = { loads += it }, onChange = { form = it }, onDismiss = { open = false },
                                onDiscoverCloud = if (cloudDiscovery && !privateMode) ({ discoveries++ }) else null
                            )
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("studio.quick.button").performClick()
        compose.onNodeWithTag("studio.quick.panel").assertIsDisplayed()
    }

    @Test
    fun darkPopupLabelsDoNotInheritBlackTextFromTheHost() {
        launch(dark = true)
        for (label in listOf("Image settings", "Quality")) {
            val pixels = compose.onNodeWithText(label).captureToImage().toPixelMap()
            assertTrue(label, (0 until pixels.height).any { y -> (0 until pixels.width).any { x -> pixels[x, y].luminance() > .45f } })
        }
    }

    @Test
    fun changingSettingsPreservesTheDraftAndBuildsTheSelectedRequest() {
        launch()
        compose.onNodeWithTag("studio.quick.style.Cinematic").performClick().assertIsSelected()
        compose.onNodeWithTag("studio.quick.quality").performSemanticsAction(SemanticsActions.SetProgress) { it(4f) }
        compose.onNodeWithTag("studio.quick.ratio").performClick()
        compose.onNodeWithText("9:16").performClick()
        compose.onNodeWithTag("studio.quick.resolution").performClick()
        compose.onNodeWithText("2K").performClick()
        compose.onNodeWithTag("studio.quick.done").performClick()
        compose.onNodeWithTag("studio.quick.panel").assertDoesNotExist()
        compose.runOnIdle {
            val result = form.request(cloud)
            assertEquals("Draw a portrait", result.prompt)
            assertEquals("Cinematic", result.style)
            assertEquals("9:16", result.ratio)
            assertEquals("2K", result.resolution)
            assertEquals(StudioQuality.PRO, result.quality)
            assertTrue(loads.isEmpty())
        }
    }

    @Test
    fun editingPrivatelyExcludesCloudAndModelsThatDoNotAcceptReferences() {
        form = form.copy(operation = StudioOperation.EDIT, references = listOf("local-photo"))
        launch(privateMode = true)
        compose.onNodeWithTag("studio.quick.model").performClick()
        compose.onNodeWithTag("studio.quick.auto").assertDoesNotExist()
        compose.onNodeWithText("OpenRouter").assertDoesNotExist()
        compose.onNodeWithText("Gateway").assertDoesNotExist()
        compose.onNodeWithText("Generate only").assertDoesNotExist()
        compose.onNodeWithText("Stable Diffusion").performClick()
        compose.onNodeWithTag("studio.quick.ratio").assertIsNotEnabled()
        compose.onNodeWithTag("studio.quick.resolution").assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(StudioRoute.DEVICE, form.route)
            assertEquals(device.key, form.key)
            assertEquals(listOf("local-photo"), form.request(device).references)
        }
    }

    @Test
    fun modelSwitchPreservesEditsAndCompatibleOptions() {
        form = form.copy(operation = StudioOperation.EDIT, references = listOf("local-photo"), style = "Anime", ratio = "9:16", resolution = "2K")
        launch()
        compose.onNodeWithTag("studio.quick.model").performClick()
        compose.onNodeWithTag("studio.quick.route.GATEWAY").performClick()
        compose.runOnIdle {
            assertEquals(listOf(StudioRoute.GATEWAY), loads)
            assertEquals(cloud.key, form.key)
        }
        compose.onNodeWithText("Gateway image").performClick()
        compose.runOnIdle {
            assertEquals(gateway.key, form.key)
            assertEquals("2K", form.resolution)
            assertEquals("9:16", form.ratio)
            assertEquals("Anime", form.style)
            assertEquals(listOf("local-photo"), form.references)
        }
    }

    @Test
    fun unsupportedSettingsRequireAnExplicitReset() {
        form = form.copy(ratio = "9:16", resolution = "2K", style = "Anime")
        launch()
        compose.onNodeWithTag("studio.quick.model").performClick()
        compose.onNodeWithTag("studio.quick.route.DEVICE").performClick()
        compose.onNodeWithTag("studio.quick.models").performScrollToNode(hasText("Compatible"))
        compose.onNodeWithText("Compatible").performClick()
        compose.onNodeWithTag("studio.quick.models").performScrollToNode(hasText("Stable Diffusion"))
        compose.onNodeWithText("Stable Diffusion").performClick()
        compose.runOnIdle {
            assertEquals(device.key, form.key)
            assertEquals("2K", form.resolution)
            assertEquals("9:16", form.ratio)
        }
        compose.onNodeWithText("Reset unsupported settings", substring = true).performClick()
        compose.runOnIdle {
            assertEquals("", form.resolution)
            assertEquals("", form.ratio)
            assertEquals("Anime", form.style)
        }
    }

    @Test
    fun reselectingAutoPreservesTheCurrentOptionsAndDoesNotCheckTheNetwork() {
        form = StudioForm(ratio = "9:16", resolution = "2K", style = "Anime", count = 2)
        val saved = form
        launch()
        compose.onNodeWithTag("studio.quick.model").performClick()
        compose.onNodeWithTag("studio.quick.auto").performClick()
        compose.runOnIdle {
            assertEquals(saved, form)
            assertTrue(loads.isEmpty())
        }
    }

    @Test
    fun anIncompatiblePinnedModelIsNeverShownAsAvailableOrSilentlyReplaced() {
        form = form.copy(route = StudioRoute.DEVICE, key = textOnly.key, operation = StudioOperation.EDIT, references = listOf("photo"))
        launch()
        compose.onNodeWithText("No compatible model", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("studio.quick.model").performClick()
        compose.onNodeWithText("Generate only").assertDoesNotExist()
        compose.onNodeWithText("Stable Diffusion").assertIsDisplayed()
        compose.runOnIdle { assertEquals(textOnly.key, form.key) }
    }

    @Test
    fun popupTracksKeyboardMovementAndOutsideTapKeepsTheSelection() {
        launch()
        for (offset in listOf(12, 490, 230)) {
            compose.runOnIdle { bottom.value = offset.dp }
            val composer = compose.onNodeWithTag("composer").fetchSemanticsNode().boundsInRoot
            val panel = compose.onNodeWithTag("studio.quick.panel").fetchSemanticsNode().boundsInRoot
            assertEquals(composer.left, panel.left, 1f)
            assertEquals(composer.width, panel.width, 1f)
            assertEquals(composer.top - 9f, panel.bottom, 1f)
            assertTrue(panel.top >= 0f)
            compose.onNodeWithTag("studio.quick.resolution").performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithTag("studio.quick.style.Anime").performScrollTo().performClick()
        compose.onNodeWithTag("studio.quick.outside").performTouchInput { click(Offset(2f, 2f)) }
        compose.onNodeWithTag("studio.quick.panel").assertDoesNotExist()
        compose.runOnIdle { assertEquals("Anime", form.style) }
    }

    @Test
    fun connectedCloudBrowsingNeverChangesThePinnedModelUntilSelection() {
        launch(cloudDiscovery = true)
        compose.onNodeWithTag("studio.quick.model").performClick()
        compose.onNodeWithText("Browse connected cloud models").performClick()
        compose.runOnIdle {
            assertEquals(1, discoveries)
            assertEquals(cloud.key, form.key)
        }
        compose.onNodeWithTag("studio.quick.models").performScrollToNode(hasText("Gemini direct image"))
        compose.onNodeWithText("Gemini direct image").performClick()
        compose.runOnIdle {
            assertEquals(StudioRoute.GEMINI, form.route)
            assertEquals(gemini.key, form.key)
            assertEquals("Draw a portrait", form.prompt)
        }
    }
}
