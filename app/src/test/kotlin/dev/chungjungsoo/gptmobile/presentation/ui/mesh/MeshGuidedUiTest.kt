package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioReceipt
import dev.chungjungsoo.gptmobile.studio.StudioRequest
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.mesh.MeshDownload
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshInput
import dev.chungjungsoo.gptmobile.studio.mesh.meshPackNames
import dev.chungjungsoo.gptmobile.studio.mesh.tripoEngine
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34, 36], qualifiers = "w360dp-h780dp-mdpi")
class MeshGuidedUiTest {
    @get:Rule val compose = createComposeRule()
    private val access = MutableStateFlow(true)
    private var reads = 0
    private lateinit var session: MeshSession

    private fun mount(single: Boolean) {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val request = StudioRequest(StudioModel(StudioRoute.DEVICE, "local", "Local"), "Do not copy this text")
        val images = List(2) { i ->
            StudioImage("img$i", 7, "local-$i.png", request, StudioReceipt("local", "fixture"), 512, 512, 123L, 456L, jobId = "origin")
        }
        val jobs = MeshJobs(
            { error("No library writes") },
            {},
            { error("No discovery") },
            { _, _ -> error("No submission") },
            {},
            {},
            tripoOffer = {
                reads++
                tripoEngine("fixture")
            },
            tripoAccess = access
        )
        compose.runOnUiThread {
            session = MeshSession(app, jobs)
            session.show(MeshDraft("Original description"))
        }
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    var step by remember { mutableIntStateOf(0) }
                    MeshSteps(step) { step = it }
                    session.draft?.let { MeshGuidedSource(session, it, images, single) {} }
                }
            }
        }
        compose.waitUntil { session.tripoAvailable }
    }

    @After
    fun release() {
        if (::session.isInitialized) compose.runOnUiThread { session.viewModelScope.cancel() }
    }

    @Test
    fun tappingEachModelTitleSendsExactlyOneInstallToTheSelectedGateway() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val pc = MeshEngine("my-pc", "authority", "Windows", false, emptyList())
        val commands = mutableListOf<String>()
        val jobs = MeshJobs(
            { error("No library writes") },
            {},
            { error("No discovery") },
            { _, _ -> error("No submission") },
            {},
            {},
            downloads = { selected, command ->
                assertEquals(pc, selected)
                if (command != null) commands.add(command.path())
                meshPackNames.keys.map { id ->
                    val started = command?.id == id || command?.id == "all"
                    MeshDownload(id, "1 GB", if (started) "paused" else "available", false, if (started) "Saved on PC" else "")
                }
            }
        )
        compose.runOnUiThread {
            session = MeshSession(app, jobs)
            session.show(MeshDraft("Sample"))
            session.engine = pc
        }
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    MeshDownloadsPanel(session, pc) { error("No model is GPU tested yet") }
                }
            }
        }
        compose.onNodeWithTag("mesh.downloads").performClick()
        compose.runOnIdle { assertEquals(emptyList<String>(), commands) }
        for ((id, name) in meshPackNames) {
            compose.onNodeWithText("$name · 1 GB").performScrollTo().assertIsEnabled().performClick()
            compose.onNodeWithText("Saved on PC").assertExists()
            compose.runOnIdle { assertEquals("/gateway/3d/bundles/$id/install", commands.last()) }
        }
        compose.onNodeWithTag("mesh.download.all").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(5, commands.size)
            assertEquals("/gateway/3d/bundles/all/install", commands.last())
        }
    }

    @Test
    fun selectingSavedViewsRequiresOptInAndKeepsSparseAngleAndDraft() {
        mount(false)
        compose.onNodeWithTag("mesh.step.0").assertIsSelected()
        compose.onNodeWithTag("mesh.step.2").assertIsNotEnabled()
        compose.onNodeWithTag("mesh.step.1").performClick()
        compose.onNodeWithTag("mesh.step.1").assertIsSelected()
        compose.onNodeWithTag("mesh.step.0").performClick()
        compose.onNodeWithTag("mesh.view.Right").assertIsNotEnabled()
        compose.onNodeWithTag("tripo.studio").performScrollTo().performClick()
        assertEquals(0, reads)
        compose.onNodeWithText("Select Tripo").performClick()
        compose.onNodeWithTag("tripo.add.img0").performClick()
        compose.onNodeWithTag("mesh.view.Right").assertIsEnabled()
        compose.onNodeWithTag("tripo.studio").performScrollTo().performClick()
        compose.onNodeWithTag("tripo.add.img0").assertDoesNotExist()
        compose.onNodeWithTag("tripo.add.img1").performClick()
        compose.onNodeWithTag("mesh.view.Back").performScrollTo().performClick()
        compose.onNodeWithTag("tripo.angle.1.Right").performClick()
        compose.runOnIdle {
            assertEquals(listOf("Front", "Right"), session.draft?.viewOrder?.take(2))
            assertEquals(1, reads)
        }
        compose.onNodeWithTag("mesh.photo.move.1").performScrollTo().performClick()
        compose.onNodeWithTag("mesh.photo.remove.1").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(MeshInput("local-1.png")), session.draft?.photos)
            assertEquals("Original description", session.draft?.text)
            assertEquals(null, session.error)
        }
    }

    @Test
    fun singleModeAndPluginWithdrawalKeepOnlyTheDevicePicker() {
        mount(true)
        compose.onNodeWithTag("mesh.view.Back").assertDoesNotExist()
        compose.onNodeWithTag("mesh.guided.mode").assertDoesNotExist()
        compose.onNodeWithTag("tripo.studio").performClick()
        compose.runOnIdle { access.value = false }
        compose.waitUntil { !session.tripoAvailable }
        compose.onNodeWithText("Select Tripo").assertDoesNotExist()
        compose.onNodeWithTag("tripo.studio").assertDoesNotExist()
        compose.onNodeWithTag("mesh.view.Front").assertIsEnabled()
        assertFalse(session.cloudEnabled)
        assertEquals(0, reads)
    }
}
