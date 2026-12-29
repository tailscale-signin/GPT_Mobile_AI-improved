package dev.chungjungsoo.gptmobile.data.workspace

import android.app.Application
import androidx.room.Room
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeState
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VoiceRemindersTest {
    private val store = mockk<AssistStore>()
    private val privacy = mockk<PrivacyModeStore>()
    private val settings = mockk<SettingRepository>()
    private val options = MutableStateFlow(AssistOptions(enabled = true))
    private val profile = PlatformV2(uid = "selected", name = "Voice", enabled = true, model = "chat")
    private val command = "remind me in 30 mins to turn off the oven"
    private val reminders = VoiceReminders(RuntimeEnvironment.getApplication(), store, settings, privacy)

    init {
        every { store.options } returns options
        every { privacy.snapshot() } returns PrivacyModeState()
        coEvery { settings.fetchPlatformV2s() } returns listOf(profile.copy(uid = "other"), profile)
    }

    @Test fun voiceSchedulesOneOfflineReminderOnTheSelectedProfile() = runBlocking {
        val captured = slot<AssistTask>()
        coEvery { store.addIfAllowed("turn off the oven", capture(captured), any()) } returns Unit
        val before = System.currentTimeMillis()
        val response = requireNotNull(reminders.handle(command, "selected"))
        val now = System.currentTimeMillis()
        assertTrue(response.contains("30 minutes") && response.contains("Alerts are off"))
        val task = captured.captured
        assertTrue(task.due - 1_800_000L in before..now)
        val revision = AssistProfileResolver.select(AssistPreferences(), profile).profileRevision
        assertEquals(AssistTask("selected", task.due, profileRevision = revision), task)
        coVerify(exactly = 1) { store.addIfAllowed(any(), any(), any()) }
    }

    @Test fun blockedAssistantChannelWarnsWithoutRepeatingOrLosingTheReminder() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val system = requireNotNull(app.getSystemService(android.app.NotificationManager::class.java))
        val channel = android.app.NotificationChannel(
            dev.chungjungsoo.gptmobile.util.NotificationManager.CHANNEL_ID,
            "Virtual Assist",
            android.app.NotificationManager.IMPORTANCE_NONE
        )
        system.createNotificationChannel(channel)
        options.value = options.value.copy(notifications = true, quiet = false)
        coEvery { store.addIfAllowed(any(), any(), any()) } returns Unit
        val response = requireNotNull(reminders.handle(command, "selected"))
        assertTrue(response.contains("30 minutes") && response.contains("Android notifications are blocked"))
        assertFalse(response.contains("oven"))
        coVerify(exactly = 1) { store.addIfAllowed("turn off the oven", any(), any()) }
    }

    @Test fun registrationSurvivesStoreRecreationAndUsesOnlyAnOpaqueWorkId() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        if (!WorkManager.isInitialized()) WorkManager.initialize(app, Configuration.Builder().build())
        val manager = WorkManager.getInstance(app)
        val database = Room.inMemoryDatabaseBuilder(app, ChatDatabaseV2::class.java).build()
        val values = mutableMapOf<String, ByteArray>()
        val vault = object : SecretVault {
            override suspend fun read(secretRef: String) = values[secretRef]?.copyOf()
            override suspend fun put(secretRef: String, secret: ByteArray) {
                values[secretRef] = secret.copyOf()
            }
            override suspend fun delete(secretRef: String) {
                values.remove(secretRef)
            }
        }
        try {
            val workspace = WorkspaceRepository(database, vault)
            val tasks = AssistStore(app, workspace, vault)
            tasks.configure(AssistOptions(enabled = true))
            val bridge = VoiceReminders(app, tasks, settings, privacy)
            val reply = requireNotNull(bridge.handle(command, "selected"))
            assertTrue(reply, reply.contains("30 minutes"))
            val row = workspace.dao.list(AssistStore.KIND).single()
            assertFalse(row.payload.contains("oven"))
            val reopened = AssistStore(app, workspace, vault)
            assertEquals("turn off the oven", reopened.topic(row.id))
            val scheduled = manager.getWorkInfosForUniqueWork(row.id).get(5, TimeUnit.SECONDS).single()
            assertEquals(WorkInfo.State.ENQUEUED, scheduled.state)
            assertEquals(NetworkType.NOT_REQUIRED, scheduled.constraints.requiredNetworkType)
            assertTrue(scheduled.tags.contains(row.id))
            assertTrue(scheduled.tags.none { it.contains("oven") })
            assertTrue(scheduled.initialDelayMillis in 1_740_000L..1_800_000L)
            reopened.change(row.id) { null }
            assertTrue(values.isEmpty())

            // A revocation between vault write and scheduling must remove the new secret too.
            val revoked = bridge.handle(command, "selected") { values.isEmpty() }
            assertTrue(requireNotNull(revoked).contains("couldn't confirm"))
            assertTrue(workspace.dao.list(AssistStore.KIND).isEmpty())
            assertTrue(values.isEmpty())
        } finally {
            database.close()
        }
    }

    @Test fun disabledPrivateOrUnavailableProfileNeverSaves() = runBlocking {
        assertNull(reminders.handle("What did I tell you yesterday?", "selected"))
        assertTrue(requireNotNull(reminders.handle("remind me in thirty minutes", null)).contains("couldn't"))
        assertTrue(requireNotNull(reminders.handle(command, "disabled")).contains("profile"))
        coEvery { settings.fetchPlatformV2s() } returns listOf(profile.copy(batchMode = true))
        assertTrue(requireNotNull(reminders.handle(command, "selected")).contains("profile"))
        coEvery { settings.fetchPlatformV2s() } returns listOf(profile, profile)
        assertTrue(requireNotNull(reminders.handle(command, "selected")).contains("profile"))
        assertTrue(requireNotNull(reminders.handle(command, "selected") { false }).contains("unavailable"))
        every { privacy.snapshot() } returns PrivacyModeState(enabled = true)
        assertTrue(requireNotNull(reminders.handle(command, "selected")).contains("unavailable"))
        options.value = AssistOptions()
        assertTrue(requireNotNull(reminders.handle(command, "selected")).contains("off"))
        coVerify(exactly = 0) { store.addIfAllowed(any(), any(), any()) }
    }

    @Test fun revocationAndFailuresNeverProduceSuccessOrRemoteFallback() = runBlocking {
        coEvery { store.addIfAllowed(any(), any(), any()) } answers {
            val allowed = thirdArg<() -> Boolean>()
            assertTrue(allowed())
            every { privacy.snapshot() } returns PrivacyModeState(revision = 1L)
            assertFalse(allowed())
            error("no longer authorized")
        }
        assertTrue(requireNotNull(reminders.handle(command, null)).contains("couldn't confirm"))
        coEvery { store.addIfAllowed(any(), any(), any()) } throws AssistTaskLimitException()
        assertTrue(requireNotNull(reminders.handle(command, null)).contains("Remove an older task"))
        coEvery { store.addIfAllowed(any(), any(), any()) } throws CancellationException()
        assertTrue(runCatching { reminders.handle(command, null) }.exceptionOrNull() is CancellationException)
    }
}
