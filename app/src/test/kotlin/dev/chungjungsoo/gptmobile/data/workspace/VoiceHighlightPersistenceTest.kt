package dev.chungjungsoo.gptmobile.data.workspace

import android.app.Application
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeState
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 36], application = Application::class)
class VoiceHighlightPersistenceTest {
    @Test fun concurrentClaimsWorkerRefreshRestartAndPrivacyRevocationShareOneReceipt() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        var saved: ByteArray? = null
        val vault = mockk<SecretVault>()
        coEvery { vault.read(AssistFeedStore.KEY) } answers { saved?.copyOf() }
        coEvery { vault.put(AssistFeedStore.KEY, any()) } answers { saved = secondArg<ByteArray>().copyOf() }
        val workspace = mockk<WorkspaceRepository>()
        every { workspace.json } returns Json { ignoreUnknownKeys = true }
        val tasks = mockk<AssistStore>()
        every { tasks.options } returns MutableStateFlow(AssistOptions(enabled = true, quiet = false))
        val privacy = mockk<PrivacyModeStore>()
        var policy = PrivacyModeState()
        every { privacy.snapshot() } answers { policy }
        val memory = MutableStateFlow(FactVaultSnapshot())
        fun store() = AssistFeedStore(app, vault, tasks, privacy, workspace)
        val feed = store()
        val now = System.currentTimeMillis()
        val follow = AssistFollow("topic", "Blender", now, pinned = true, team = false)
        val source = AssistSource("Blender releases new tools", "https://www.blender.org/news/new-tools", "The Blender team introduced three tools for creating materials.")
        val story = requireNotNull(AssistFeedRules.story(follow, listOf(source), now)).prepareForDelivery("profile", "revision")
        val preferences = AssistPreferences(voiceHighlights = true, voiceQuietStart = 0, voiceQuietEnd = 0)
        val (token, initial) = feed.read()
        assertTrue(feed.publish(token, 0, initial.withPreferences(preferences).copy(follows = listOf(follow), highlights = listOf(story)), memory))
        val (workerToken, workerState) = feed.read()
        assertTrue(feed.voiceEvent(story, VoiceHighlightEvent.CHECK, memory))
        assertTrue(feed.state.value === workerState)
        val claims = List(2) { async { feed.voiceEvent(story, VoiceHighlightEvent.SHOWN, memory) } }.awaitAll()
        assertEquals(1, claims.count { it })
        assertTrue(feed.voiceEvent(story, VoiceHighlightEvent.LISTENED, memory))
        assertTrue(feed.voiceEvent(story, VoiceHighlightEvent.SAVED, memory))
        assertTrue(feed.publish(workerToken, 0, workerState.copy(status = "Checked"), memory))
        val restarted = store()
        val restored = restarted.read().second
        assertEquals(listOf(story.deliveryKey), restored.opened)
        assertTrue(restored.voiceHistory.single().saved)
        assertFalse(restarted.voiceEvent(story, VoiceHighlightEvent.SHOWN, memory))
        policy = PrivacyModeState(enabled = true, revision = 1)
        assertFalse(restarted.voiceEvent(story, VoiceHighlightEvent.UNSAVED, memory))
        assertTrue(restarted.read().second.voiceHistory.single().saved)
    }
}
