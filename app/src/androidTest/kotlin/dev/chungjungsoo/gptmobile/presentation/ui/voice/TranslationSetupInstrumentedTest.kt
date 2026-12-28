package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPair
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TranslationSetupInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun startingTranslationDoesNotRecordAndSwapKeepsTheSelectedPair() {
        var pair by mutableStateOf(VoiceTranslationPair())
        compose.setContent {
            MaterialTheme {
                if (pair.setupComplete) {
                    TranslationLanguages(pair, { pair = it }, enabled = true)
                } else {
                    TranslationSetup(pair, { pair = it }, true, {}, {}, {})
                }
            }
        }
        compose.onNodeWithTag("translation_start").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("translation_swap").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertTrue(pair.setupComplete)
            assertEquals("fr-FR", pair.baseLanguage)
            assertEquals("en-US", pair.translationLanguage)
        }
    }
}
