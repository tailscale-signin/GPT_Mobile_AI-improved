package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w320dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MeshTripoProfileTest {
    @get:Rule val compose = createComposeRule()
    private val configured = mutableStateOf(false)
    private val busy = mutableStateOf(false)
    private val saved = mutableListOf<String>()
    private val opened = mutableListOf<String>()
    private var removals = 0
    private var editing = false
    private val synthetic = "tsk_" + "x".repeat(32)

    private fun mount(fontScale: Float = 1f, browserAvailable: Boolean = true): StateRestorationTester {
        val browser = object : UriHandler {
            override fun openUri(uri: String) {
                if (!browserAvailable) throw IllegalArgumentException("No browser")
                opened.add(uri)
            }
        }
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
                LocalUriHandler provides browser
            ) {
                MaterialTheme {
                    Box(Modifier.verticalScroll(rememberScrollState())) {
                        MeshTripoProfile(
                            configured.value,
                            busy.value,
                            onSave = {
                                saved.add(it)
                                configured.value = true
                            },
                            onRemove = {
                                removals++
                                configured.value = false
                            },
                            onEditingChange = { editing = it }
                        )
                    }
                }
            }
        }
        return restoration
    }

    private fun control(name: String) = compose.onNodeWithTag("mesh.tripo.$name").performScrollTo().assertIsDisplayed()

    @Test
    fun masksDraftRejectsInvalidKeysAndNeverRestoresSecret() {
        val restoration = mount()
        control("key").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)).performTextReplacement("wrong provider")
        control("save").assertIsNotEnabled()
        control("key").performTextReplacement(synthetic)
        control("save").assertIsEnabled()
        restoration.emulateSavedInstanceStateRestore()
        control("save").assertIsNotEnabled()
        assertTrue(saved.isEmpty())
        control("key").performTextReplacement("  $synthetic ")
        compose.runOnIdle { busy.value = true }
        control("key").assertIsNotEnabled()
        control("save").assertIsNotEnabled()
        control("console").assertIsNotEnabled()
        compose.runOnIdle { busy.value = false }
        control("save").performClick()
        compose.onNodeWithTag("mesh.tripo.key").assertDoesNotExist()
        compose.onNodeWithText(synthetic).assertDoesNotExist()
        assertEquals(listOf(synthetic), saved)
        assertTrue(opened.isEmpty())
    }

    @Test
    fun replacementAndRemovalNeedSeparateConfirmationAtLargeFont() {
        configured.value = true
        mount(fontScale = 1.8f)
        compose.onNodeWithTag("mesh.tripo.key").assertDoesNotExist()
        assertFalse(editing)
        control("replace").performClick()
        assertTrue(editing)
        control("key").performTextReplacement(synthetic)
        control("cancel").performClick()
        assertFalse(editing)
        control("replace").performClick()
        control("save").assertIsNotEnabled()
        assertTrue(saved.isEmpty())
        control("key").performTextReplacement(synthetic)
        control("save").performClick()
        assertFalse(editing)
        control("remove").performClick()
        assertTrue(editing)
        control("cancel").performClick()
        assertFalse(editing)
        assertEquals(0, removals)
        control("remove").performClick()
        compose.runOnIdle { busy.value = true }
        control("confirmRemove").assertIsNotEnabled()
        compose.runOnIdle { busy.value = false }
        control("confirmRemove").performClick()
        control("save").assertIsNotEnabled()
        assertFalse(editing)
        assertEquals(1, removals)
        assertEquals(listOf(synthetic), saved)
        assertTrue(opened.isEmpty())
    }

    @Test
    fun consoleUsesOnlyThePublicKeyPageOnExplicitTap() {
        mount()
        control("key").performTextReplacement(synthetic)
        assertTrue(opened.isEmpty())
        control("console").performClick()
        assertEquals(listOf("https://developers.tripo3d.ai/en/keys"), opened)
        assertTrue(saved.isEmpty())
    }

    @Test
    fun missingBrowserShowsTheConsoleAddressWithoutSaving() {
        mount(browserAvailable = false)
        control("console").performClick()
        compose.onNodeWithText("https://developers.tripo3d.ai/en/keys", substring = true).performScrollTo().assertIsDisplayed()
        assertTrue(saved.isEmpty())
    }
}
