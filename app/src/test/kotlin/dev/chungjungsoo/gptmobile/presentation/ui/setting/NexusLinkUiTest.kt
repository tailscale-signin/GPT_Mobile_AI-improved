package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.LinkConversation
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.LinkDirections
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.LinkSummary
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.LocalLinkConversation
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshJobs
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshSession
import dev.chungjungsoo.gptmobile.studio.StudioDefaults
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.mesh.linkFixture
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
@Config(application = Application::class, sdk = [34, 36], qualifiers = "w390dp-h844dp-mdpi")
class NexusLinkUiTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = RuntimeEnvironment.getApplication()

    @Before
    @After
    fun reset() {
        runBlocking { StudioPreferences.update(context) { StudioDefaults() } }
    }

    @Test
    fun optInIsSearchableAndIndependentFromTheStudioAndRemoteToolSwitches() {
        val initial = StudioPreferences.read(context)
        assertFalse(initial.linkEnabled)
        assertTrue(linkMatches(initial, "Unreal Engine", ToolkitFilter.PLUGINS))
        assertFalse(linkMatches(initial, "", ToolkitFilter.MCP))
        assertFalse(linkMatches(initial, "", ToolkitFilter.ENABLED))
        assertEquals(linkEntry, SettingsSearchRegistry.search("Nexus Link").first())
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    StudioPluginGroup(StudioPreferences.observe(), emptyList(), false, false, {}, {}, {}, showLink = true)
                }
            }
        }
        val toggle = compose.onNodeWithTag("studio.switch.link")
        toggle.assertIsOff().performClick()
        compose.waitUntil(timeoutMillis = 5000) { StudioPreferences.read(context).linkEnabled }
        assertEquals(initial.copy(linkEnabled = true), StudioPreferences.read(context))
        toggle.assertIsOn().performClick()
        compose.waitUntil(timeoutMillis = 5000) { !StudioPreferences.read(context).linkEnabled }
        assertEquals(initial, StudioPreferences.read(context))
    }

    @Test
    fun roomSwitchOrDisablingClearsAnOpenSheetWithoutOpeningTheGateway() {
        val jobs = MeshJobs({ error("No model read") }, {}, { emptyList() }, { _, _ -> }, {}, {})
        val sheet = MeshSession(context, jobs) { error("No Gateway access") }
        sheet.applyDefaults(StudioDefaults(linkEnabled = true))
        sheet.bindLinkRoom(5, 33L)
        sheet.linkId = "asset"
        sheet.bindLinkRoom(5, 33L)
        assertEquals("asset", sheet.linkId)
        sheet.bindLinkRoom(5, 34L)
        assertNull(sheet.linkId)
        sheet.linkId = "asset"
        sheet.applyDefaults(StudioDefaults(linkEnabled = false))
        assertNull(sheet.linkId)
    }

    @Test
    fun loadingAdviceDoesNotEditAnythingBeforeAnExplicitChoice() {
        val transfer = linkFixture()
        val reply = "/nexus vr, 150 cm, place on selection, dolly"
        var changes = 0
        compose.setContent {
            MaterialTheme {
                var plan by remember { mutableStateOf(transfer.plan) }
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    CompositionLocalProvider(LocalLinkConversation provides LinkConversation(reply, null)) {
                        LinkDirections(plan, transfer.editor) {
                            changes++
                            plan = it
                        }
                    }
                    LinkSummary(transfer.copy(plan = plan))
                }
            }
        }
        compose.onNodeWithText("Load latest /nexus reply").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(0, changes) }
        compose.onNodeWithText("Apply to plan").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, changes) }
        compose.onNodeWithText("3 LODs · 2K cap").performScrollTo()
        compose.onNodeWithText("150 cm · Hull").performScrollTo()
        compose.onNodeWithText("dolly · 6 s · 24 fps").performScrollTo()
        compose.onNodeWithText("Off / Off").performScrollTo()
        compose.onNodeWithTag("mesh.link.send").assertDoesNotExist()
    }
}
