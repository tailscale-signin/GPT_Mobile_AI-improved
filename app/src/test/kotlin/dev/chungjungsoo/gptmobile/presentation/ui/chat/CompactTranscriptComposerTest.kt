package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceTranscriptToolbar
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CompactTranscriptComposerTest {
    @get:Rule val compose = createComposeRule()

    @Test fun compactVoiceToolbarAndInlineEditorKeepTheirOwnActions() {
        val height = mutableStateOf(56.dp)
        val read = mutableStateOf(true)
        var voice = 0
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f),
                LocalComposerEditing provides ComposerEditingState(focused = true, imeVisible = true)
            ) {
                MaterialTheme {
                    Column(Modifier.width(320.dp)) {
                        VoiceTranscriptToolbar("AI", read.value, { read.value = it }, { voice++ }, {}, {}, compact = true)
                        Box(Modifier.fillMaxWidth().height(height.value)) {
                            AdaptiveComposerLayout(
                                progress = 1f,
                                text = "Preview a menu",
                                textStyle = MaterialTheme.typography.bodyLarge,
                                maxHeight = 180.dp,
                                attachmentsEnabled = true,
                                editor = { Text("Preview", Modifier.testTag("editor")) },
                                actions = {
                                    ChatComposerActionRow({}, { Text("Go", Modifier.testTag("send")) }) {
                                        if (LocalComposerEditing.current.showEffort) Text("Pro", Modifier.testTag("effort"))
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("voice_transcript_show_voice").assertIsDisplayed().performClick()
        compose.onNodeWithTag("voice_chat_auto_read").assertIsDisplayed().performClick().assertIsOff()
        compose.onNodeWithTag("voice_transcript_settings").assertIsDisplayed()
        compose.onNodeWithTag("voice_transcript_back").assertIsDisplayed()
        compose.onNodeWithTag("editor").assertIsDisplayed()
        compose.onNodeWithTag("send").assertIsDisplayed()
        compose.onNodeWithTag("effort").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, voice)
            height.value = 180.dp
        }
        compose.onNodeWithTag("effort").assertIsDisplayed()
        compose.onNodeWithTag("editor").assertIsDisplayed()
    }
}
