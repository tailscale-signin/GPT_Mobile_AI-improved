package dev.chungjungsoo.gptmobile.presentation.ui.studio

import android.app.Application
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioRequest
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w440dp-h1000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StudioComposerRenderTest {
    @get:Rule val compose = createComposeRule()

    private val device = StudioModel(StudioRoute.DEVICE, "sd", "On device")
    private val cloud = StudioModel(StudioRoute.OPENROUTER, "provider/photo", "Cloud model")
    private var submitted: StudioRequest? = null

    private fun launch(initial: StudioForm, privateMode: Boolean) {
        compose.setContent {
            var draft by remember { mutableStateOf(initial) }
            MaterialTheme {
                Surface {
                    StudioComposer(draft, listOf(cloud, device), privateMode, false, { draft = it }, {}, { submitted = it }, null)
                }
            }
        }
    }

    @Test
    fun privateFormRequiresDescriptionAndKeepsRemoteModelsHidden() {
        launch(StudioForm(), true)
        compose.onNodeWithText("OpenRouter").assertDoesNotExist()
        compose.onNodeWithTag("studio.submit").assertIsNotEnabled()
        compose.onNodeWithTag("studio.prompt").performTextInput("Blue daylight")
        compose.onNodeWithTag("studio.submit").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(StudioRequest(device, "Blue daylight"), submitted) }
    }

    @Test
    fun cloudRenderingRequiresExplicitConfirmation() {
        launch(StudioForm(StudioRoute.OPENROUTER, prompt = "Lamp"), false)
        compose.onNodeWithTag("studio.submit").performClick()
        compose.runOnIdle { assertNull(submitted) }
        compose.onNodeWithText("Send and render").performClick()
        compose.runOnIdle { assertEquals(StudioRequest(cloud, "Lamp"), submitted) }
    }

    @Test
    fun brushMaskUsesReferenceCoordinatesAndPreservesUnpaintedPixels() {
        val dir = createTempDirectory("studio-brush").toFile()
        try {
            val mask = writeStudioMask(dir, 240, 120, listOf(floatArrayOf(0.1f, 0.25f, 0.5f, 0.75f, 0.5f), floatArrayOf(0.2f, 0.5f, 0.25f)))
            val bitmap = checkNotNull(BitmapFactory.decodeFile(File(mask).path))
            try {
                assertEquals(240, bitmap.width)
                assertEquals(120, bitmap.height)
                assertEquals(Color.WHITE, bitmap.getPixel(120, 60))
                assertEquals(Color.WHITE, bitmap.getPixel(120, 30))
                assertEquals(Color.BLACK, bitmap.getPixel(30, 30))
                assertEquals(Color.BLACK, bitmap.getPixel(120, 70))
            } finally {
                bitmap.recycle()
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
