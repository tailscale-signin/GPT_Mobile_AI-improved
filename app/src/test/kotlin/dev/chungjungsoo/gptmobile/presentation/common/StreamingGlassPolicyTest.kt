package dev.chungjungsoo.gptmobile.presentation.common

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StreamingGlassPolicyTest {
    @get:Rule val compose = createComposeRule()

    @Test fun blurOffRetainsTheGlassTintButAnInactiveBackdropStaysOpaque() {
        val active = mutableStateOf(true)
        val material = mutableStateOf("glass")
        compose.setContent {
            GlassBackdropHost {
                GlassBackdropBox(blurEnabled = active.value) {
                    CompositionLocalProvider(LocalOverlayMaterial provides material.value, LocalOverlayBlur provides "off") {
                        val alpha = appOverlayTokens().background.alpha
                        Text("glass tint=${alpha in 0.69f..0.71f}, opaque=${alpha == 1f}, blur=${hasGlassBackdrop()}")
                    }
                }
            }
        }
        compose.onNodeWithText("glass tint=true, opaque=false, blur=false").assertExists()
        compose.runOnIdle { active.value = false }
        compose.onNodeWithText("glass tint=false, opaque=true, blur=false").assertExists()
        compose.runOnIdle {
            active.value = true
            material.value = "solid"
        }
        compose.onNodeWithText("glass tint=false, opaque=true, blur=false").assertExists()
    }

    @Test fun streamingSuppressesEvenForcedBlurAndRestoresItWhenIdle() {
        val streaming = mutableStateOf(false)
        compose.setContent {
            GlassBackdropHost {
                GlassBackdropBox(blurEnabled = !streaming.value) {
                    Text(if (hasGlassBackdrop(force = true)) "blur available" else "solid tint")
                }
            }
        }
        compose.onNodeWithText("blur available").assertExists()
        compose.runOnIdle { streaming.value = true }
        compose.onNodeWithText("solid tint").assertExists()
        compose.runOnIdle { streaming.value = false }
        compose.onNodeWithText("blur available").assertExists()
    }
}
