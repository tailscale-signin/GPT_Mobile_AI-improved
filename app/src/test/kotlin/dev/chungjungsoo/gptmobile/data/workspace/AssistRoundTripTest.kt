package dev.chungjungsoo.gptmobile.data.workspace

import android.app.Application
import androidx.room.Room
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeState
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import dev.chungjungsoo.gptmobile.data.security.SecretVaultException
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
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AssistRoundTripTest {
    @Test fun reminder() = runScenario(false)

    @Test fun automaticPublicSearch() = runScenario(true)

    @Test fun inaccessibleTopicPausesOneTimeTask() = runScenario(false, Failure.VAULT)

    @Test fun exhaustedSettingsRetriesPauseOneTimeTask() = runScenario(true, Failure.SETTINGS)

    @Test fun temporarySettingsFailureKeepsPeriodicSchedule() = runScenario(true, Failure.PERIODIC)

    private enum class Failure { VAULT, SETTINGS, PERIODIC }

    private fun runScenario(search: Boolean, failure: Failure? = null) = runBlocking {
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
            coEvery { settings.getFeatureSettings() } returns AppFeatureSettings(backgroundGeneration = true)
            coEvery { network.searchClient() } returns client
            every { privacy.snapshot() } returns PrivacyModeState(enabled = true)
            val repo = WorkspaceRepository(db, vault)
            val store = AssistStore(app, repo, vault)
            store.configure(AssistOptions(enabled = true, notifications = true, quiet = false))
            val spec = AssistTask(profile.uid, 1L, hours = if (failure == Failure.PERIODIC) 24 else 0, search = search)
            repo.dao.save(WorkspaceRecord(id, AssistStore.KIND, "Virtual Assist", repo.json.encodeToString(spec)))
            suspend fun runWorker() = AssistWorker(app, params, store, repo, settings, network, privacy, alerts).doWork()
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
            val result = runWorker()
            val state = store.decode(repo.dao.get(id)!!)!!
            assertTrue("result = $result, status = ${state.status}", result is ListenableWorker.Result.Success)
            val chat = requireNotNull(state.chat) { "Missing briefing, task = $state, calls = $calls" }
            assertTrue(state.completed && state.unread)
            val reply = db.agentPersistenceDao().rawGetMessages(chat).single { it.platformType != null }
            assertTrue(reply.content.contains(if (search) "docs.blender.org" else "Blender"))
            assertTrue(runWorker() is ListenableWorker.Result.Success)
            verify(exactly = 1) { alerts.showAIResponseNotification(chat.toString(), any(), "Virtual Assist", any()) }
            assertEquals(if (search) 1 else 0, calls.get())
        } finally {
            client.close()
            db.close()
        }
    }
}
