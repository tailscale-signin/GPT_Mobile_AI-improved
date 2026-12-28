package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.net.Uri
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dagger.hilt.android.EntryPointAccessors
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.voice.VoiceAudio
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceSession
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.presentation.StartupDependencies
import dev.chungjungsoo.gptmobile.presentation.common.GlassBackdropHost
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshDraft
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshSession
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceChatDestinations
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceMessageControls
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceTranscriptScreen
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.meshOps
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Exercises the real chat and Hilt session. No account, repository credentials or engine are needed. */
class MeshChatEntryInstrumentedTest {
    // Shared androidTest also compiles against nativeSmoke. Only debug installs this Hilt host.
    @get:Rule val compose = createAndroidComposeRule(
        Class.forName("dev.chungjungsoo.gptmobile.presentation.ui.chat.MeshChatFixtureActivity").asSubclass(ComponentActivity::class.java)
    )
    private var pausedForStudio = false
    private val fixtureProfileIds = mutableSetOf<String>()
    private lateinit var settings: SettingRepository
    private var previousTripo: Boolean? = null

    @After
    fun removeFixtureProfiles() {
        if (fixtureProfileIds.isEmpty()) return
        runBlocking {
            settings.fetchPlatformV2s().filter { it.uid in fixtureProfileIds }.forEach { settings.deletePlatformV2(it) }
            settings.mutateFeatureSettings { state ->
                previousTripo?.let { state.withToolPluginEnabled(ToolPluginId.TRIPO, it) }
                    ?: state.copy(toolPluginStates = state.toolPluginStates - ToolPluginId.TRIPO)
            }
        }
    }

    @Test fun delayedTranscriptCannotAcquireStudiosFromAPoppedEntry() {
        lateinit var controller: NavHostController
        lateinit var removed: NavBackStackEntry
        lateinit var model: ChatViewModel
        var replay by mutableStateOf(false)
        var replayComposed = false
        compose.setContent {
            val navigation = rememberNavController()
            SideEffect { controller = navigation }
            NavHost(navigation, startDestination = "rooms") {
                composable("rooms") {}
                composable(
                    "draft",
                    arguments = listOf(
                        navArgument("chatRoomId") {
                            type = NavType.IntType
                            defaultValue = 0
                        },
                        navArgument("enabledPlatforms") {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                        navArgument("startup") {
                            type = NavType.BoolType
                            defaultValue = true
                        }
                    )
                ) { entry ->
                    val owner = chatViewModelOwner(entry) ?: return@composable
                    val chat = hiltViewModel<ChatViewModel>(owner)
                    SideEffect {
                        removed = entry
                        model = chat
                    }
                }
            }
            if (replay) {
                // Reproduce a retained transcript with an explicit model but a retired store.
                CompositionLocalProvider(LocalViewModelStoreOwner provides removed) {
                    ChatScreen(chatViewModel = model, onBackAction = {})
                    SideEffect { replayComposed = true }
                }
            }
        }
        compose.runOnIdle { controller.navigate("draft") }
        compose.runOnIdle { assertTrue(controller.popBackStack()) }
        compose.runOnIdle {
            assertEquals(Lifecycle.State.DESTROYED, removed.lifecycle.currentState)
            replay = true
        }
        compose.runOnIdle { assertTrue(replayComposed) }
    }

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
        fun checkpoint(phase: String) {
            Log.i("MeshAcceptance", "$type gateway=$gateway private=$privateChat voice=$voice landing=$landing: $phase")
        }
        checkpoint("test body entered")
        val profiles = List(if (type.isCountValid(1)) 1 else 2) {
            PlatformV2(name = "Offline fixture $it", model = "fixture-$it", apiUrl = "https://mesh.invalid/v1")
        }
        settings = EntryPointAccessors.fromApplication(compose.activity.applicationContext, StartupDependencies::class.java).settingRepository()
        // ChatScreen refreshes profiles on resume. Register the offline profiles in the same
        // store used for that refresh so the real composer remains enabled after it mounts.
        fixtureProfileIds.addAll(profiles.map { it.uid })
        runBlocking {
            previousTripo = settings.getFeatureSettings().toolPluginStates[ToolPluginId.TRIPO]
            settings.mutateFeatureSettings { it.withToolPluginEnabled(ToolPluginId.TRIPO, true) }
            profiles.forEach { settings.addPlatformV2(it) }
            assertEquals(fixtureProfileIds, settings.fetchPlatformV2s().filter { it.enabled && it.uid in fixtureProfileIds }.map { it.uid }.toSet())
        }
        val mode = if (gateway) ConversationMode.GATEWAY else type.executionMode(profiles.size)
        val ready = AtomicReference<Pair<ChatViewModel, MeshSession>>()
        val scenario = mutableStateOf<MeshStageScenario?>(null)
        // Install the real chat on an empty activity. Replacing the launcher composition can
        // cancel its first-draw splash release while the test is waiting for Compose to idle.
        compose.setContent {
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
                                if (voice) Transcript(model, mesh) else ChatScreen(chatViewModel = model, onBackAction = {})
                                scenario.value?.Panel()
                            }
                        }
                    }
                }
            }
        }
        checkpoint("Hilt chat fixture mounted")
        // The model loads the saved fixture profiles before the composer enters composition.
        compose.waitUntil(30000) {
            ready.get()?.second?.privateMode == privateChat &&
                compose.onAllNodes(hasTestTag("chat_attach")).fetchSemanticsNodes().isNotEmpty()
        }
        val (model, mesh) = checkNotNull(ready.get())
        checkpoint("chat composer ready")
        val githubToggle = compose.onNodeWithTag("github_chat_header_toggle")
        if (type == NewChatType.GITHUB) {
            val header = compose.onNodeWithTag("chat_header_toggle")
            val options = compose.onNodeWithTag("chat_options")
            header.assertDoesNotExist()
            options.assertDoesNotExist()
            githubToggle.assertIsDisplayed().performClick()
            githubToggle.assertDoesNotExist()
            options.assertIsDisplayed().assertIsEnabled()
            header.assertIsDisplayed().performClick()
            header.assertDoesNotExist()
            options.assertDoesNotExist()
            githubToggle.assertIsDisplayed()
        } else {
            githubToggle.assertDoesNotExist()
        }
        fun checkWorkspace() {
            compose.onNodeWithTag("mesh.studio").assertIsDisplayed()
            withinStudio("3D Studio").assertExists()
            withinStudio("Library").assertIsEnabled()
            if (privateChat) withinStudio("Create").assertDoesNotExist() else withinStudio("Create").assertIsEnabled()
            if (voice) {
                compose.runOnIdle {
                    assertTrue("Opening 3D Studio must pause voice capture", pausedForStudio)
                    pausedForStudio = false
                }
            }
        }
        if (voice) compose.onNodeWithTag("voice_chat_transcript").assertIsDisplayed()
        if (landing) compose.onNodeWithTag("research_launcher").assertExists()
        compose.onNodeWithTag("mesh.open").assertDoesNotExist()
        // On the compact, large-font emulator the Research form can be taller than the window.
        val attach = compose.onNodeWithTag("chat_attach")
        if (landing) attach.performScrollTo()
        attach.assertIsEnabled().performClick()
        compose.onNodeWithText("3D Studio Alpha").performClick()
        checkWorkspace()
        // The private library pins import at the bottom. Create keeps it in a scrollable tab row.
        val importAction = compose.onNodeWithTag("mesh.import")
        if (!privateChat) importAction.performScrollTo()
        importAction.assertIsDisplayed().assertIsEnabled()
        if (privateChat) {
            compose.onNodeWithTag("mesh.review").assertDoesNotExist()
            compose.onNodeWithTag("mesh.gallery").assertIsDisplayed()
        } else {
            compose.onNodeWithTag("mesh.prompt").assertExists()
            compose.onNodeWithTag("mesh.review").assertIsNotEnabled()
        }
        compose.runOnIdle {
            assertEquals(mode, model.chatRoom.value.conversationMode)
            assertEquals(profiles.map { it.uid }, model.activePlatformUids.value)
            assertEquals(type == NewChatType.GITHUB, model.chatToolConfig.value.github != null)
            assertEquals(type == NewChatType.RESEARCH, model.chatToolConfig.value.research?.researchToggle == true)
            if (privateChat) {
                assertNull(mesh.draft)
            } else {
                assertEquals(MeshDraft(options = mesh.composerOptions), mesh.draft)
                assertNull(mesh.engine)
                assertFalse(mesh.cloudEnabled)
            }
        }
        checkpoint("Studio opened")
        inspectImportedModel(model, mesh, privateChat)
        checkpoint("local import verified")
        closeStudio()
        val input = compose.onNodeWithTag("chat_message_input")
        input.performTextReplacement("A short question")
        compose.onNodeWithTag("mesh.open").assertDoesNotExist()
        val hint = "A low-poly game asset"
        input.performTextReplacement(hint)
        val shortcut = compose.onNodeWithTag("mesh.open")
        if (landing) {
            // Reveal the whole row in the IME viewport, including the larger options button.
            compose.onNodeWithTag("research_composer_actions").performScrollTo().assertIsDisplayed()
            shortcut.assertIsDisplayed().assertWidthIsAtLeast(44.dp)
            compose.onNodeWithTag("research_templates").assertIsDisplayed()
            compose.onNodeWithTag("research_options").assertIsDisplayed().assertWidthIsAtLeast(44.dp)
        }
        shortcut.assertIsDisplayed().performClick()
        fun popup() {
            compose.waitUntil(10000) { compose.onAllNodes(hasTestTag("mesh.quick.panel")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("mesh.quick.panel").assertIsDisplayed()
            compose.onNodeWithTag("mesh.studio").assertDoesNotExist()
            compose.runOnIdle {
                assertFalse(mesh.cloudEnabled)
                assertFalse(mesh.busy)
                assertNull(mesh.draft)
                assertEquals(hint, model.question.text.toString())
            }
        }
        popup()
        if (privateChat) {
            for (tag in listOf("faces.50000", "texture.2048", "pbr", "gateway", "cloud", "tripo")) {
                compose.onNodeWithTag("mesh.quick.$tag").assertDoesNotExist()
            }
        } else {
            for (tag in listOf("faces.50000", "texture.2048", "pbr")) {
                compose.onNodeWithTag("mesh.quick.$tag").performScrollTo().performClick()
            }
        }
        compose.onNodeWithTag("mesh.quick.done").performClick()
        compose.waitUntil(10000) { compose.onAllNodes(hasTestTag("mesh.quick.panel")).fetchSemanticsNodes().isEmpty() }
        shortcut.performClick()
        popup()
        if (!privateChat) {
            compose.onNodeWithTag("mesh.quick.faces.50000").assertIsSelected()
            compose.onNodeWithTag("mesh.quick.texture.2048").assertIsSelected()
            compose.onNodeWithTag("mesh.quick.pbr").assertIsOff()
            compose.onNodeWithTag("mesh.quick.tripo").assertExists()
        }
        compose.onNodeWithTag("mesh.quick.review").performScrollTo().performClick()
        checkWorkspace()
        checkpoint("quick popup reopened and transferred")
        verifyReview(mesh, hint, hint, privateChat)
        if (!privateChat) {
            compose.runOnIdle {
                val options = requireNotNull(mesh.draft).options
                assertEquals(50000, options.faces)
                assertEquals(2048, options.texture)
                assertFalse(options.pbr)
            }
        }
        closeStudio()
        val command = if (landing) "/3D\nbrass camera" else "/3d brass camera"
        input.performTextReplacement(command)
        if (landing) {
            compose.onNodeWithTag("research_start").assertIsDisplayed().assertIsEnabled().performClick()
        } else {
            compose.onNodeWithTag("chat_send").assertIsEnabled().performClick()
        }
        checkWorkspace()
        verifyReview(mesh, command, "brass camera", privateChat)
        val stages = compose.runOnIdle {
            // Keep the exact mode and creation time without writing a fixture chat to Room.
            MeshStageScenario(compose.activity.applicationContext, model.chatRoom.value.copy(id = 321), mesh.draft, mesh.afterTurn, triangle())
        }
        closeStudio()
        checkpoint("command review verified; starting offline stages")
        try {
            compose.runOnIdle { scenario.value = stages }
            stages.run(compose, privateChat)
        } finally {
            compose.runOnUiThread { scenario.value = null }
            compose.waitForIdle()
            stages.dispose()
        }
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
        checkpoint("all assertions passed")
    }

    /** Use the real import callback with the unpersisted room. No system picker or remote engine required. */
    private fun inspectImportedModel(model: ChatViewModel, mesh: MeshSession, privateChat: Boolean) {
        compose.waitUntil(10000) {
            compose.waitForIdle()
            mesh.store != null
        }
        val source = File.createTempFile("chat-studio-", ".glb", compose.activity.cacheDir)
        val imported = AtomicReference<MeshRecord>()
        try {
            source.writeBytes(triangle())
            compose.runOnIdle {
                mesh.importFile(Uri.fromFile(source), owner = { model.chatRoom.value }) { row, _ -> imported.set(row) }
            }
            compose.waitUntil(15000) {
                compose.waitForIdle()
                !mesh.busy && (mesh.error != null || imported.get()?.let { record -> mesh.records.value.any { it.id == record.id } } == true)
            }
            val row = checkNotNull(imported.get()) { "Import failed: ${mesh.error}" }
            assertEquals(model.chatRoom.value.id, row.roomId)
            assertEquals(model.chatRoom.value.createdAt, row.roomCreated)
            compose.onNodeWithText("Imported on device", substring = true).assertExists()
            // Decoding inserts controls above the tools. Let the preview or explicit ES fallback
            // replace its loading placeholder before scrolling to a tool.
            val loaded = hasTestTag("mesh.view.Front") or hasText("3D preview requires OpenGL ES", substring = true)
            compose.waitUntil(10000) { compose.onAllNodes(loaded).fetchSemanticsNodes().isNotEmpty() }
            for (action in listOf("mesh.save", "mesh.share")) {
                val button = compose.onNodeWithTag(action)
                if (privateChat) button.assertDoesNotExist() else button.assertIsEnabled()
            }
            for (operation in meshOps.keys - setOf("generate", "smoke")) {
                val button = compose.onNodeWithTag("mesh.tool.$operation")
                if (privateChat) button.assertDoesNotExist() else button.assertIsEnabled()
            }
            if (!privateChat) {
                compose.onNodeWithTag("mesh.tool.render").performScrollTo().performClick()
                compose.onNodeWithTag("mesh.gateway").assertIsEnabled()
                compose.onNodeWithTag("mesh.cloud").assertDoesNotExist()
                compose.onNodeWithTag("mesh.tripo").assertDoesNotExist()
                compose.onNodeWithTag("mesh.submit").assertDoesNotExist()
                compose.runOnIdle {
                    assertEquals("render", mesh.draft?.operation)
                    assertEquals(row.id, mesh.draft?.source?.id)
                    assertNull(mesh.engine)
                }
            }
        } finally {
            source.delete()
            imported.get()?.let { row ->
                compose.runOnIdle { mesh.remove(row) }
                compose.waitUntil(10000) {
                    compose.waitForIdle()
                    !mesh.busy && mesh.records.value.none { it.id == row.id }
                }
            }
        }
    }

    private fun triangle(): ByteArray {
        val json = """
            {"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[0]}],"nodes":[{"mesh":0}],
             "meshes":[{"primitives":[{"attributes":{"POSITION":0}}]}],
             "buffers":[{"byteLength":36}],"bufferViews":[{"buffer":0,"byteLength":36}],
             "accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3","min":[0,0,0],"max":[1,1,0]}]}
        """.trimIndent()
        val padded = json.padEnd((json.length + 3) / 4 * 4).toByteArray()
        return ByteBuffer.allocate(28 + padded.size + 36).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x46546C67).putInt(2).putInt(capacity())
            putInt(padded.size).putInt(0x4E4F534A).put(padded)
            putInt(36).putInt(0x004E4942)
            floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f).forEach { putFloat(it) }
        }.array()
    }

    private fun withinStudio(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(hasTestTag("mesh.studio")))

    private fun closeStudio() {
        compose.onNodeWithTag("mesh.close").assertIsDisplayed().assertIsEnabled().performClick()
        compose.onNodeWithTag("mesh.studio").assertDoesNotExist()
    }

    private fun verifyReview(mesh: MeshSession, original: String, prompt: String, privateChat: Boolean) {
        compose.onNodeWithTag("mesh.submit").assertDoesNotExist()
        if (privateChat) {
            compose.onNodeWithTag("mesh.gateway").assertDoesNotExist()
            compose.onNodeWithTag("mesh.cloud").assertDoesNotExist()
            compose.onNodeWithTag("mesh.tripo").assertDoesNotExist()
            compose.onNodeWithText("On-device viewing only", substring = true).assertExists()
        } else {
            withinStudio(prompt).assertExists()
            compose.onNodeWithTag("mesh.review").assertIsDisplayed().assertIsEnabled().performClick()
            compose.onNodeWithTag("mesh.submit").assertDoesNotExist()
            compose.onNodeWithTag("mesh.gateway").assertExists()
            compose.onNodeWithTag("mesh.cloud").assertExists()
            compose.onNodeWithTag("mesh.tripo").assertExists()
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
        // Keep chat-specific setup on the draft without writing a conversation.
        assertTrue(profiles.all { configured -> model.enabledPlatformsInApp.value.any { it.uid == configured.uid } })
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

    // The Studio fixture must never start audio or submit a transcript.
    private object OfflineAudio : VoiceAudio {
        override fun listen(listener: VoiceAudio.Listener) {
            throw AssertionError("Unexpected microphone capture")
        }

        override fun speak(text: String, complete: () -> Unit, error: (String) -> Unit) {
            throw AssertionError("Unexpected speech")
        }

        override fun stop() = Unit
        override fun close() = Unit
    }

    @Composable
    private fun Transcript(model: ChatViewModel, mesh: MeshSession) {
        val engine = remember { VoiceSession(OfflineAudio, submit = { false }, changed = {}) }
        VoiceTranscriptScreen(
            model = model,
            engine = engine,
            translate = {},
            canRecord = false,
            enterDictation = {},
            profileName = "Offline fixture",
            status = "Paused",
            session = VoiceState(),
            captions = false,
            controls = VoiceMessageControls(null, VoicePhase.PAUSED, true, { _, _ -> }, {}, pauseCapture = {
                // Ignore routine pauses due to composer focus. Count only a visible Studio.
                if (mesh.visible) pausedForStudio = true
            }),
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
