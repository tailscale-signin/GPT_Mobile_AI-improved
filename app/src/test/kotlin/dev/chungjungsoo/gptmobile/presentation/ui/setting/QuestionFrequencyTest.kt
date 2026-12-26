package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.FeatureSettingsJson
import dev.chungjungsoo.gptmobile.data.model.QuestionFrequency
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class QuestionFrequencyTest {
    @get:Rule val compose = createComposeRule()

    @Test fun selectionRoundTripsAndOnlyChangesOptionalClarificationPolicy() {
        var stored = """{"retained":"yes"}"""
        val current = mutableStateOf(FeatureSettingsJson.decode(stored))
        assertEquals(QuestionFrequency.MORE, AppFeatureSettings().questionFrequency)
        compose.setContent {
            MaterialTheme {
                QuestionFrequencyPanel(current.value.questionFrequency) {
                    val previous = current.value
                    stored = FeatureSettingsJson.merge(stored, previous, previous.copy(questionFrequency = it))
                    current.value = FeatureSettingsJson.decode(stored)
                }
            }
        }
        compose.onNodeWithTag("questions_MORE").assertIsSelected()
        QuestionFrequency.entries.forEach { frequency ->
            compose.onNodeWithTag("questions_${frequency.name}").performClick().assertIsSelected()
            compose.runOnIdle {
                val restored = FeatureSettingsJson.decode(stored)
                assertEquals(frequency, restored.questionFrequency)
                assertTrue(stored.contains("retained"))
                assertTrue(restored.questionFrequency.instruction().contains("Required approvals always apply"))
            }
        }
        assertTrue(QuestionFrequency.MORE.instruction().contains("unresolved preferences"))
        assertTrue(QuestionFrequency.FEWER.instruction().contains("Skip optional questions"))
    }
}
