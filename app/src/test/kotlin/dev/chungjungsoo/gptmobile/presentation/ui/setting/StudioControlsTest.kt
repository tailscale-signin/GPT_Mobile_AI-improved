package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import dev.chungjungsoo.gptmobile.data.dto.NexusPalettes
import dev.chungjungsoo.gptmobile.data.model.DynamicTheme
import dev.chungjungsoo.gptmobile.data.model.ThemeMode
import dev.chungjungsoo.gptmobile.presentation.theme.resolveThemeColorScheme
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioForm
import dev.chungjungsoo.gptmobile.studio.StudioDefaults
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34, 36], qualifiers = "w390dp-h844dp-mdpi")
class StudioControlsTest {
    @get:Rule val compose = createComposeRule()

    private val context get() = RuntimeEnvironment.getApplication()
    private val noDiscovery = object : StudioCatalog {
        override suspend fun models(route: StudioRoute): List<StudioModel> = error("Unexpected discovery")
        override suspend fun engines(route: String): List<MeshEngine> = error("Unexpected discovery")
    }

    @Before
    @After
    fun reset() {
        runBlocking { StudioPreferences.update(context) { StudioDefaults() } }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun behaviorStudiosMatchStandardRowsAndOpenOnlyEnabledEditors() {
        var defaults by mutableStateOf(StudioDefaults())
        var dark by mutableStateOf(false)
        var presetIndex by mutableStateOf(-1)
        val opened = mutableListOf<StudioKind>()
        compose.setContent {
            val preset = NexusPalettes.profiles.getOrNull(presetIndex)
            val colors = when {
                preset != null -> resolveThemeColorScheme(DynamicTheme.OFF, preset.mode == ThemeMode.DARK, null, preset.palette)
                dark -> darkColorScheme(primary = Color(0xFFFFB74D))
                else -> lightColorScheme(primary = Color(0xFF1565C0))
            }
            MaterialTheme(colorScheme = colors) {
                SettingsTypographyScope {
                    Column(Modifier.background(colors.surfaceContainerLow)) {
                        StudioMenuDestinations(defaults) { opened.add(it) }
                        SettingsDestination(Icons.Rounded.Image, "Image Studio", {}, Modifier.testTag("reference.image-studio"))
                        SettingsDestination(Icons.Rounded.ViewInAr, "3D Studio", {}, Modifier.testTag("reference.3d-studio"))
                    }
                }
            }
        }

        fun checkRows() {
            for (kind in StudioKind.entries) {
                val row = compose.onNodeWithTag("studio.defaults.${kind.entry.key}")
                row.assertTextEquals(kind.entry.title)
                val reference = compose.onNodeWithTag("reference.${kind.entry.key}").captureToImage().asAndroidBitmap()
                assertTrue("${kind.entry.title} must match the Settings row", reference.sameAs(row.captureToImage().asAndroidBitmap()))
            }
        }

        checkRows()
        compose.runOnIdle { dark = true }
        checkRows()
        for (index in NexusPalettes.profiles.indices) {
            compose.runOnIdle { presetIndex = index }
            checkRows()
        }
        compose.onNodeWithTag("studio.defaults.image-studio").performClick()
        compose.runOnIdle { defaults = defaults.copy(imageEnabled = false) }
        compose.onNodeWithTag("studio.defaults.image-studio").assertDoesNotExist()
        compose.onNodeWithTag("studio.defaults.3d-studio").performClick()
        compose.runOnIdle {
            assertEquals(listOf(StudioKind.IMAGE, StudioKind.MESH), opened)
            defaults = defaults.copy(meshEnabled = false)
        }
        compose.onNodeWithTag("studio.defaults.3d-studio").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-mdpi")
    fun compactImageEditorKeepsOneQualityControlAndAllRatiosWhenModelsLoad() {
        val requests = mutableListOf<StudioRoute>()
        val catalog = object : StudioCatalog {
            override suspend fun models(route: StudioRoute): List<StudioModel> {
                requests.add(route)
                return listOf(
                    StudioModel(
                        route = route,
                        id = "small",
                        label = "Test model",
                        ratios = listOf("1:1", "4:5", "3:2", "16:9", "9:16"),
                        supportsSeed = true
                    )
                )
            }

            override suspend fun engines(route: String): List<MeshEngine> = error("Unexpected mesh discovery")
        }
        val saved = StudioDefaults(image = StudioForm(route = StudioRoute.OPENROUTER))
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                SettingsTypographyScope {
                    StudioDefaultsEditor(StudioKind.IMAGE, saved, false, catalog) {}
                }
            }
        }

        val save = compose.onNodeWithTag("studio.defaults.save")
        save.assertIsDisplayed()
        compose.onNodeWithText("Quality").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("9:16").performScrollTo().assertIsDisplayed().performClick().assertIsSelected()
        compose.onNodeWithText("4").performScrollTo().performClick().assertIsSelected()
        compose.runOnIdle { assertTrue(requests.isEmpty()) }
        compose.onNodeWithText("Check profiles and models").performScrollTo().performClick()
        compose.onNodeWithText("Profile and model").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(StudioRoute.OPENROUTER), requests) }
        save.assertIsNotEnabled()
        compose.onNodeWithText("Reset unsupported options").performScrollTo().performClick()
        save.assertIsEnabled()
        compose.onNodeWithText("Quality").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("9:16").performScrollTo().assertIsDisplayed().assertIsSelected()
        compose.onNodeWithText("Profile and model").performScrollTo().performClick()
        compose.onNodeWithText("Test model").performClick()
        compose.onNodeWithText("9:16").performScrollTo().assertIsSelected()
        compose.onNodeWithText("Advanced settings").performScrollTo().performClick()
        compose.onNodeWithText("Seed").performScrollTo().assertIsDisplayed()
        save.assertIsDisplayed().assertIsEnabled().performClick()
        compose.waitUntil(timeoutMillis = 5000) { StudioPreferences.read(context).image.ratio == "9:16" }
        val image = StudioPreferences.read(context).image
        assertEquals(1, image.count)
        assertEquals(StudioModel(StudioRoute.OPENROUTER, "small", "Test model").key, image.key)
    }

    @Test
    fun meshEditorPinsOneOfTwoModelsOnTheSameProfile() {
        val first = MeshEngine("profile", "account", "Cloud", true, listOf("generate"), "1.4")
        val second = first.copy(modelId = "example/sculpt", modelName = "Sculpt", supportsFaces = false)
        val catalog = object : StudioCatalog {
            override suspend fun models(route: StudioRoute): List<StudioModel> = error("Unexpected image discovery")

            override suspend fun engines(route: String): List<MeshEngine> {
                assertEquals("OPENROUTER", route)
                return listOf(first, second)
            }
        }
        compose.setContent {
            MaterialTheme { StudioDefaultsEditor(StudioKind.MESH, StudioDefaults(meshRoute = "OPENROUTER"), false, catalog) {} }
        }
        compose.onNodeWithText("Check profiles and models").performScrollTo().performClick()
        compose.onNodeWithText("Profile and 3D model").performScrollTo().performClick()
        compose.onNodeWithText("Cloud · Sculpt · example/sculpt").performClick()
        compose.onNodeWithText("Target faces").assertDoesNotExist()
        compose.onNodeWithTag("studio.defaults.save").assertIsEnabled().performClick()
        compose.waitUntil(timeoutMillis = 5000) { StudioPreferences.read(context).meshModelId == second.modelId }
        assertEquals(first.uid, StudioPreferences.read(context).meshProfileUid)
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-mdpi")
    fun compactMeshEditorValidatesSeedAndPreservesRenderingChoices() {
        compose.setContent {
            MaterialTheme(colorScheme = lightColorScheme()) {
                SettingsTypographyScope {
                    StudioDefaultsEditor(StudioKind.MESH, StudioDefaults(), false, noDiscovery) {}
                }
            }
        }

        val save = compose.onNodeWithTag("studio.defaults.save")
        val seed = compose.onNodeWithTag("studio.mesh.seed")
        save.assertIsDisplayed().assertIsEnabled()
        seed.performScrollTo().performTextReplacement("")
        save.assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText("Enter a valid seed.").assertIsDisplayed()
        seed.performScrollTo().performTextReplacement("123")
        save.assertIsEnabled()
        compose.onNodeWithText("Turntable & rendering").performScrollTo().performClick()
        compose.onNodeWithText("GPU").performScrollTo().assertIsDisplayed().performClick().assertIsSelected()
        compose.onNodeWithText("48").performScrollTo().assertIsDisplayed().performClick().assertIsSelected()
        compose.onNodeWithText("Turntable & rendering").performScrollTo().performClick()
        compose.onNodeWithText("GPU").assertDoesNotExist()
        compose.onNodeWithText("Turntable & rendering").performScrollTo().performClick()
        compose.onNodeWithText("GPU").performScrollTo().assertIsSelected()
        save.assertIsDisplayed().performClick()
        compose.waitUntil(timeoutMillis = 5000) { StudioPreferences.read(context).mesh.seed == 123 }
        val mesh = StudioPreferences.read(context).mesh
        assertEquals("gpu", mesh.device)
        assertEquals(48, mesh.frames)
    }

    @Test
    fun restoredDraftRequiresExplicitRecheckBeforeEitherSaveAction() {
        var visible by mutableStateOf(true)
        var checks = 0
        val catalog = object : StudioCatalog {
            override suspend fun models(route: StudioRoute): List<StudioModel> {
                checks++
                return listOf(StudioModel(route, "single", "One image"))
            }

            override suspend fun engines(route: String): List<MeshEngine> = error("Unexpected mesh discovery")
        }
        val saved = StudioDefaults(image = StudioForm(route = StudioRoute.OPENROUTER))
        compose.setContent {
            val holder = rememberSaveableStateHolder()
            if (visible) {
                holder.SaveableStateProvider("studio") {
                    MaterialTheme { StudioDefaultsEditor(StudioKind.IMAGE, saved, false, catalog) {} }
                }
            }
        }

        val save = compose.onNodeWithTag("studio.defaults.save")
        val check = compose.onNodeWithText("Check profiles and models")
        compose.onNodeWithText("4").performScrollTo().performClick()
        check.performScrollTo().performClick()
        save.assertIsNotEnabled()
        compose.runOnIdle { visible = false }
        save.assertDoesNotExist()
        compose.runOnIdle { visible = true }
        save.assertIsNotEnabled()
        compose.onNodeWithText("4").performScrollTo().assertIsSelected()
        compose.runOnIdle { assertEquals(1, checks) }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Keep editing").performClick()
        check.performScrollTo().performClick()
        compose.runOnIdle { assertEquals(2, checks) }
        save.assertIsNotEnabled()
        compose.onNodeWithText("Reset unsupported options").performScrollTo().performClick()
        save.assertIsEnabled()
    }

    @Test
    @Config(qualifiers = "w640dp-h280dp-land-mdpi")
    fun shortMeshViewportScrollsFromInvalidSeedToActionsAndBack() {
        compose.setContent {
            MaterialTheme {
                SettingsTypographyScope {
                    StudioDefaultsEditor(StudioKind.MESH, StudioDefaults(), false, noDiscovery) {}
                }
            }
        }

        val seed = compose.onNodeWithTag("studio.mesh.seed")
        val save = compose.onNodeWithTag("studio.defaults.save")
        seed.performScrollTo().assertIsDisplayed().performTextReplacement("")
        compose.onNodeWithText("Enter a valid seed.").performScrollTo().assertIsDisplayed()
        save.performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        seed.performScrollTo().assertIsDisplayed().performTextReplacement("321")
        compose.onNodeWithContentDescription("Back").performScrollTo().assertIsDisplayed()
        save.performScrollTo().assertIsEnabled().performClick()
        compose.waitUntil(timeoutMillis = 5000) { StudioPreferences.read(context).mesh.seed == 321 }
    }

    @Test
    fun restoringGatewayDefaultsClearsFailedCheckWithoutContactingItAgain() {
        var checks = 0
        val catalog = object : StudioCatalog by noDiscovery {
            override suspend fun engines(route: String): List<MeshEngine> {
                assertEquals("GATEWAY", route)
                checks++
                return emptyList()
            }
        }
        val saved = StudioDefaults(mesh = MeshOptions(texture = 2048))
        compose.setContent {
            MaterialTheme { StudioDefaultsEditor(StudioKind.MESH, saved, false, catalog) {} }
        }
        val save = compose.onNodeWithTag("studio.defaults.save")
        compose.onNodeWithText("2048").performScrollTo().assertIsSelected()
        compose.onNodeWithText("Check connection").performScrollTo().performClick()
        save.assertIsNotEnabled()
        compose.onNodeWithContentDescription("Restore suggested defaults").performClick()
        compose.onNodeWithText("1024").performScrollTo().assertIsSelected()
        save.assertIsEnabled()
        compose.runOnIdle { assertEquals(1, checks) }
    }

    @Test
    fun importedNumericResolutionCanBeChangedToTheProviderPreset() {
        val saved = StudioDefaults(image = StudioForm(route = StudioRoute.OPENROUTER, resolution = "1024"))
        compose.setContent {
            MaterialTheme { StudioDefaultsEditor(StudioKind.IMAGE, saved, false, noDiscovery) {} }
        }
        compose.onNodeWithText("Resolution").performScrollTo().performClick()
        compose.onNodeWithText("1K · 1024 px").performClick()
        compose.onNodeWithTag("studio.defaults.save").assertIsEnabled().performClick()
        compose.waitUntil(timeoutMillis = 5000) { StudioPreferences.read(context).image.resolution == "1K" }
    }

    @Test
    fun toggleBothStudiosIndependentlyThenSaveAndDiscardPerStudio() {
        var tripo = false
        compose.setContent {
            MaterialTheme {
                val settings = StudioPreferences.observe()
                var editor by remember { mutableStateOf<StudioKind?>(null) }
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    StudioPluginGroup(settings, StudioKind.entries, true, tripo, { tripo = it }, {}, { editor = it })
                }
                editor?.let { kind -> StudioDefaultsEditor(kind, settings, tripo, noDiscovery) { editor = null } }
            }
        }

        fun toggle(kind: StudioKind, enabled: Boolean) {
            val tag = "studio.switch.${kind.entry.key}"
            val node = compose.onNodeWithTag(tag)
            node.performScrollTo().performClick()
            compose.waitUntil(timeoutMillis = 5000) {
                kind.enabled(StudioPreferences.read(context)) == enabled &&
                    compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            if (enabled) node.assertIsOn() else node.assertIsOff()
            val destination = compose.onNodeWithTag("studio.defaults.${kind.entry.key}")
            if (enabled) destination.assertExists() else destination.assertDoesNotExist()
        }

        toggle(StudioKind.IMAGE, false)
        compose.onNodeWithTag("studio.defaults.3d-studio").assertExists()
        toggle(StudioKind.MESH, false)
        toggle(StudioKind.IMAGE, true)
        compose.onNodeWithTag("studio.defaults.image-studio").performScrollTo().performClick()
        compose.onNodeWithText("Style").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("4:5").performScrollTo().assertIsDisplayed().performClick().assertIsSelected()
        compose.onNodeWithTag("studio.defaults.save").performClick()
        compose.waitUntil(timeoutMillis = 5000) {
            StudioPreferences.read(context).image.ratio == "4:5" &&
                compose.onAllNodes(hasTestTag("studio.editor.image-studio")).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("studio.editor.image-studio").assertDoesNotExist()

        toggle(StudioKind.MESH, true)
        compose.onNodeWithTag("studio.defaults.3d-studio").performScrollTo().performClick()
        compose.onNodeWithText("Turntable & rendering").performScrollTo()
        compose.onNodeWithText("2048").performScrollTo().assertIsDisplayed().performClick().assertIsSelected()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Discard").performClick()
        assertEquals(1024, StudioPreferences.read(context).mesh.texture)
        compose.onNodeWithTag("studio.defaults.3d-studio").performScrollTo().performClick()
        compose.onNodeWithText("Turntable & rendering").performScrollTo()
        compose.onNodeWithText("512").performScrollTo().assertIsDisplayed().performClick().assertIsSelected()
        compose.onNodeWithTag("studio.defaults.save").performClick()
        compose.waitUntil(timeoutMillis = 5000) {
            StudioPreferences.read(context).mesh.texture == 512 &&
                compose.onAllNodes(hasTestTag("studio.editor.3d-studio")).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("studio.editor.3d-studio").assertDoesNotExist()
        assertEquals("4:5", StudioPreferences.read(context).image.ratio)
        compose.onNodeWithTag("studio.switch.tripo").assertIsOff().performClick()
        compose.runOnIdle { assertTrue(tripo) }
    }
}
