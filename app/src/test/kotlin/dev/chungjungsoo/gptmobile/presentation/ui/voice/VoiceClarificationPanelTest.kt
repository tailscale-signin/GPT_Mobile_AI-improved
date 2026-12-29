package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.voice.VoiceAdmissionStage
import dev.chungjungsoo.gptmobile.data.voice.VoiceAudio
import dev.chungjungsoo.gptmobile.data.voice.VoiceMessageIdentity
import dev.chungjungsoo.gptmobile.data.voice.VoiceSession
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatClarificationCard
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ReplyQuestion
import dev.chungjungsoo.gptmobile.presentation.ui.chat.actionableClarification
import dev.chungjungsoo.gptmobile.presentation.ui.chat.rememberReplyQuestion
import dev.chungjungsoo.gptmobile.presentation.ui.chat.rememberReplyQuestionEdits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VoiceClarificationPanelTest {
    @get:Rule val compose = createComposeRule()

    private val user = MessageV2(id = 1, chatId = 7, content = "Design a page", platformType = null)
    private val answer = "Which details? Select one or more:\n1. Colour\n2. Layout"
    private val reply = MessageV2(id = 2, chatId = 7, content = answer, platformType = "first", currentRunId = "run", linkedMessageId = 1)

    @Test fun explicitSendUsesTheCompletedVoiceSessionAndKeepsTypedDetails() {
        val identity = VoiceMessageIdentity(2, "run")
        val audio = object : VoiceAudio {
            var done: (() -> Unit)? = null
            override fun listen(listener: VoiceAudio.Listener) = Unit
            override fun speak(text: String, complete: () -> Unit, error: (String) -> Unit) {
                done = complete
            }
            override fun stop() = Unit
            override fun close() = Unit
        }
        val sent = mutableListOf<String>()
        val session = VoiceSession(audio, { sent.add(it) }, {}, awaitsAdmission = true, submittedRequestId = { "answer-1" })
        try {
            session.access(true, false, true)
            assertTrue(session.beginMessage(identity.key, manual = true))
            session.reply(identity.key, answer)
            do {
                val complete = requireNotNull(audio.done)
                audio.done = null
                complete()
            } while (audio.done != null)
            assertTrue(session.state.canOfferFollowUp())
            val shown = session.state
            val question = ReplyQuestion(user, reply, requireNotNull(actionableClarification(answer)), mutableStateOf(true), voice = true)
            val offer = VoiceClarification(question, {}) { session.sendFollowUp(answer, it) }
            compose.setContent {
                MaterialTheme { VoiceClarificationPanel(offer, shown, 380.dp) }
            }
            compose.onNodeWithTag("clarification_option_1").performScrollTo().performClick().assertIsOn()
            compose.onNodeWithTag("clarification_option_0").performScrollTo().performClick().assertIsOn()
            compose.onNodeWithTag("clarification_write").performClick()
            compose.onNodeWithTag("clarification_text").performTextInput("Use large labels")
            compose.onNodeWithTag("clarification_close").performClick()
            compose.onNodeWithTag("voice_question_text").assertExists()
            compose.onNodeWithTag("voice_reopen_clarification").performClick()
            compose.onNodeWithTag("clarification_option_1").assertIsOn()
            compose.runOnIdle { assertTrue(sent.isEmpty()) }
            compose.onNodeWithTag("clarification_send").performClick()
            compose.runOnIdle {
                assertEquals(listOf("For the previous question, I choose Colour, Layout\nUse large labels\n\nContinue in the language of your previous answer. Do not take external actions."), sent)
                session.admission(VoiceAdmissionStage.QUEUED, requestId = "answer-1")
                assertEquals("answer-1", session.state.submittedDraftRequestId)
                assertFalse(session.state.canAnswerTranscriptQuestion())
                session.admission(VoiceAdmissionStage.ACCEPTED, requestId = "answer-1")
                assertNull(session.state.submittedDraftRequestId)
                assertTrue(session.beginMessage("next"))
                session.reply("next", answer)
                do {
                    val complete = requireNotNull(audio.done)
                    audio.done = null
                    complete()
                } while (audio.done != null)
                assertTrue(session.state.canOfferFollowUp())
            }
        } finally {
            session.close()
        }
    }

    @Test fun settingsAndTranscriptKeepTheEditAndRetiredButtonsCannotSendOrDismissIt() {
        val shown = VoiceState(reply = answer, followUpsReady = true, replyComplete = true)
        val settings = mutableStateOf(false)
        val transcript = mutableStateOf(false)
        val sent = mutableListOf<String>()
        fun await(tag: String) {
            compose.waitUntil(5_000L) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        }
        compose.setContent {
            MaterialTheme {
                val edits = rememberReplyQuestionEdits(user, voice = true, ephemeral = true)
                if (!settings.value) {
                    if (transcript.value) {
                        val question = rememberReplyQuestion(user, reply, visible = true, voice = true, ephemeral = true, edits = edits)
                        if (question != null && question.open) {
                            ChatClarificationCard(question.prompt, 380.dp, { _, _ -> error("Unexpected send") }, { question.open = false }, input = question.input)
                        }
                    } else {
                        val question = rememberReplyQuestion(user, reply, visible = true, voice = true, ephemeral = true, edits = edits)
                        if (question != null) {
                            VoiceClarificationPanel(VoiceClarification(question, {}) { sent.add(it) }, shown, 380.dp)
                        }
                    }
                }
            }
        }
        await("clarification_card")
        compose.onNodeWithTag("clarification_option_1").performClick()
        compose.onNodeWithTag("clarification_write").performClick()
        compose.onNodeWithTag("clarification_text").performTextInput("Large labels")
        // Release the old surface's pointer only after its replacement is visible.
        compose.onNodeWithTag("clarification_send").performTouchInput { down(center) }
        compose.runOnIdle { settings.value = true }
        compose.onNodeWithTag("clarification_card").assertDoesNotExist()
        compose.runOnIdle {
            transcript.value = true
            settings.value = false
        }
        await("clarification_card")
        compose.onRoot().performTouchInput { up() }
        compose.runOnIdle { assertTrue(sent.isEmpty()) }
        compose.onNodeWithTag("clarification_option_1").assertIsOn()
        compose.onNodeWithText("Large labels").assertExists()
        compose.onNodeWithTag("clarification_close").performClick()
        compose.runOnIdle { transcript.value = false }
        await("voice_reopen_clarification")
        compose.onNodeWithTag("voice_reopen_clarification").performClick()
        compose.onNodeWithText("Large labels").assertExists()
        compose.onNodeWithTag("clarification_close").performTouchInput { down(center) }
        compose.runOnIdle { settings.value = true }
        compose.onNodeWithTag("clarification_card").assertDoesNotExist()
        compose.runOnIdle { settings.value = false }
        await("clarification_card")
        compose.onRoot().performTouchInput { up() }
        compose.onNodeWithTag("clarification_option_1").assertIsOn()
        compose.onNodeWithTag("clarification_send").performClick()
        compose.runOnIdle { assertTrue(sent.single().startsWith("For the previous question, I choose Layout\nLarge labels\n")) }
    }

    @Test fun privateVoiceAnswersAndSelectionsAreNotSavedOnRecreation() {
        val restoration = StateRestorationTester(compose)
        val shown = VoiceState(reply = answer, followUpsReady = true, replyComplete = true)
        fun awaitQuestion() {
            compose.waitUntil(5_000L) { compose.onAllNodesWithTag("clarification_card").fetchSemanticsNodes().isNotEmpty() }
        }
        restoration.setContent {
            MaterialTheme {
                val question = rememberReplyQuestion(user, reply, visible = true, voice = true, ephemeral = true)
                if (question != null) {
                    VoiceClarificationPanel(VoiceClarification(question, {}) { error("Unexpected send") }, shown, 380.dp)
                }
            }
        }
        awaitQuestion()
        compose.onNodeWithTag("clarification_option_0").performClick().assertIsOn()
        compose.onNodeWithTag("clarification_write").performClick()
        compose.onNodeWithTag("clarification_text").performTextInput("Private detail")
        restoration.emulateSavedInstanceStateRestore()
        awaitQuestion()
        compose.onNodeWithTag("clarification_option_0").assertIsOff()
        compose.onNodeWithTag("clarification_text").assertDoesNotExist()
        compose.onNodeWithTag("clarification_send").assertIsNotEnabled()
    }
}
