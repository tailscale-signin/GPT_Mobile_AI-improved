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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.chungjungsoo.gptmobile.studio.StudioDefaults
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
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
        val opened = mutableListOf<StudioKind>()
        compose.setContent {
            val colors = if (dark) darkColorScheme(primary = Color(0xFFFFB74D)) else lightColorScheme(primary = Color(0xFF1565C0))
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
            val node = compose.onNodeWithTag("studio.switch.${kind.entry.key}")
            node.performClick()
            compose.waitUntil(timeoutMillis = 5000) { kind.enabled(StudioPreferences.read(context)) == enabled }
            if (enabled) node.assertIsOn() else node.assertIsOff()
            val destination = compose.onNodeWithTag("studio.defaults.${kind.entry.key}")
            if (enabled) destination.assertExists() else destination.assertDoesNotExist()
        }

        toggle(StudioKind.IMAGE, false)
        compose.onNodeWithTag("studio.defaults.3d-studio").assertExists()
        toggle(StudioKind.MESH, false)
        toggle(StudioKind.IMAGE, true)
        compose.onNodeWithTag("studio.defaults.image-studio").performScrollTo().performClick()
        // Reveal the ratio row vertically before scrolling its horizontal list of chips.
        compose.onNodeWithText("Style").performScrollTo()
        compose.onNodeWithText("4:5").performScrollTo().assertIsDisplayed().performClick().assertIsSelected()
        compose.onNodeWithTag("studio.defaults.save").performClick()
        compose.waitUntil(timeoutMillis = 5000) { StudioPreferences.read(context).image.ratio == "4:5" }
        compose.onNodeWithTag("studio.editor.image-studio").assertDoesNotExist()

        toggle(StudioKind.MESH, true)
        compose.onNodeWithTag("studio.defaults.3d-studio").performScrollTo().performClick()
        compose.onNodeWithText("Turntable & rendering").performScrollTo()
        compose.onNodeWithText("2048").performClick().assertIsSelected()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Discard").performClick()
        assertEquals(1024, StudioPreferences.read(context).mesh.texture)
        compose.onNodeWithTag("studio.defaults.3d-studio").performScrollTo().performClick()
        compose.onNodeWithText("Turntable & rendering").performScrollTo()
        compose.onNodeWithText("512").performClick().assertIsSelected()
        compose.onNodeWithTag("studio.defaults.save").performClick()
        compose.waitUntil(timeoutMillis = 5000) { StudioPreferences.read(context).mesh.texture == 512 }
        compose.onNodeWithTag("studio.editor.3d-studio").assertDoesNotExist()
        assertEquals("4:5", StudioPreferences.read(context).image.ratio)
        compose.onNodeWithTag("studio.switch.tripo").assertIsOff().performClick()
        compose.runOnIdle { assertTrue(tripo) }
    }
}
