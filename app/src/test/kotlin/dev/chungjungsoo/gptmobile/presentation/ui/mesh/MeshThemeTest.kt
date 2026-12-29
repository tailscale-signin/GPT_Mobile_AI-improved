package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import dev.chungjungsoo.gptmobile.data.dto.NexusPalettes
import dev.chungjungsoo.gptmobile.data.model.DynamicTheme
import dev.chungjungsoo.gptmobile.presentation.common.AppSceneBackground
import dev.chungjungsoo.gptmobile.presentation.theme.resolveThemeColorScheme
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MeshThemeTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun transparentAppSceneDoesNotLeakIntoAnyStudioPage() {
        val jobs = MeshJobs({ error("No disk access") }, {}, { error("No connection") }, { _, _ -> error("No job") }, {}, {})
        val session = MeshSession(ApplicationProvider.getApplicationContext(), jobs)
        val theme = mutableStateOf(NexusPalettes.dark.first())
        compose.runOnUiThread { session.review(MeshDraft("Camera"), MeshReview.STUDIO) }
        try {
            compose.setContent {
                val scheme = resolveThemeColorScheme(DynamicTheme.OFF, true, null, theme.value.palette)
                MaterialTheme(colorScheme = scheme) {
                    AppSceneBackground { MeshStudio(session) }
                }
            }
            // Sample the blank margin of the shared toolbar, outside the badge and title.
            fun checkCanvas() {
                for (profile in NexusPalettes.profiles) {
                    compose.runOnIdle { theme.value = profile }
                    val pixels = compose.onNodeWithTag("mesh.studio").captureToImage().toPixelMap()
                    assertEquals(profile.name, Color(profile.palette.background), pixels[3, 10])
                }
            }
            checkCanvas()
            compose.onNodeWithTag("mesh.mode.MULTI").performScrollTo().performClick()
            checkCanvas()
            compose.onNodeWithTag("mesh.library").performClick()
            checkCanvas()
        } finally {
            compose.runOnUiThread {
                session.dismiss()
                session.viewModelScope.cancel()
            }
        }
    }
}
