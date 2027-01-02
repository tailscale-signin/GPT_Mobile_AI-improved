package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.OrbitSample
import dev.chungjungsoo.gptmobile.studio.mesh.checkPhotoNow
import dev.chungjungsoo.gptmobile.studio.mesh.fitPreviewGeometry
import dev.chungjungsoo.gptmobile.studio.mesh.readGlbScene
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MeshViewerTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun comparisonDrawsAlignedPassesWithoutGapsOrOverdraw() {
        fun MeshCamera.passes(width: Int) = buildList {
            forEachPass(width) { mode, start, size -> add(mode to (start until start + size)) }
        }
        assertEquals(listOf(MeshShading.Material to 0..300), MeshCamera().passes(301))
        for (mode in MeshShading.entries) {
            val camera = MeshCamera(shading = mode, split = .5f)
            val reference = if (mode == MeshShading.Material) MeshShading.Clay else MeshShading.Material
            assertEquals(listOf(mode to 0..150, reference to 151..300), camera.passes(301))
            assertEquals(listOf(mode to 0..0), camera.passes(1))
            assertTrue(camera.passes(0).isEmpty())
        }
        val moved = MeshCamera(shading = MeshShading.Checker, split = .8f)
        assertEquals(listOf(MeshShading.Checker to 0..79, MeshShading.Material to 80..99), moved.passes(100))
    }

    @Test
    fun reconnectLabelsTheOldPercentageAndDisablesRepeatChecks() {
        val current = mutableStateOf(
            MeshRecord(
                title = "Image Studio model", engine = MeshEngine("pc", "local", "Gateway", false, listOf("generate")),
                operation = "generate", imageShortcut = true, refs = 1, phase = "running",
                percent = 85, status = "Baking occlusion", photoFailures = 1
            ).let { it.copy(remote = it.id) }
        )
        compose.setContent {
            MaterialTheme {
                PhotoReconnect(current.value, true) { current.value = current.value.checkPhotoNow() }
            }
        }
        compose.onNodeWithText("Last update · Baking occlusion · 85%").assertIsDisplayed()
        compose.onNodeWithTag("mesh.gateway.check").assertIsEnabled().performClick()
        compose.onNodeWithText("Checking Gateway…").assertIsDisplayed()
        compose.onNodeWithTag("mesh.gateway.check").assertIsNotEnabled()
    }

    @Test
    fun posterRemainsUntilTheFirstFrameAndThenReleasesTheSource() {
        val presented = mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                MeshPoster(presented.value) { Box(Modifier.testTag("original.image")) }
            }
        }
        compose.onNodeWithTag("mesh.poster").assertIsDisplayed()
        compose.onNodeWithTag("original.image").assertExists()
        compose.runOnIdle { presented.value = true }
        compose.waitForIdle()
        compose.onNodeWithTag("mesh.poster").assertDoesNotExist()
        compose.onNodeWithTag("original.image").assertDoesNotExist()
    }

    @Test
    fun inlineViewerUsesOneCameraAndReturnsToTheOriginalLightingAndFraming() {
        val file = File.createTempFile("inline", ".glb")
        val scene = try {
            file.writeBytes(OrbitSample.glb())
            readGlbScene(file)
        } finally {
            file.delete()
        }
        val preview = MeshPreview(scene, emptyList(), scene.fitPreviewGeometry())
        var rendered = MeshCamera()
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MaterialTheme {
                Box(Modifier.verticalScroll(rememberScrollState())) {
                    MeshControls(preview, compact = true, inlineTools = true) { modifier, camera ->
                        Box(modifier)
                        SideEffect { rendered = camera }
                    }
                }
            }
        }
        fun control(tag: String) = compose.onNodeWithTag("mesh.$tag").performScrollTo().assertIsDisplayed()
        control("zoom.in").performClick()
        control("shading.Clay").performClick()
        control("light").performSemanticsAction(SemanticsActions.SetProgress) { it(45f) }
        val expected = MeshCamera(zoom = 1.25f, shading = MeshShading.Clay, light = 45f)
        compose.runOnIdle { assertEquals(expected, rendered) }
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { assertEquals(expected, rendered) }
        control("maximize").performClick()
        compose.onNodeWithTag("mesh.full").assertIsDisplayed()
        compose.onNodeWithTag("mesh.zoom.in").performClick()
        compose.runOnIdle { assertEquals(expected.copy(zoom = 1.5625f), rendered) }
        compose.onNodeWithTag("mesh.minimize").performClick()
        compose.onNodeWithTag("mesh.full").assertDoesNotExist()
        compose.runOnIdle { assertEquals(expected.copy(zoom = 1.5625f), rendered) }
        control("maximize").performClick()
        compose.onNodeWithTag("mesh.full.fit").performClick()
        compose.onNodeWithTag("mesh.minimize").performClick()
        compose.runOnIdle { assertEquals(expected.copy(zoom = 1f), rendered) }
        control("zoom.out").performClick()
        control("shading.Wireframe").performClick()
        control("light").assertIsNotEnabled()
        control("gateway.triangles")
        control("reset").performClick()
        compose.runOnIdle { assertEquals(MeshCamera(), rendered) }
        compose.onNodeWithTag("mesh.divider").assertDoesNotExist()
        compose.onNodeWithTag("mesh.compare").assertDoesNotExist()
    }

    @Test
    fun draggingDividerPreservesCameraAndResetReturnsToSingleMaterialView() {
        val file = File.createTempFile("orbit", ".glb")
        val scene = try {
            file.writeBytes(OrbitSample.glb())
            readGlbScene(file)
        } finally {
            file.delete()
        }
        val preview = MeshPreview(scene, emptyList(), scene.fitPreviewGeometry())
        var rendered = MeshCamera()
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MaterialTheme {
                Box(Modifier.verticalScroll(rememberScrollState())) {
                    MeshControls(preview) { modifier, camera ->
                        Box(modifier)
                        SideEffect { rendered = camera }
                    }
                }
            }
        }
        fun control(tag: String) = compose.onNodeWithTag("mesh.$tag").performScrollTo().assertIsDisplayed()
        control("view.Isometric").performClick().assertIsSelected()
        control("shading.Wireframe").performClick().assertIsSelected()
        control("light").assertIsNotEnabled()
        control("compare").assertIsOff().performClick().assertIsOn()
        control("light").assertIsEnabled()
        val expected = MeshCamera(yaw = -45f, tilt = 35.26439f, shading = MeshShading.Wireframe, split = .5f)
        compose.runOnIdle { assertEquals(expected, rendered) }
        control("divider").performTouchInput { swipe(center, center + Offset(90f, 0f)) }
        compose.runOnIdle {
            assertTrue(requireNotNull(rendered.split) > .6f)
            assertEquals(expected.copy(split = rendered.split), rendered)
        }
        control("divider").performSemanticsAction(SemanticsActions.SetProgress) { it(.25f) }
        control("divider").performSemanticsAction(SemanticsActions.SetProgress) { it(Float.NaN) }
        compose.runOnIdle { assertEquals(expected.copy(split = .25f), rendered) }
        restoration.emulateSavedInstanceStateRestore()
        control("compare").assertIsOn()
        control("view.Isometric").assertIsSelected()
        compose.runOnIdle { assertEquals(expected.copy(split = .25f), rendered) }
        control("reset").performClick()
        control("compare").assertIsOff()
        compose.onNodeWithTag("mesh.divider").assertDoesNotExist()
        compose.runOnIdle { assertEquals(MeshCamera(), rendered) }
        control("compare").performClick()
        compose.runOnIdle { assertEquals(MeshCamera(split = .5f), rendered) }
    }
}
