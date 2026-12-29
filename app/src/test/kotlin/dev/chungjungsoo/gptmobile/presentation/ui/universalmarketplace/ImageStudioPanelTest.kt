package dev.chungjungsoo.gptmobile.presentation.ui.universalmarketplace

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioForm
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioLaunch
import dev.chungjungsoo.gptmobile.studio.ImageStudioModels
import dev.chungjungsoo.gptmobile.studio.StudioDefaults
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.StudioQuality
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w390dp-h844dp-mdpi")
class ImageStudioPanelTest {
    @get:Rule val compose = createComposeRule()

    private val context get() = RuntimeEnvironment.getApplication()
    private lateinit var original: StudioDefaults
    private val launches = mutableListOf<StudioLaunch>()

    @Before
    fun showInstalledEngine() {
        original = runBlocking(Dispatchers.IO) { StudioPreferences.read(context) }
        val local = StudioForm(route = StudioRoute.DEVICE, key = "DEVICE///device-sd", seed = "7", steps = "25", style = "Ink")
        runBlocking { StudioPreferences.update(context) { it.copy(imageEnabled = true, image = local) } }
        val model = File(context.noBackupFilesDir, "image-studio/models/model.gguf")
        model.parentFile!!.mkdirs()
        model.writeBytes(ByteArray(128))
        compose.setContent { MaterialTheme { ImageStudioPanelContent { launches.add(it) } } }
        waitFor("Delete model")
    }

    @After
    fun restoreSettings() {
        runBlocking { StudioPreferences.update(context) { original } }
        ImageStudioModels.remove(context)
    }

    private fun waitFor(label: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun shortcutOpensOneStudioDraftWithCurrentSettingsAndNoRemoteFallback() {
        val open = compose.onNodeWithText("Open Image Studio on device")
        compose.onNodeWithText("Generate image").assertDoesNotExist()
        open.performClick()
        assertEquals(StudioPreferences.read(context).image, launches.single().initialForm)

        val remote = StudioForm(route = StudioRoute.OPENROUTER, key = "OPENROUTER/user/host/photo", quality = StudioQuality.PRO, negative = "haze", seed = "19")
        runBlocking { StudioPreferences.update(context) { it.copy(image = remote) } }
        val saved = StudioPreferences.read(context)
        open.performClick()
        assertEquals(2, launches.size)
        assertEquals(saved.image.copy(route = StudioRoute.DEVICE, key = null), launches.last().initialForm)
        assertEquals(saved, StudioPreferences.read(context))
    }

    @Test
    fun disablingStudioStillAllowsManagingTheInstalledCopy() {
        runBlocking { StudioPreferences.update(context) { it.copy(imageEnabled = false) } }
        compose.onNodeWithText("Open Image Studio on device").assertDoesNotExist()
        compose.onNodeWithText("Replace model").assertIsEnabled()
        compose.onNodeWithText("Delete model").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Delete model").performClick()
        compose.onNodeWithText("Delete").performClick()
        waitFor("Import model")
        assertNull(ImageStudioModels.model(context))
        assertEquals(0, launches.size)
    }
}
