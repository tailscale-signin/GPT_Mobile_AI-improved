package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import dev.chungjungsoo.gptmobile.data.voice.VoiceInstallState
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import java.io.File
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VoiceSettingsPreviewTest {
    @get:Rule val compose = createComposeRule()

    @Test fun settingsTabsRenderInLightAndDarkWithLargeText() {
        var dark by mutableStateOf(false)
        var fontScale by mutableStateOf(1f)
        compose.setContent {
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalContentColor provides Color.Magenta, LocalDensity provides Density(density.density, fontScale)) { VoiceSettingsTestContent() }
            }
        }
        for (theme in listOf("light", "dark")) {
            compose.runOnIdle { dark = theme == "dark" }
            for (tab in VoiceSettingsTab.entries) {
                compose.onNodeWithTag("voice_settings_tab_${tab.name.lowercase()}").performClick().assertIsDisplayed()
                capture("settings-$theme-${tab.name.lowercase()}")
            }
        }
        compose.runOnIdle { fontScale = 1.5f }
        compose.onNodeWithTag("voice_settings_tab_languages").performClick().assertIsDisplayed()
        compose.onNodeWithText("Languages").assertIsDisplayed()
        capture("settings-dark-languages-large-text")
    }

    @Test fun translationCountryFollowsTheAppLanguageWhileTheScreenIsOpen() {
        var displayLocale by mutableStateOf(Locale.ENGLISH)
        compose.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply { setLocale(displayLocale) }
            CompositionLocalProvider(LocalConfiguration provides configuration) {
                Text(languageName("de-DE", region = true))
            }
        }
        compose.onNodeWithText("Deutsch · Germany").assertIsDisplayed()
        compose.runOnIdle { displayLocale = Locale.FRENCH }
        compose.onNodeWithText("Deutsch · Allemagne").assertIsDisplayed()
        compose.onNodeWithText("Deutsch · Germany").assertDoesNotExist()
    }

    @Test fun languageChooserRendersReadableTextInBothThemes() {
        var dark by mutableStateOf(false)
        compose.setContent {
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                CompositionLocalProvider(LocalContentColor provides Color.Magenta) {
                    VoiceEntryScreen(
                        state = VoiceEntryState(loaded = true),
                        origin = Offset.Unspecified,
                        select = {},
                        start = {},
                        back = {},
                        settings = {},
                        modelsReady = false,
                        introduction = VoiceIntroductionProgress(),
                        setup = {
                            VoiceLanguageSetup(null, null, null, VoiceInstallState(), false, false, null, {}, {}, {}, {}, plans = VoiceSetupPreset.entries.associateWith { it.plan(VoiceRecognitionCompute.CPU) })
                        }
                    )
                }
            }
        }
        compose.onNodeWithText("Choose language support").assertIsDisplayed()
        capture("language-light")
        compose.runOnIdle { dark = true }
        compose.onNodeWithText("Choose language support").assertIsDisplayed()
        capture("language-dark")
    }

    private fun capture(name: String) {
        val directory = System.getProperty("voice.screenshots") ?: return
        compose.onRoot().captureToImage().asAndroidBitmap().let { bitmap ->
            val file = File(directory, "$name.png")
            file.parentFile?.mkdirs()
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }
    }
}
