package dev.chungjungsoo.gptmobile.data.workspace

import android.app.Application
import android.os.Looper
import androidx.room.Room
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import dev.chungjungsoo.gptmobile.data.model.SearchSafeSearch
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeState
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import dev.chungjungsoo.gptmobile.data.security.SecretVaultException
import dev.chungjungsoo.gptmobile.presentation.common.Route
import dev.chungjungsoo.gptmobile.presentation.ui.main.MainActivity
import dev.chungjungsoo.gptmobile.presentation.ui.main.assistHighlightDestination
import dev.chungjungsoo.gptmobile.presentation.ui.setting.VirtualAssistViewModel
import dev.chungjungsoo.gptmobile.util.NotificationManager
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AssistRoundTripTest {
    @Test fun reminderOnASilentChannelOpensItsChatWithoutDirectVibration() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val system = requireNotNull(app.getSystemService(android.app.NotificationManager::class.java))
        val channel = android.app.NotificationChannel(
            NotificationManager.CHANNEL_ID,
            "Virtual Assist",
            android.app.NotificationManager.IMPORTANCE_LOW
        ).apply { enableVibration(false) }
        system.createNotificationChannel(channel)
        var vibratorRequested = false
        val context = object : android.content.ContextWrapper(app) {
            override fun getSystemService(name: String): Any? {
                if (name == android.content.Context.VIBRATOR_MANAGER_SERVICE) vibratorRequested = true
                return super.getSystemService(name)
            }
        }
        val manager = NotificationManager(context)
        manager.showAIResponseNotification("42", title = "Virtual Assist", content = "You have a reminder.")
        val alert = system.activeNotifications.single().notification
        assertEquals(NotificationManager.CHANNEL_ID, alert.channelId)
        assertFalse(requireNotNull(system.getNotificationChannel(alert.channelId)).shouldVibrate())
        assertFalse(vibratorRequested)
        val intent = shadowOf(requireNotNull(alert.contentIntent)).savedIntent
        assertEquals(42, intent.getIntExtra(NotificationManager.EXTRA_CHAT_ROOM_ID, 0))
    }

    @Test fun highlightNotificationOpensHomeWithOnlyAnOpaqueEventId() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val manager = NotificationManager(app)
        val system = requireNotNull(app.getSystemService(android.app.NotificationManager::class.java))
        fun post(delivery: String? = null): UUID {
            manager.showAssistHighlights(delivery)
            val alert = system.activeNotifications.single { it.tag == "virtual-assist" }.notification
            val intent = shadowOf(requireNotNull(alert.contentIntent)).savedIntent
            assertEquals(MainActivity::class.java.name, intent.component?.className)
            assertEquals(Route.CHAT_LIST, assistHighlightDestination(intent.action, homeAvailable = true))
            assertEquals(setOf(MainActivity.EXTRA_NOTIFICATION_EVENT_ID), intent.extras?.keySet())
            return UUID.fromString(requireNotNull(intent.getStringExtra(MainActivity.EXTRA_NOTIFICATION_EVENT_ID)))
        }
        assertTrue(post() != post())
        val current = UUID.randomUUID()
        assertEquals(current, post(current.toString()))
    }

    @Test fun reminder() = runScenario(false)

    @Test fun revokedAndroidAlertsStillDeliverTheReminderWithoutTriggeringVibration() = runScenario(false, alertsBlocked = true)

    @Test fun automaticPublicSearch() = runScenario(true)

    @Test fun homeOnlyReminderNeverCreatesAChatOrAlert() = runScenario(false, homeOnly = true)

    @Test fun revokedSearchConsentBlocksScheduledTopicsBeforeNetworkAccess() = runScenario(true, revoked = true)

    @Test fun revokedAndRestoredAccessDuringDeliveryCannotPublishEarlierSearchResults() = runScenario(true, revokedAtDelivery = true)

    @Test fun tighteningSafeSearchDropsTheResultAlreadyInFlight() = runScenario(true, tightenFilter = true)

    @Test fun changedModelBlocksPublicSearchBeforeAnyNetworkOrChatCreation() = runScenario(true, changedModel = true)

    @Test fun inaccessibleTopicPausesOneTimeTask() = runScenario(false, Failure.VAULT)

    @Test fun exhaustedSettingsRetriesPauseOneTimeTask() = runScenario(true, Failure.SETTINGS)

    @Test fun temporarySettingsFailureKeepsPeriodicSchedule() = runScenario(true, Failure.PERIODIC)

    private enum class Failure { VAULT, SETTINGS, PERIODIC }

    private fun runScenario(
        search: Boolean,
        failure: Failure? = null,
        homeOnly: Boolean = false,
        revoked: Boolean = false,
        changedModel: Boolean = false,
        revokedAtDelivery: Boolean = false,
        tightenFilter: Boolean = false,
        alertsBlocked: Boolean = false
    ) = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(app, ChatDatabaseV2::class.java).build()
        val calls = AtomicInteger()
        val client = HttpClient(MockEngine) {
            engine {
                addHandler {
                    calls.incrementAndGet()
                    respond("""<html><body><div class="web-result"><a class="result__a" href="https://docs.blender.org/update">New release</a><div class="result__snippet">The Blender release includes updates to the material system.</div></div></body></html>""")
                }
            }
        }
        try {
            val profile = PlatformV2(uid = "profile", name = "Testing", enabled = true, model = "chat")
            val vault = mockk<SecretVault>()
            val params = mockk<WorkerParameters>()
            val network = mockk<NetworkClient>()
            val privacy = mockk<PrivacyModeStore>()
            val settings = mockk<SettingRepository>()
            val alerts = mockk<NotificationManager>(relaxed = true)
            val id = "assist_" + UUID.randomUUID()
            coEvery { vault.read(id) } answers { "Blender".encodeToByteArray() }
            every { params.inputData } returns workDataOf("id" to id)
            every { params.runAttemptCount } returns 0
            coEvery { settings.fetchPlatformV2s() } returns listOf(profile)
            coEvery { settings.getFeatureSettings() } coAnswers {
                val filter = if (tightenFilter && calls.get() > 0) SearchSafeSearch.STRICT else SearchSafeSearch.MODERATE
                AppFeatureSettings(backgroundGeneration = true, pluginExecution = mapOf(ToolPluginId.WEB_SEARCH to PluginExecutionSettings(searchSafeSearch = filter)))
            }
            coEvery { network.searchClient() } returns client
            every { privacy.snapshot() } returns PrivacyModeState(enabled = true)
            val repo = WorkspaceRepository(db, vault)
            val store = AssistStore(app, repo, vault)
            store.configure(AssistOptions(enabled = true, notifications = true, quiet = false))
            val spec = AssistTask(
                profile.uid,
                1L,
                hours = if (failure == Failure.PERIODIC) 24 else 0,
                search = search,
                homeOnly = homeOnly,
                profileRevision = if (changedModel) AssistProfileResolver.select(AssistPreferences(), profile).profileRevision else ""
            )
            if (changedModel) coEvery { settings.fetchPlatformV2s() } returns listOf(profile.copy(model = "replacement"))
            repo.dao.save(WorkspaceRecord(id, AssistStore.KIND, "Virtual Assist", repo.json.encodeToString(spec)))
            val feed = mockk<AssistFeedStore>()
            val access = AssistFeedState(preferences = AssistPreferences(publicChecks = !revoked))
            coEvery { feed.read() } returns (1L to access)
            val live = MutableStateFlow(access)
            every { feed.state } returns live
            coEvery { feed.current(any(), any()) } coAnswers {
                if (revokedAtDelivery && calls.get() > 0) {
                    // Revoke just after the worker checked access, before it acquires the task lock.
                    live.value = access.copy(preferences = access.preferences.copy(publicChecks = false))
                    live.value = access.copy(preferences = access.preferences.copy())
                }
                true
            }
            suspend fun runWorker() = AssistWorker(
                app, params, store, repo, settings, network, privacy, alerts, mockk(), javax.inject.Provider { feed }
            ).doWork()
            if (!search && failure == null) {
                val waiting = spec.copy(due = System.currentTimeMillis() + 60_000L)
                repo.dao.save(WorkspaceRecord(id, AssistStore.KIND, "Virtual Assist", repo.json.encodeToString(waiting)))
                assertTrue(runWorker() is ListenableWorker.Result.Retry)
                assertEquals(waiting, store.decode(repo.dao.get(id)!!))
                assertTrue(db.chatRoomDao().getChatRooms().isEmpty())
                repo.dao.save(WorkspaceRecord(id, AssistStore.KIND, "Virtual Assist", repo.json.encodeToString(spec)))
            }
            assertTrue(runWorker() is ListenableWorker.Result.Retry)
            assertEquals(0, calls.get())
            every { privacy.snapshot() } returns PrivacyModeState()
            if (failure != null) {
                if (failure == Failure.VAULT) {
                    coEvery { vault.read(id) } throws SecretVaultException("key unavailable")
                } else {
                    coEvery { settings.fetchPlatformV2s() } throws IllegalStateException("settings unavailable")
                }
                assertTrue(runWorker() is ListenableWorker.Result.Retry)
                assertTrue(!store.decode(repo.dao.get(id)!!)!!.paused)
                every { params.runAttemptCount } returns 3
                val terminal = runWorker()
                val blocked = store.decode(repo.dao.get(id)!!)!!
                assertEquals(failure != Failure.PERIODIC, blocked.paused)
                assertTrue(!blocked.completed && blocked.chat == null && !blocked.unread)
                if (failure == Failure.VAULT) {
                    assertTrue(terminal is ListenableWorker.Result.Success)
                    assertEquals("Recreate this task on this device", blocked.status)
                } else {
                    assertTrue(terminal is ListenableWorker.Result.Failure)
                    assertEquals("Check this task and try again", blocked.status)
                }
                assertEquals(0, calls.get())
                verify(exactly = 0) { alerts.showAIResponseNotification(any(), any(), any(), any()) }
                return@runBlocking
            }
            val system = requireNotNull(app.getSystemService(android.app.NotificationManager::class.java))
            shadowOf(system).setNotificationsEnabled(!alertsBlocked)
            val result = runWorker()
            val state = store.decode(repo.dao.get(id)!!)!!
            if (homeOnly || revoked || changedModel || revokedAtDelivery || tightenFilter) {
                if (homeOnly) {
                    assertTrue(result is ListenableWorker.Result.Success)
                    assertTrue(state.completed && state.unread && state.deliveredAt > 0)
                    assertTrue(runWorker() is ListenableWorker.Result.Success)
                    assertEquals(state, store.decode(repo.dao.get(id)!!))
                } else {
                    assertTrue(result is ListenableWorker.Result.Retry)
                    assertFalse(state.completed || state.unread)
                }
                assertTrue(state.chat == null && db.chatRoomDao().getChatRooms().isEmpty())
                assertEquals(if (revokedAtDelivery || tightenFilter) 1 else 0, calls.get())
                verify(exactly = 0) { alerts.showAIResponseNotification(any(), any(), any(), any()) }
                return@runBlocking
            }
            assertTrue("result = $result, status = ${state.status}", result is ListenableWorker.Result.Success)
            val chat = requireNotNull(state.chat) { "Missing briefing, task = $state, calls = $calls" }
            assertTrue(state.completed && state.unread)
            assertEquals(AssistProfileResolver.select(AssistPreferences(), profile).profileRevision, state.profileRevision)
            assertEquals(chat, repo.dao.list("assist_chat").single().chatId)
            val reply = db.agentPersistenceDao().rawGetMessages(chat).single { it.platformType != null }
            assertTrue(reply.content.contains(if (search) "docs.blender.org" else "Blender"))
            assertTrue(runWorker() is ListenableWorker.Result.Success)
            if (alertsBlocked) {
                verify(exactly = 0) { alerts.showAIResponseNotification(any(), any(), any(), any()) }
            } else {
                verify(exactly = 1) { alerts.showAIResponseNotification(chat.toString(), any(), "Virtual Assist", any()) }
            }
            assertEquals(if (search) 1 else 0, calls.get())
        } finally {
            client.close()
            db.close()
        }
    }

    @Test fun addingCanResumeWhenAnOldTaskIsRemovedAfterTheLimit() {
        val store = mockk<AssistStore>()
        val settings = mockk<SettingRepository>()
        val privacy = mockk<PrivacyModeStore>()
        val memory = mockk<FactVaultRepository>()
        val profile = PlatformV2(uid = "profile", name = "Testing", enabled = true, model = "chat")
        val task = AssistTask(profile.uid, 1L, profileRevision = AssistProfileResolver.select(AssistPreferences(), profile).profileRevision)
        coEvery { settings.fetchPlatformV2s() } returns listOf(profile)
        val ready = CompletableDeferred<Unit>()
        var attempts = 0
        var saved = 0
        every { store.options } returns MutableStateFlow(AssistOptions(enabled = true))
        every { store.items } returns flowOf(emptyList())
        every { privacy.state } returns MutableStateFlow(PrivacyModeState())
        every { privacy.snapshot() } returns PrivacyModeState()
        every { memory.state } returns MutableStateFlow(FactVaultSnapshot())
        every { settings.observePlatformV2s() } returns flowOf(emptyList())
        coEvery { store.reconcile() } returns Unit
        coEvery { store.change("old", any()) } returns Unit
        coEvery { store.add("Meeting", task) } coAnswers {
            attempts++
            require(attempts > 1) { "Remove an older reminder or topic first." }
            ready.await()
        }
        val updates = mockk<AssistFeedStore>()
        every { updates.loaded } returns MutableStateFlow(true)
        every { updates.checking } returns MutableStateFlow(false)
        every { updates.state } returns MutableStateFlow(AssistFeedState())
        every { settings.observeFeatureSettings() } returns flowOf(AppFeatureSettings())
        coEvery { updates.restore() } returns Unit
        coEvery { memory.load() } returns Unit
        val vm = VirtualAssistViewModel(store, privacy, settings, memory, updates)
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        fun submit() {
            vm.add("Meeting", task) { saved++ }
            main.idle()
        }
        submit()
        assertTrue(vm.error.isNotBlank())
        assertFalse(vm.adding)
        assertEquals(0, saved)
        vm.remove(AssistItem("old", task, "Old reminder"))
        main.idle()
        assertTrue(vm.error.isEmpty())
        submit()
        assertTrue(vm.adding)
        submit()
        ready.complete(Unit)
        main.idle()
        assertFalse(vm.adding)
        assertEquals(2, attempts)
        assertEquals(1, saved)
    }
}
