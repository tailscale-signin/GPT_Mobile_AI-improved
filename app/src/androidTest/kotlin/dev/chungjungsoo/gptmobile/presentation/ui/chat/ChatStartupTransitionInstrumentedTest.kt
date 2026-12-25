package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ChatStartupTransitionInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun clippedSourcesAreSkippedAndRtlFlightUsesPhysicalBoundsWithImmediateReducedMotionExit() {
        var clipped by mutableStateOf(true)
        var accepted by mutableStateOf(false)
        var origin by mutableStateOf(Offset.Zero)
        var observedProgress = -1f
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme {
                    val progress = startupExitProgress(startupVisible = !accepted, animate = false)
                    SideEffect { observedProgress = progress }
                    Box(Modifier.size(320.dp).onGloballyPositioned { origin = it.positionInRoot() }) {
                        ChatStartupProfileFlight(
                            profileName = "Profile",
                            mode = NewChatType.SINGLE,
                            source = if (clipped) Rect.Zero else Rect(origin.x + 80f, origin.y + 120f, origin.x + 180f, origin.y + 180f),
                            destination = Rect(origin.x + 20f, origin.y + 20f, origin.x + 120f, origin.y + 60f),
                            containerOrigin = origin,
                            progress = if (accepted) progress else 0.5f
                        )
                    }
                }
            }
        }
        compose.onNodeWithTag("startup_profile_flight", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(0f, observedProgress, 0f)
            clipped = false
        }
        val flight = compose.onNodeWithTag("startup_profile_flight", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        compose.runOnIdle {
            assertEquals(50f, flight.left - origin.x, 1f)
            assertEquals(70f, flight.top - origin.y, 1f)
            assertEquals(100f, flight.width, 1f)
            assertEquals(50f, flight.height, 1f)
            accepted = true
        }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1f, observedProgress, 0f) }
        compose.onNodeWithTag("startup_profile_flight", useUnmergedTree = true).assertDoesNotExist()
    }
}
