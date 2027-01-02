package dev.chungjungsoo.gptmobile.data.workspace

import android.app.Application
import androidx.room.Room
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.AgentToolResolver
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GitHubCheckSelectionEvidence
import dev.chungjungsoo.gptmobile.data.github.GitHubCheckWatch
import dev.chungjungsoo.gptmobile.data.github.GitHubPullRequestHealth
import dev.chungjungsoo.gptmobile.data.knowledge.MemoryScope
import dev.chungjungsoo.gptmobile.data.knowledge.MemoryScopeResolver
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeState
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.rag.KnowledgeGraphEngine
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import dev.chungjungsoo.gptmobile.presentation.ui.chat.VoiceAssistant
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
import java.io.File
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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
    @Test
    @Config(sdk = [34, 36])
    fun voiceUsesAcceptedTopicsAcrossEffortLevelsAndKeepsRemindersOutOfMemory() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        if (!WorkManager.isInitialized()) WorkManager.initialize(app, Configuration.Builder().build())
        val db = Room.inMemoryDatabaseBuilder(app, ChatDatabaseV2::class.java).build()
        try {
            val values = mutableMapOf<String, ByteArray>()
            val vault = mockk<SecretVault>()
            coEvery { vault.read(any()) } answers { values[firstArg<String>()]?.copyOf() }
            coEvery { vault.put(any(), any()) } answers { values[firstArg<String>()] = secondArg<ByteArray>().copyOf() }
            coEvery { vault.delete(any()) } answers { values.remove(firstArg<String>()) }
            val privacy = mockk<PrivacyModeStore>()
            val protection = MutableStateFlow(PrivacyModeState())
            every { privacy.snapshot() } answers { protection.value }
            every { privacy.state } returns protection
            val workspace = WorkspaceRepository(db, vault)
            val tasks = AssistStore(app, workspace, vault)
            tasks.configure(AssistOptions(enabled = true))
            val feed = AssistFeedStore(app, vault, tasks, privacy, workspace)
            val (token, initial) = feed.read()
            val preferences = AssistPreferences(name = "Melo", learning = true, autoTopics = true)
            assertTrue(feed.publish(token, 0L, initial.withPreferences(preferences)))
            val memory = FactVaultRepository(vault, KnowledgeGraphEngine(), scopes = MemoryScopeResolver(db), assistant = dagger.Lazy { feed })
            memory.setEnabled(true)
            val profile = PlatformV2(uid = "voice", name = "Voice", enabled = true, model = "chat")
            val settings = mockk<SettingRepository>()
            coEvery { settings.fetchPlatformV2s() } returns listOf(profile)
            val voice = VoiceAssistant(tasks, feed, privacy, memory, VoiceReminders(app, tasks, settings, privacy))
            val chat = db.chatRoomDao().addChatRoom(ChatRoomV2(title = "Voice")).toInt()
            suspend fun speak(text: String) =
                voice.respond(requireNotNull(voice.commandFor(text)), text, profile.uid, chat, { true }, { true })

            assertTrue(voice.greeting()?.endsWith(", Melo") == true)
            assertTrue(memory.state.value.topics.isEmpty())
            val questions = listOf("How are L.L.M.s trained?", "Latest news on L L M", "What are large language models?")
            val threshold = memory.state.value.settings.topicRepetitions
            IntelligenceEffort.entries.take(6).forEachIndexed { index, effort ->
                val question = questions[index % questions.size]
                db.messageDao().addMessages(MessageV2(chatId = chat, content = question, platformType = null))
                val id = db.messageDao().rawLoadMessages(chat).maxOf { it.id }
                repeat(2) { memory.prepareTurn(question, chat, id, isLocal = true, recall = false, effort = effort) }
                if (index + 1 < threshold) {
                    assertTrue(feed.state.value.follows.isEmpty())
                } else {
                    val follow = feed.state.value.follows.single()
                    assertEquals("large language models", follow.name)
                    assertEquals(index + 2 - threshold, follow.interest.size)
                }
            }
            val before = feed.state.value.follows.single().priority(System.currentTimeMillis())
            feed.visit(memory.state)
            val visited = feed.state.value.follows.single()
            assertTrue(visited.priority(System.currentTimeMillis()) > before)
            feed.visit(memory.state)
            assertEquals(visited, feed.state.value.follows.single())
            assertTrue(speak("What topics am I following?").contains(visited.name))
            val facts = memory.state.value
            val confirmation = speak("Remind me in 30 mins to turn off the oven.")
            assertTrue(confirmation, confirmation.contains("30 minutes"))
            assertFalse(confirmation.contains("oven"))
            val row = workspace.dao.list(AssistStore.KIND).single()
            assertEquals("turn off the oven", AssistStore(app, workspace, vault).topic(row.id))
            assertEquals(facts, memory.state.value)
            assertEquals(visited, feed.state.value.follows.single())
            assertEquals(IntelligenceEffort.entries.take(6).size, db.messageDao().rawLoadMessages(chat).size)
            tasks.change(row.id) { null }
            protection.value = PrivacyModeState(enabled = true, revision = 1L)
            assertTrue(voice.greeting() == null)
            assertFalse(speak("What topics am I following?").contains(visited.name))
            assertFalse(speak("Remind me in 30 mins to turn off the oven.").contains("Reminder set"))
            assertTrue(workspace.dao.list(AssistStore.KIND).isEmpty())
        } finally {
            db.close()
        }
    }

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
            feed.bookmark(item, memory.state)
            assertTrue(item.deliveryKey in feed.state.value.bookmarks)
            feed.visit(memory.state, item.copy(title = "stale"))
            assertFalse(item.deliveryKey in feed.state.value.opened)
            feed.visit(memory.state, item)
            assertTrue(feed.publish(nextToken, 0L, beforeOpen.copy(status = "Checked"), memory.state))
            assertTrue(item.deliveryKey in feed.state.value.opened)
            val chat = feed.ask(item, profile, memory.state)
            val reopened = AssistFeedStore(app, vault, tasks, privacy, workspace)
            val restored = reopened.read().second
            assertTrue(item.deliveryKey in restored.opened)
            assertTrue(item.deliveryKey in restored.bookmarks)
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

    @Test fun onlyLocalVideoRepliesFromSavedPublicChatsAreVisibleWhenEnabled() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(app, ChatDatabaseV2::class.java).build()
        val video = File.createTempFile("assist", ".mp4", app.filesDir)
        try {
            video.writeBytes(byteArrayOf(1))
            val privacy = mockk<PrivacyModeStore>()
            every { privacy.snapshot() } returns PrivacyModeState()
            val projects = AssistProjects(app, WorkspaceRepository(db, mockk()), mockk(), privacy, mockk())
            val attachment = ChatAttachment(video.path, video.path, video.name, "video/mp4", video.length())
            suspend fun add(room: ChatRoomV2, profile: String? = "assistant", run: String? = null): Int {
                val id = db.chatRoomDao().addChatRoom(room).toInt()
                db.messageDao().addMessages(MessageV2(chatId = id, content = "Clip", attachments = listOf(attachment), platformType = profile, currentRunId = run))
                return id
            }
            val saved = add(ChatRoomV2(title = "Saved"))
            db.messageDao().addMessages(MessageV2(chatId = saved, content = "Later reply", platformType = "assistant"))
            add(ChatRoomV2(title = "Private", privacyModeEnabled = true))
            add(ChatRoomV2(title = "Locked", privacyModeLocked = true))
            add(ChatRoomV2(title = "Temporary", isTemporary = true))
            add(ChatRoomV2(title = "Archived", isArchived = true))
            add(ChatRoomV2(title = "Upload"), profile = null)
            add(ChatRoomV2(title = "Unfinished"), run = "incomplete")
            suspend fun clips(enabled: Boolean = true) = projects.observe(github = false, images = false, meshes = false, videos = enabled).first().results
            assertTrue(clips(false).isEmpty())
            val clip = clips().single()
            assertEquals(saved, clip.chat)
            assertEquals(video.canonicalFile, clip.video)
            every { privacy.snapshot() } returns PrivacyModeState(enabled = true)
            assertTrue(clips().isEmpty())
            every { privacy.snapshot() } returns PrivacyModeState()
            assertTrue(video.delete())
            assertTrue(clips().isEmpty())
        } finally {
            video.delete()
            db.close()
        }
    }

    @Test fun approvedFirstFollowSurvivesAnotherTimeoutAndProcessRestart() = runScenario(false, public = true)

    @Test fun privacyRevocationDuringSearchBlocksTheLateCard() = runScenario(false, public = true, revoke = true)

    @Test fun providerCooldownDefersSearchWithoutLosingThePinOrRequiringReauthorization() = runScenario(false, public = true, preflight = "cooldown")

    @Test fun expiredCredentialsDoNotTriggerAnotherSearchProvider() = runScenario(false, public = true, preflight = "authentication_failed")

    @Test fun cancellationSurvivesAnActualWorkManagerRearmAndStoreReopen() = runScenario(false, public = true, cancelled = true)

    private enum class DeliveryCase { INTERRUPTED, READ_NEARBY, SEARCH_NEARBY, CHANNEL_BLOCKED }

    @Test fun interruptedDigestPostsOnceAfterReopenWithoutCallingSearch() = runScenario(false, public = true, delivery = DeliveryCase.INTERRUPTED)

    @Test fun nearbySearchChecksBeyondTheFirstThreeResultsAndPostsTheVerifiedOpeningOnce() =
        runScenario(false, public = true, delivery = DeliveryCase.SEARCH_NEARBY)

    @Test fun disabledChannelKeepsTheCardWithoutClaimingTheDailyAlert() =
        runScenario(false, public = true, delivery = DeliveryCase.CHANNEL_BLOCKED)

    @Test fun openedNearbyCardSurvivesReopenWithoutAStaleAlert() = runScenario(false, public = true, delivery = DeliveryCase.READ_NEARBY)

    @Test fun watchedChecksUseOnlyVerifiedInformationForTheMatchedHead() {
        val head = "a".repeat(40)
        val inventory = GitHubCheckSelectionEvidence(state = "VERIFIED", applicableChecks = 12)
        val health = GitHubPullRequestHealth(headSha = head, requiredChecks = 3, failingChecks = listOf("Android tests"), checkSelection = inventory)
        val watch = GitHubCheckWatch("one", 1, "uid", "profile", "org", "repo", headSha = head, connectionUpdatedAt = 5L, status = "FAILED", health = health)
        assertTrue(watch.assistCheckDetail().contains("12 checks · 3 required"))
        assertTrue(watch.assistCheckDetail().contains("Android tests"))
        assertFalse(watch.copy(headSha = "b".repeat(40)).assistCheckDetail().contains("Android tests"))
        assertFalse(watch.copy(status = "STALE").assistCheckDetail().contains("12 checks"))
        assertFalse(watch.copy(health = health.copy(checkSelection = inventory.copy(state = "INCOMPLETE"))).assistCheckDetail().contains("12 checks"))
    }

    private fun runScenario(suppressed: Boolean, public: Boolean = false, revoke: Boolean = false, preflight: String? = null, cancelled: Boolean = false, delivery: DeliveryCase? = null) = runBlocking {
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
            if (public) {
                val first = AssistFollow("first", "Blender", now, pinned = true, team = false, intervalHours = 6)
                val other = first.copy(id = "second", name = "Android")
                val selected = AssistPreferences(profile = profile.uid, searchConnection = "authorized")
                val (version, state) = store.read()
                assertTrue(store.publish(version, 0, state.withPreferences(selected).copy(follows = listOf(first, other))))
                val engine = mockk<AgentTool>()
                val resolver = mockk<AgentToolResolver>()
                val route = ResolvedAgentTool(engine, "provider", "Test", "web_search", "web_search", canReuseResult = { true }, authorizationIdentity = "authorized", searchPreflight = { preflight })
                coEvery { resolver.resolve(profile.uid, cachedCataloguesOnly = true, inventoryNativeOnly = true, webEvidenceOnly = true) } returns listOf(route)
                coEvery { engine.execute(any(), any()) } answers {
                    val count = calls.incrementAndGet()
                    if (count > 1) throw java.net.SocketTimeoutException()
                    if (revoke) every { privacy.snapshot() } returns PrivacyModeState(enabled = true)
                    val results = if (delivery == DeliveryCase.SEARCH_NEARBY) {
                        val today = java.time.LocalDate.now()
                        val undated = (1..3).joinToString(",") { """{"title":"Cafe $it","url":"https://example.org/$it","snippet":"Toronto directory"}""" }
                        """{"results":[$undated,{"title":"Toronto cafe","url":"https://example.org/new","snippet":"Toronto cafe opens on $today."}]}"""
                    } else {
                        """{"results":[{"title":"Blender releases a new version","url":"https://www.blender.org/press/release","snippet":"Blender released a new rendering engine today."}]}"""
                    }
                    val payload = kotlinx.serialization.json.Json.parseToJsonElement(results)
                    AgentToolResult("virtual_assist", ToolResultContent.Json(payload), false)
                }
                val config = AppFeatureSettings(backgroundGeneration = true)
                    .withToolPluginEnabled(ToolPluginId.VOICE_CHAT, false)
                    .withToolPluginEnabled(ToolPluginId.WEB_SEARCH, true)
                    .withProfileToolPluginEnabled(profile.uid, ToolPluginId.WEB_SEARCH, true)
                coEvery { settings.getFeatureSettings() } returns config
                suspend fun runWorker() {
                    val worker = AssistFeedWorker(app, params, reopen(), tasks, memory, settings, network, privacy, alerts, mockk(), javax.inject.Provider { resolver })
                    assertTrue(worker.doWork() is ListenableWorker.Result.Success)
                }
                if (delivery != null) {
                    org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
                    tasks.configure(AssistOptions(enabled = true, notifications = true, quiet = false))
                    val nearby = delivery == DeliveryCase.READ_NEARBY || delivery == DeliveryCase.SEARCH_NEARBY
                    val preferences = selected.copy(nearby = nearby, area = if (nearby) "Toronto" else "")
                    val (setupToken, before) = store.read()
                    assertTrue(store.publish(setupToken, 0, before.withPreferences(preferences)))
                    val (workerToken, start) = store.read()
                    if (delivery == DeliveryCase.SEARCH_NEARBY) {
                        assertTrue(store.publish(workerToken, 0, start.copy(follows = emptyList())))
                        runWorker()
                        runWorker()
                        val result = reopen().read().second
                        assertEquals(1, calls.get())
                        assertEquals(4, result.activity.single().candidates)
                        assertEquals("opening", result.highlights.single().kind)
                        assertTrue(result.pendingAlerts.isEmpty())
                        verify(exactly = 1) { alerts.showAssistHighlights(result.highlights.single().deliveryId) }
                        return@runBlocking
                    }
                    val item = AssistHighlight(
                        "report", if (nearby) "opening" else "topic", "A new update", "A public source confirmed it.", "example.org",
                        "https://example.org/report", now, now + ASSIST_DAY, "", if (nearby) "" else first.id
                    ).prepareForDelivery(profile.uid, dev.chungjungsoo.gptmobile.data.context.CapturedProviderAuthority.routeRevision(profile))
                    val partial = start.copy(follows = start.follows.map { it.success(now) }, highlights = listOf(item), lastLocal = now)
                    assertTrue(store.checkpoint(workerToken, 0, partial, memory.state) != null)
                    assertEquals(item.deliveryId, reopen().read().second.pendingAlerts.single().delivery)
                    if (nearby) {
                        reopen().visit(memory.state, item)
                        assertTrue(item.deliveryId in reopen().read().second.opened)
                    }
                    if (delivery == DeliveryCase.CHANNEL_BLOCKED) {
                        val system = requireNotNull(app.getSystemService(android.app.NotificationManager::class.java))
                        system.createNotificationChannel(
                            android.app.NotificationChannel(NotificationManager.CHANNEL_ID, "Alerts", android.app.NotificationManager.IMPORTANCE_NONE)
                        )
                        runWorker()
                        assertEquals(item, reopen().read().second.highlights.single())
                        assertTrue(reopen().read().second.pendingAlerts.isEmpty())
                        verify(exactly = 0) { alerts.showAssistHighlights(any()) }
                        assertTrue(tasks.reserveDigest(tasks.options.value, System.currentTimeMillis()))
                        return@runBlocking
                    }
                    runWorker()
                    runWorker()
                    assertTrue(reopen().read().second.pendingAlerts.isEmpty())
                    assertEquals(0, calls.get())
                    verify(exactly = if (nearby) 0 else 1) { alerts.showAssistHighlights(item.deliveryId) }
                    if (!nearby) {
                        val refreshed = reopen()
                        refreshed.bookmark(item, memory.state)
                        val (key, previous) = refreshed.read()
                        val correction = item.copy(id = "corrected", deliveryId = "new", detail = "The source corrected this update.")
                        assertTrue(refreshed.publish(key, 0, previous.copy(highlights = listOf(correction)), memory.state))
                        val visible = reopen().read().second.visible(System.currentTimeMillis(), memory.state.value)
                        assertEquals(listOf(correction, item.copy(savedOnly = true)), visible.highlights)
                        assertEquals(listOf(item.deliveryId), visible.bookmarks)
                        runWorker()
                        verify(exactly = 1) { alerts.showAssistHighlights(any()) }
                        val saved = visible.highlights.last()
                        reopen().bookmark(saved, memory.state)
                        assertEquals(listOf(correction), reopen().read().second.highlights)
                    }
                    return@runBlocking
                }
                if (cancelled) {
                    if (!WorkManager.isInitialized()) WorkManager.initialize(app, Configuration.Builder().build())
                    store.cancelCheck()
                    val reopened = reopen()
                    reopened.restore()
                    val manager = WorkManager.getInstance(app)
                    fun pending(name: String) = manager.getWorkInfosForUniqueWork(name).get(10, TimeUnit.SECONDS).filter { !it.state.isFinished }
                    val timer = pending(AssistFeedStore.NEXT).single()
                    assertEquals(WorkInfo.State.ENQUEUED, timer.state)
                    assertEquals(NetworkType.UNMETERED, timer.constraints.requiredNetworkType)
                    assertTrue(timer.initialDelayMillis in 3_500_000L..3_600_000L)
                    assertTrue(pending(AssistFeedStore.REFRESH).isEmpty())
                    assertTrue(pending(AssistFeedStore.PERIODIC).isNotEmpty())
                    assertFalse(timer.tags.any { it.contains(first.name) })
                }
                runWorker()
                val restored = reopen().read().second
                if (cancelled) {
                    assertEquals(0, calls.get())
                    assertEquals(AssistOutcome.CANCELLED, restored.activity.single().outcome)
                    assertTrue(restored.automaticResumeAt > now)
                    WorkManager.getInstance(app).cancelUniqueWork(AssistFeedStore.NEXT)
                    WorkManager.getInstance(app).cancelUniqueWork(AssistFeedStore.PERIODIC)
                } else if (preflight != null) {
                    assertEquals(0, calls.get())
                    assertEquals("authorized", restored.preferences.searchConnection)
                    if (preflight == "cooldown") {
                        assertEquals(2, restored.activity.size)
                        assertTrue(restored.activity.all { it.outcome == AssistOutcome.FAILED && it.retryAt > now })
                    } else {
                        assertEquals(AssistOutcome.BLOCKED, restored.activity.single().outcome)
                        assertTrue(restored.requested.isEmpty())
                    }
                } else if (revoke) {
                    assertEquals(1, calls.get())
                    assertTrue(restored.highlights.isEmpty())
                    assertTrue(restored.activity.isEmpty())
                } else {
                    assertEquals(first.id, restored.highlights.single().followId)
                    assertEquals(restored.highlights.single(), restored.activity.last().visibleHighlight(restored.highlights))
                    assertTrue(restored.highlights.single().deliveryId.isNotBlank())
                    assertEquals(listOf(AssistOutcome.FAILED, AssistOutcome.UPDATED), restored.activity.map { it.outcome })
                    assertEquals("1 new highlight · Some sources unavailable", restored.latestCheckLabel())
                    assertTrue(restored.follows.first().lastCheck >= now)
                    assertEquals(0L, restored.follows.last().lastCheck)
                    assertTrue(restored.follows.last().retryAt > now)
                    runWorker()
                    assertEquals(2, calls.get())
                    assertEquals(restored, reopen().read().second)
                }
                verify(exactly = 0) { alerts.showAssistHighlights(any()) }
                return@runBlocking
            }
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
