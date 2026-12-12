package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VoiceActivityMotionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun voiceColorsFadeForTwoSecondsInBothDirectionsAndRetargetWithoutJumping() {
        var active by mutableStateOf(false)
        lateinit var fraction: State<Float>
        compose.mainClock.autoAdvance = false
        compose.setContent {
            fraction = rememberVoiceActivityColorFraction(active, motionEnabled = true)
            Text("Voice activity", color = voiceActivityColor(Color.Blue, fraction.value))
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { assertEquals(0f, fraction.value, 0f) }

        compose.runOnIdle { active = true }
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(1000)
        compose.runOnIdle { assertEquals(.5f, fraction.value, .025f) }
        compose.mainClock.advanceTimeBy(1000)
        compose.runOnIdle { assertEquals(1f, fraction.value, 0f) }

        compose.runOnIdle { active = false }
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(1000)
        compose.runOnIdle { assertEquals(.5f, fraction.value, .025f) }
        compose.mainClock.advanceTimeBy(1000)
        compose.runOnIdle { assertEquals(0f, fraction.value, 0f) }

        compose.runOnIdle { active = true }
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(500)
        val interrupted = compose.runOnIdle { fraction.value }
        compose.runOnIdle { active = false }
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { assertEquals(interrupted, fraction.value, .025f) }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle { assertTrue(fraction.value > 0f && fraction.value < interrupted) }
        compose.mainClock.advanceTimeBy(1600)
        compose.runOnIdle { assertEquals(0f, fraction.value, 0f) }
    }

    @Test fun reducedMotionSettlesAnInFlightFadeAndDoesNotReplayWhenMotionReturns() {
        var active by mutableStateOf(false)
        var motion by mutableStateOf(true)
        lateinit var fraction: State<Float>
        compose.mainClock.autoAdvance = false
        compose.setContent {
            fraction = rememberVoiceActivityColorFraction(active, motion)
            Text("Voice activity", color = voiceActivityColor(Color.Blue, fraction.value))
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { active = true }
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(400)
        compose.runOnIdle {
            assertTrue(fraction.value > 0f && fraction.value < 1f)
            motion = false
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertEquals(1f, fraction.value, 0f)
            active = false
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertEquals(0f, fraction.value, 0f)
            motion = true
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(2400)
        compose.runOnIdle { assertEquals(0f, fraction.value, 0f) }
    }
}
