package dev.chungjungsoo.gptmobile.data.workspace

import android.app.Application
import androidx.room.Room
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.knowledge.MemoryScope
import dev.chungjungsoo.gptmobile.data.knowledge.MemoryScopeResolver
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeState
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.rag.KnowledgeGraphEngine
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import dev.chungjungsoo.gptmobile.util.NotificationManager
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AssistFeedIntegrationTest {
    @Test fun learnedScorePersistsOnceWithoutAddingChatsOrMessages() = runScenario(suppressed = false)

    @Test fun forgottenSourceRemovesFollowBeforeContactingScoreboard() = runScenario(suppressed = true)

    @Test fun captureRequiresAnAcceptedPersonalMessageAndAskOpensOneChat() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(app, ChatDatabaseV2::class.java).build()
        try {
            val values = mutableMapOf<String, ByteArray>()
            val vault = mockk<SecretVault>()
            coEvery { vault.read(any()) } answers { values[firstArg<String>()]?.copyOf() }
            coEvery { vault.put(any(), any()) } answers { values[firstArg<String>()] = secondArg<ByteArray>().copyOf() }
            val privacy = mockk<PrivacyModeStore>()
            every { privacy.snapshot() } returns PrivacyModeState()
            val workspace = WorkspaceRepository(db, vault)
            val tasks = AssistStore(app, workspace, vault)
            tasks.configure(AssistOptions(enabled = true))
            val feed = AssistFeedStore(app, vault, tasks, privacy, workspace)
            val initialGrant = requireNotNull(feed.recallGrant())
            val (initialToken, initial) = feed.read()
            assertTrue(feed.publish(initialToken, 0L, initial.copy(preferences = initial.preferences.copy(compact = true))))
            assertTrue(initialGrant.matches(feed.recallGrant()))
            val (sharingToken, edited) = feed.read()
            assertTrue(feed.publish(sharingToken, 0L, edited.copy(preferences = edited.preferences.copy(cloudMemory = true))))
            val (resetToken, shared) = feed.read()
            assertTrue(feed.publish(resetToken, 0L, shared.copy(preferences = initial.preferences)))
            assertFalse(initialGrant.matches(feed.recallGrant()))
            val (token, empty) = feed.read()
            assertTrue(feed.publish(token, 0L, empty.withPreferences(AssistPreferences(learning = true, autoTeams = true))))
            val memory = FactVaultRepository(vault, KnowledgeGraphEngine(), scopes = MemoryScopeResolver(db), assistant = dagger.Lazy { feed })
            memory.setEnabled(true)
            val query = "When do the Raptors play next?"
            suspend fun send(room: ChatRoomV2, capture: Boolean = true) {
                val chat = db.chatRoomDao().addChatRoom(room).toInt()
                db.messageDao().addMessages(MessageV2(chatId = chat, content = query, platformType = null))
                val id = db.messageDao().rawLoadMessages(chat).single().id
                memory.prepareTurn(query, chat, id, capture = capture, recall = false)
            }
            send(ChatRoomV2(title = "Preview"), capture = false)
            send(ChatRoomV2(title = "Temporary", isTemporary = true))
            send(ChatRoomV2(title = "Private", privacyModeEnabled = true))
            assertTrue(feed.state.value.follows.isEmpty())
            send(ChatRoomV2(title = "Personal"))
            val (refreshToken, beforeRepeat) = feed.read()
            send(ChatRoomV2(title = "Repeat"))
            val second = feed.state.value.follows.single()
            assertEquals(2, second.interest.size)
            val replay = second.interest.last()
            feed.learn(query, replay.chat, replay.message, replay.at + 1, memory.state.value)
            assertEquals(second, feed.state.value.follows.single())
            feed.visit(memory.state)
            feed.visit(memory.state)
            assertTrue(feed.publish(refreshToken, 0L, beforeRepeat.copy(status = "Updated"), memory.state))
            val (revision, learned) = feed.read()
            assertEquals("Updated", learned.status)
            assertEquals(2, learned.follows.single().interest.size)
            assertEquals(1, learned.follows.single().interest.count { it.visited })
            val follow = learned.follows.single()
            assertEquals("Toronto Raptors", follow.name)
            val now = System.currentTimeMillis()
            val source = AssistSource("Raptors news", "https://www.nba.com/team", "The Toronto Raptors returned to practice.")
            val profile = PlatformV2(uid = "profile", name = "Test", enabled = true, model = "chat")
            val route = AssistProfileResolver.select(AssistPreferences(), profile).profileRevision
            val item = requireNotNull(AssistFeedRules.story(follow, listOf(source), now)).prepareForDelivery(profile.uid, route)
            assertTrue(feed.publish(revision, 0L, learned.copy(highlights = listOf(item))))
            val count = db.chatRoomDao().getChatRooms().size
            assertTrue(runCatching { feed.ask(item, profile.copy(model = "replacement"), memory.state) }.isFailure)
            assertEquals(count, db.chatRoomDao().getChatRooms().size)
            val (nextToken, beforeOpen) = feed.read()
            feed.visit(memory.state, item.copy(title = "stale"))
            assertFalse(item.deliveryKey in feed.state.value.opened)
            feed.visit(memory.state, item)
            assertTrue(feed.publish(nextToken, 0L, beforeOpen.copy(status = "Checked"), memory.state))
            assertTrue(item.deliveryKey in feed.state.value.opened)
            val chat = feed.ask(item, profile, memory.state)
            val reopened = AssistFeedStore(app, vault, tasks, privacy, workspace)
            val restored = reopened.read().second
            assertTrue(item.deliveryKey in restored.opened)
            assertEquals(1, restored.follows.single().interest.count { it.chat == 0 })
            assertEquals(route, restored.highlights.single().replyRevision)
            assertTrue(runCatching { reopened.ask(item, profile.copy(apiUrl = "https://changed.example"), memory.state) }.isFailure)
            assertEquals(chat, reopened.ask(restored.highlights.single(), profile, memory.state))
            assertEquals(restored, reopened.state.value)
            assertTrue(runCatching { reopened.ask(item, profile.copy(uid = "other"), memory.state) }.isFailure)
            every { privacy.snapshot() } returns PrivacyModeState(enabled = true)
            assertTrue(runCatching { reopened.ask(item, profile, memory.state) }.isFailure)
            every { privacy.snapshot() } returns PrivacyModeState()
            assertEquals(count + 1, db.chatRoomDao().getChatRooms().size)
            assertEquals(2, db.messageDao().rawLoadMessages(chat).size)
            assertTrue(db.messageDao().rawLoadMessages(chat).any { source.url in it.content })
            memory.forgetChat(follow.sourceChat)
            val visible = feed.state.value.visible(now, memory.state.value)
            assertTrue(visible.follows.isEmpty())
            assertTrue(visible.highlights.isEmpty())
            val stale = runCatching { feed.ask(item, profile, memory.state) }
            assertTrue(stale.exceptionOrNull() is IllegalArgumentException)
            assertEquals(count + 1, db.chatRoomDao().getChatRooms().size)

            // Real persisted turns pass through Memory. A frequently discussed subject
            // must remain eligible after its original question rotates out of the last 16 keys.
            val (version, previous) = feed.read()
            assertTrue(feed.publish(version, 0L, previous.withPreferences(previous.preferences.copy(autoTopics = true))))
            val personal = db.chatRoomDao().addChatRoom(ChatRoomV2(title = "Voice and text")).toInt()
            val prompts = listOf("How do L.L.M.s work?", "How do L L Ms work?", "How do large language models work?")
            repeat(20) { index ->
                val text = prompts[index % prompts.size]
                db.messageDao().addMessages(MessageV2(chatId = personal, content = text, platformType = null))
                val id = db.messageDao().rawLoadMessages(personal).maxOf { it.id }
                memory.prepareTurn(text, personal, id, recall = false)
                if (index < 2) assertTrue(feed.state.value.follows.none { !it.team })
            }
            val topic = feed.state.value.follows.single { !it.team }
            assertEquals("large language models", topic.name)
            assertEquals(8, topic.interest.size)
            assertTrue(feed.validSource(topic, memory))
            memory.forgetChat(personal)
            assertFalse(feed.validSource(topic, memory))
        } finally {
            db.close()
        }
    }

    private fun runScenario(suppressed: Boolean) = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(app, ChatDatabaseV2::class.java).build()
        val calls = AtomicInteger()
        val now = System.currentTimeMillis()
        val result = """{"events":[{"id":"404","date":"${Instant.ofEpochMilli(now - 60_000)}","competitions":[{
            "status":{"type":{"state":"post","completed":true,"name":"STATUS_FINAL"}},
            "competitors":[{"team":{"displayName":"Boston Celtics"},"score":"100"},{"team":{"displayName":"Toronto Raptors"},"score":"110"}]
        }]}]}"""
        val client = HttpClient(
            MockEngine { request ->
                calls.incrementAndGet()
                assertEquals("site.api.espn.com", request.url.host)
                respond(result, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        ) { install(HttpTimeout) }
        try {
            val profile = PlatformV2(uid = "profile", name = "Testing", enabled = true, model = "chat")
            val chat = db.chatRoomDao().addChatRoom(ChatRoomV2(title = "Sports", enabledPlatform = listOf(profile.uid))).toInt()
            val query = "When do the Raptors play next?"
            db.messageDao().addMessages(MessageV2(chatId = chat, content = query, platformType = null))
            val original = db.messageDao().rawLoadMessages(chat).single()
            val memory = mockk<FactVaultRepository>()
            val snapshot = FactVaultSnapshot(enabled = true, suppressedChats = if (suppressed) setOf(chat) else emptySet())
            every { memory.state } returns MutableStateFlow(snapshot)
            coEvery { memory.scopeForChat(chat) } returns MemoryScope()
            coEvery { memory.load() } returns Unit
            val settings = mockk<SettingRepository>()
            coEvery { settings.fetchPlatformV2s() } returns listOf(profile)
            coEvery { settings.getFeatureSettings() } returns AppFeatureSettings(backgroundGeneration = true)
                .withToolPluginEnabled(ToolPluginId.WEB_SEARCH, true)
                .withProfileToolPluginEnabled(profile.uid, ToolPluginId.WEB_SEARCH, true)
            val params = mockk<WorkerParameters>()
            every { params.runAttemptCount } returns 0
            val alerts = mockk<NotificationManager>(relaxed = true)
            val network = mockk<NetworkClient>()
            coEvery { network.searchClient() } returns client
            val privacy = mockk<PrivacyModeStore>()
            every { privacy.snapshot() } returns PrivacyModeState()
            var bytes: ByteArray? = null
            val vault = mockk<SecretVault>()
            coEvery { vault.read(AssistFeedStore.KEY) } answers { bytes?.copyOf() }
            coEvery { vault.put(AssistFeedStore.KEY, any()) } answers { bytes = secondArg<ByteArray>().copyOf() }
            val workspace = WorkspaceRepository(db, vault)
            val tasks = AssistStore(app, workspace, vault)
            tasks.configure(AssistOptions(enabled = true))
            fun reopen() = AssistFeedStore(app, vault, tasks, privacy, workspace)
            val store = reopen()
            val prefs = AssistPreferences(learning = true, autoTeams = true, news = false, profile = profile.uid)
            val (token, empty) = store.read()
            assertTrue(store.publish(token, 0L, empty.withPreferences(prefs)))
            assertFalse(store.publish(token, 0L, empty))
            val (current, _) = store.read()
            assertFalse(store.publish(current, 1L, empty))
            val started = now - 120_000
            every { privacy.snapshot() } returns PrivacyModeState(enabled = true)
            store.learn(query, chat, original.id, started)
            assertTrue(store.state.value.follows.isEmpty())
            every { privacy.snapshot() } returns PrivacyModeState()
            store.learn(query, chat, original.id, started)
            assertTrue(store.state.value.follows.single().learned)
            suspend fun refresh() {
                val worker = AssistFeedWorker(app, params, reopen(), tasks, memory, settings, network, privacy, alerts, mockk())
                assertTrue(worker.doWork() is ListenableWorker.Result.Success)
            }
            every { privacy.snapshot() } returns PrivacyModeState(enabled = true)
            refresh()
            assertEquals(0, calls.get())
            assertEquals(store.state.value, reopen().read().second)
            every { privacy.snapshot() } returns PrivacyModeState()
            refresh()
            val saved = reopen().read().second
            if (suppressed) {
                assertTrue(saved.follows.isEmpty())
                assertTrue(saved.highlights.isEmpty())
                assertEquals(0, calls.get())
            } else {
                val follow = saved.follows.single()
                assertEquals(listOf("404"), follow.finals)
                assertFalse(follow.finished)
                val card = saved.highlights.single()
                assertEquals("Toronto Raptors 110 – 100 Boston Celtics", card.title)
                assertEquals(follow.id, card.followId)
                assertEquals("https://www.espn.com/nba/game/_/gameId/404", card.url)
                refresh()
                assertEquals(saved, reopen().read().second)
                assertEquals(1, calls.get())
            }
            assertEquals(listOf(chat), db.chatRoomDao().getChatRooms().map { it.id })
            assertEquals(listOf(original), db.messageDao().rawLoadMessages(chat))
            verify(exactly = 0) { alerts.showAssistHighlights() }
        } finally {
            client.close()
            db.close()
        }
    }
}
