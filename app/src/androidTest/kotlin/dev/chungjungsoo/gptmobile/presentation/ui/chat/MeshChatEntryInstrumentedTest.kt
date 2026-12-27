package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.presentation.common.GlassBackdropHost
import dev.chungjungsoo.gptmobile.presentation.ui.main.MainActivity
import dev.chungjungsoo.gptmobile.presentation.ui.main.MainViewModel
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshSession
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceChatDestinations
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceMessageControls
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceTranscriptScreen
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Exercises the real chat and Hilt session. No account, repository credentials or engine are needed. */
class MeshChatEntryInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun single() = exercise(NewChatType.SINGLE)

    @Test fun multi() = exercise(NewChatType.MULTI_CHAT)

    @Test fun combined() = exercise(NewChatType.COMBINED)

    @Test fun research() = exercise(NewChatType.RESEARCH)

    @Test fun researchLanding() = exercise(NewChatType.RESEARCH, landing = true)

    @Test fun github() = exercise(NewChatType.GITHUB)

    @Test fun gateway() = exercise(NewChatType.SINGLE, gateway = true)

    @Test fun privateChat() = exercise(NewChatType.SINGLE, privateChat = true)

    @Test fun voiceTranscript() = exercise(NewChatType.SINGLE, voice = true)

    private fun exercise(type: NewChatType, gateway: Boolean = false, privateChat: Boolean = false, voice: Boolean = false, landing: Boolean = false) {
        val profiles = List(if (type.isCountValid(1)) 1 else 2) {
            PlatformV2(name = "Offline fixture $it", model = "fixture-$it", apiUrl = "https://mesh.invalid/v1")
        }
        val mode = if (gateway) ConversationMode.GATEWAY else type.executionMode(profiles.size)
        val ready = AtomicReference<Pair<ChatViewModel, MeshSession>>()
        val main = compose.runOnIdle { ViewModelProvider(compose.activity)[MainViewModel::class.java] }
        compose.waitUntil(30000) { main.isReady.value }
        compose.waitForIdle()
        // Retain the application's Hilt owner, replacing only the navigation destination.
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    GlassBackdropHost {
                        NavHost(rememberNavController(), startDestination = "mesh-fixture") {
                            composable(
                                route = "mesh-fixture",
                                arguments = listOf(
                                    navArgument("chatRoomId") {
                                        this.type = NavType.IntType
                                        defaultValue = 0
                                    },
                                    navArgument("enabledPlatforms") {
                                        this.type = NavType.StringType
                                        defaultValue = profiles.joinToString(",") { it.uid }
                                    },
                                    navArgument("conversationMode") {
                                        this.type = NavType.StringType
                                        defaultValue = mode
                                    },
                                    navArgument("emptyDraftPrivate") {
                                        this.type = NavType.BoolType
                                        defaultValue = privateChat
                                    }
                                )
                            ) {
                                val model = hiltViewModel<ChatViewModel>()
                                val mesh = hiltViewModel<MeshSession>(key = "mesh-chat-" + System.identityHashCode(model))
                                var configured by remember { mutableStateOf(false) }
                                LaunchedEffect(model) {
                                    model.isLoaded.first { it }
                                    configure(model, profiles, type)
                                    if (landing) {
                                        // Present this empty draft as a research room without changing saved settings.
                                        val offline = model.featureSettings.value.copy(researchChatIds = setOf(model.chatRoom.value.id))
                                        ChatViewModel::class.java.getDeclaredField("featureSettings").apply { isAccessible = true }
                                            .set(model, MutableStateFlow(offline))
                                    }
                                    configured = true
                                    ready.set(model to mesh)
                                }
                                if (configured) {
                                    if (voice) Transcript(model) else ChatScreen(chatViewModel = model, onBackAction = {})
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.waitUntil(30000) { ready.get()?.second?.privateMode == privateChat }
        val (model, mesh) = checkNotNull(ready.get())
        if (voice) compose.onNodeWithTag("voice_chat_transcript").assertIsDisplayed()
        if (landing) compose.onNodeWithTag("research_launcher").assertExists()
        compose.onNodeWithTag("mesh.open").assertDoesNotExist()
        compose.onNodeWithTag("chat_attach").assertIsEnabled().performClick()
        compose.onNodeWithText("3D Studio Alpha").performClick()
        compose.onNodeWithTag("mesh.studio").assertIsDisplayed()
        withinStudio("Import GLB").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(mode, model.chatRoom.value.conversationMode)
            assertEquals(profiles.map { it.uid }, model.activePlatformUids.value)
            assertEquals(type == NewChatType.GITHUB, model.chatToolConfig.value.github != null)
            assertEquals(type == NewChatType.RESEARCH, model.chatToolConfig.value.research?.researchToggle == true)
            assertNull(mesh.draft)
        }
        closeStudio()
        val input = compose.onNodeWithTag("chat_message_input")
        input.performTextReplacement("A short question")
        compose.onNodeWithTag("mesh.open").assertDoesNotExist()
        val hint = "A low-poly game asset"
        input.performTextReplacement(hint)
        compose.onNodeWithTag("mesh.open").assertIsDisplayed().performClick()
        verifyReview(mesh, hint, hint, privateChat)
        closeStudio()
        val command = "/3d brass camera"
        input.performTextReplacement(command)
        if (landing) {
            compose.onNodeWithTag("research_start").assertIsEnabled().performScrollTo().performClick()
        } else {
            compose.onNodeWithTag("chat_send").assertIsEnabled().performClick()
        }
        verifyReview(mesh, command, "brass camera", privateChat)
        closeStudio()
        compose.runOnIdle {
            assertEquals(command, model.question.text.toString())
            assertEquals(0, model.chatRoom.value.id)
            assertTrue(model.sendPreparation.value.isEmpty())
            assertTrue(model.groupedMessages.value.userMessages.isEmpty())
            assertEquals(0, model.queuedPromptCount.value)
            assertFalse(mesh.busy)
            assertNull(mesh.draft)
            assertTrue(mesh.records.value.none { it.title == hint || it.title == "brass camera" })
        }
    }

    private fun withinStudio(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(hasTestTag("mesh.studio")))

    private fun closeStudio() {
        withinStudio("Close").performClick()
        compose.onNodeWithTag("mesh.studio").assertDoesNotExist()
    }

    private fun verifyReview(mesh: MeshSession, original: String, prompt: String, privateChat: Boolean) {
        compose.onNodeWithTag("mesh.studio").assertIsDisplayed()
        compose.onNodeWithTag("mesh.submit").assertDoesNotExist()
        if (privateChat) {
            withinStudio("Create").assertDoesNotExist()
            compose.onNodeWithTag("mesh.gateway").assertDoesNotExist()
            compose.onNodeWithTag("mesh.cloud").assertDoesNotExist()
            compose.onNodeWithText("On-device viewing only", substring = true).assertExists()
        } else {
            withinStudio(prompt).assertExists()
            compose.onNodeWithTag("mesh.gateway").assertExists()
            compose.onNodeWithTag("mesh.cloud").assertExists()
        }
        compose.runOnIdle {
            assertEquals(privateChat, mesh.privateMode)
            assertNull(mesh.engine)
            assertFalse(mesh.busy)
            if (privateChat) {
                assertNull(mesh.draft)
            } else {
                assertEquals(original, mesh.draft?.original)
                assertEquals(prompt, mesh.draft?.text)
            }
        }
    }

    private fun configure(model: ChatViewModel, profiles: List<PlatformV2>, type: NewChatType) {
        // Only seed offline inputs in this non-minified test. Do not edit persisted accounts or dispatch tools.
        model.seed("_platformsInApp", profiles)
        model.seed("_enabledPlatformsInApp", profiles)
        model.seed("_chatPlatformModels", profiles.associate { it.uid to it.model })
        if (type == NewChatType.GITHUB) {
            val workspace = GitHubConversationContext("offline", "fixture", "example", "main", "a".repeat(40), profiles.single().uid)
            model.seed("_chatToolConfig", model.chatToolConfig.value.copy(github = workspace))
        }
        if (type == NewChatType.RESEARCH) {
            model.setConversationResearch(MultiSearchResearchSelection(researchToggle = true, depth = 2))
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> ChatViewModel.seed(name: String, value: T) {
        val field = ChatViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        (field.get(this) as MutableStateFlow<T>).value = value
    }

    @Composable
    private fun Transcript(model: ChatViewModel) {
        VoiceTranscriptScreen(
            model = model,
            profileName = "Offline fixture",
            status = "Paused",
            session = VoiceState(),
            captions = false,
            controls = VoiceMessageControls(null, VoicePhase.PAUSED, true, { _, _ -> }, {}, {}),
            spokenReplies = false,
            changeSpokenReplies = {},
            showVoice = {},
            microphone = {},
            settings = {},
            end = {},
            destinations = VoiceChatDestinations({}, {}, {}, { _, _ -> }),
            bottomInteractionContent = null
        )
    }
}
