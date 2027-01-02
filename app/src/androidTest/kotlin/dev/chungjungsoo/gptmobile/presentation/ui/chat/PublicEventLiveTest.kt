package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy
import dev.chungjungsoo.gptmobile.data.model.IntelligenceComposerOwner
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.presentation.StartupDependencies
import dev.chungjungsoo.gptmobile.presentation.common.GlassBackdropHost
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Opt in on a dedicated debug installation with publicEventLive=true and profileUid.
 * Requires a configured web-enabled profile, local diagnostics and Ultra advisors.
 * Sends a real request per test. Never log profile data, page bodies or model output.
 */
class PublicEventLiveTest {
    @get:Rule val compose = createAndroidComposeRule(
        Class.forName("dev.chungjungsoo.gptmobile.presentation.ui.chat.MeshChatFixtureActivity").asSubclass(ComponentActivity::class.java)
    )

    @Test fun pro() = exercise(IntelligenceEffort.PRO)

    @Test fun ultra() = exercise(IntelligenceEffort.ULTRA)

    private fun exercise(effort: IntelligenceEffort) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("publicEventLive") == "true")
        val uid = requireNotNull(args.getString("profileUid")).also { require(it.isNotBlank()) }
        val settings = EntryPointAccessors.fromApplication(compose.activity.applicationContext, StartupDependencies::class.java).settingRepository()
        check(runBlocking { settings.fetchPlatformV2s().any { it.enabled && it.uid == uid } })
        check(LocalDiagnosticsPolicy.enabled) { "Use a diagnostics-enabled test device to verify actual invocations" }
        val ready = AtomicReference<ChatViewModel>()
        compose.setContent {
            MaterialTheme {
                GlassBackdropHost {
                    NavHost(rememberNavController(), startDestination = "event") {
                        composable(
                            route = "event",
                            arguments = listOf(
                                navArgument("chatRoomId") {
                                    type = NavType.IntType
                                    defaultValue = 0
                                },
                                navArgument("enabledPlatforms") {
                                    type = NavType.StringType
                                    defaultValue = uid
                                },
                                navArgument("conversationMode") {
                                    type = NavType.StringType
                                    defaultValue = NewChatType.SINGLE.executionMode(1)
                                },
                                navArgument("emptyDraftPrivate") {
                                    type = NavType.BoolType
                                    defaultValue = false
                                }
                            )
                        ) {
                            val model = hiltViewModel<ChatViewModel>()
                            LaunchedEffect(model) {
                                model.isLoaded.first { it }
                                model.voiceRoomReady.first { it }
                                ready.set(model)
                                model.invocationDiagnostics.collect { }
                            }
                            ChatScreen(chatViewModel = model, onBackAction = {})
                        }
                    }
                }
            }
        }
        compose.waitUntil(timeoutMillis = 30_000) { ready.get() != null }
        val model = requireNotNull(ready.get())
        compose.runOnIdle {
            val room = model.chatRoom.value
            check(room.id <= 0 && model.groupedMessages.value.userMessages.isEmpty())
            model.applyComposerIntelligenceEffort(IntelligenceComposerOwner(room.id, model.combinedConversationIdentity.value, room.isTemporary), effort)
            assertEquals(effort, model.chatToolConfig.value.intelligenceEffort)
        }
        compose.onNodeWithTag("chat_message_input").performTextReplacement("Is Hulk Hogan dead?")
        compose.onNodeWithTag("chat_send").assertIsEnabled().performClick()
        compose.waitUntil(timeoutMillis = 600_000) {
            model.agentRunsById.value.values.singleOrNull()?.status in AgentRunStatus.terminal
        }
        val run = model.agentRunsById.value.values.single()
        assertEquals(AgentRunStatus.COMPLETED, run.status)
        fun reply() = model.groupedMessages.value.assistantMessages.flatten().singleOrNull { it.id == run.assistantMessageId }?.effectiveContent().orEmpty()
        fun calls() = model.invocationDiagnostics.value.filter { it.parentRunId == run.runId && it.outputTokens > 0 }
        compose.waitUntil(timeoutMillis = 15_000) { reply().isNotBlank() && calls().isNotEmpty() && !model.toolEventsByRun.value[run.runId].isNullOrEmpty() }
        val events = model.toolEventsByRun.value.getValue(run.runId).filter { !it.isError && it.status == ToolEventStatus.COMPLETED }
        assertTrue("Missing original broadcast search", events.any { "search" in it.toolName && "radio" in it.arguments })
        val pages = events.filter { "read_url" in it.toolName || "crawler" in it.toolName }.map { it.result.orEmpty() }
        for (pattern in listOf("Bubba", "Jimmy Hart", "fans?|community|mourners")) {
            val term = Regex(pattern, RegexOption.IGNORE_CASE)
            assertTrue("Missing page evidence for $pattern", pages.any(term::containsMatchIn))
            assertTrue("Missing account for $pattern", term.containsMatchIn(reply()))
        }
        assertTrue("Missing linked claims", "](https://" in reply())
        assertTrue("Missing date of death", Regex("""(?i)July 24(?:th)?,? 2025|24 July 2025|2025-07-24""").containsMatchIn(reply()))
        if (effort == IntelligenceEffort.ULTRA) {
            val roles = calls().map { it.kind }.filter { it.startsWith("ultra-advisor-") }.flatMap { it.split('-') }
            for (role in listOf("warning", "peers", "impact")) {
                assertTrue("Missing Ultra extraction for $role", role in roles)
            }
        }
    }
}
