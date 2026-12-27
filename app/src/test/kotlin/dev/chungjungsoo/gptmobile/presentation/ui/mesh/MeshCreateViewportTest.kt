package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34, 36], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MeshCreateViewportTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun changingSurfaceAndExpandingRetainPoseAndDragStopsSpin() {
        var camera = MeshCamera()
        val restore = StateRestorationTester(compose)
        restore.setContent {
            MaterialTheme {
                MeshCreateControls(Modifier.fillMaxWidth().height(265.dp)) { placement, view ->
                    Box(placement)
                    SideEffect { camera = view }
                }
            }
        }
        fun control(tag: String) = compose.onNodeWithTag("mesh.sample.$tag").assertIsDisplayed()
        val start = compose.runOnIdle { camera }
        for (mode in listOf(MeshShading.Clay, MeshShading.Material, MeshShading.Wireframe)) {
            control("shading").performClick()
            control(mode.name).performClick()
            compose.runOnIdle { assertEquals(start.copy(shading = mode), camera) }
        }
        compose.mainClock.autoAdvance = false
        control("spin").assertIsOff().performClick()
        compose.mainClock.advanceTimeBy(120)
        control("orbit").performTouchInput { swipe(center, center + Offset(62f, 30f)) }
        compose.mainClock.advanceTimeBy(48)
        compose.mainClock.autoAdvance = true
        control("spin").assertIsOff()
        control("orbit").performTouchInput {
            pinch(center - Offset(25f, 0f), center + Offset(25f, 0f), center - Offset(70f, 0f), center + Offset(70f, 0f))
        }
        val moved = compose.runOnIdle { camera }
        assertTrue(moved.yaw > start.yaw && moved.tilt > start.tilt && moved.zoom > start.zoom)
        restore.emulateSavedInstanceStateRestore()
        compose.runOnIdle { assertEquals(moved, camera) }
        control("expand").performClick()
        control("reset")
        compose.runOnIdle { assertEquals(moved, camera) }
        control("reset").performClick()
        control("expand").performClick()
        compose.onNodeWithTag("mesh.sample.reset").assertDoesNotExist()
        compose.runOnIdle { assertEquals(start.copy(shading = MeshShading.Wireframe), camera) }
    }
}
