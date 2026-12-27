package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.presentation.ui.home.ChatListItem
import dev.chungjungsoo.gptmobile.presentation.ui.home.HomeViewModel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 36], application = Application::class)
class VoiceRoomPresentationTest {
    @get:Rule val compose = createComposeRule()
    private val room = ChatRoomV2(id = 42, createdAt = 1234, title = "Renamed conversation", privacyModeLocked = true)

    @Test fun coldStartPublishesSavedAndNewVoiceRoomsTogetherBeforeAnImmediateReopen() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = context.getSharedPreferences("voice_room_presentation", Context.MODE_PRIVATE)
        val saved = VoiceRoomIdentity(41, 1122)
        val created = requireNotNull(room.voiceIdentity())
        val next = VoiceRoomIdentity(43, 1345)
        assertTrue(preferences.edit().clear().putBoolean(saved.preferenceKey, true).commit())
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val store = VoiceRoomPresentationStore(object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                reading.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                return super.getSharedPreferences(name, mode)
            }
        })
        val firstSnapshot = async(Dispatchers.Unconfined) { withTimeout(10_000) { store.rooms.first { it != null } } }
        try {
            assertTrue(reading.await(5, TimeUnit.SECONDS))
            store.rememberVoiceRoom(created)
            store.rememberVoiceRoom(created)
            assertNull(store.rooms.value)
        } finally {
            release.countDown()
        }
        assertEquals(setOf(saved, created), firstSnapshot.await())
        store.rememberVoiceRoom(next)
        assertEquals(setOf(saved, created, next), store.rooms.value)
        withTimeout(5_000) {
            while (!preferences.getBoolean(created.preferenceKey, false) || !preferences.getBoolean(next.preferenceKey, false)) delay(10)
        }
    }

    @Test fun voiceMarkerSurvivesStoreRecreationAndDoesNotFollowAReusedId() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = VoiceRoomPresentationStore(context)
        val identity = requireNotNull(room.voiceIdentity())
        store.rememberVoiceRoom(identity)
        store.rememberVoiceRoom(identity)
        val restored = withTimeout(5_000) {
            store.rooms.first { identity in it.orEmpty() }
            val preferences = context.getSharedPreferences("voice_room_presentation", Context.MODE_PRIVATE)
            while (!preferences.getBoolean(identity.preferenceKey, false)) delay(10)
            VoiceRoomPresentationStore(context).rooms.first { it != null }.orEmpty()
        }
        assertEquals(VoiceChatEntry.RESUME, room.copy(isArchived = true).savedVoiceEntry(restored, -1))
        assertEquals(VoiceChatEntry.TRANSCRIPT, room.savedVoiceEntry(restored, 77))
        assertNull(room.copy(createdAt = 1235).savedVoiceEntry(restored, -1))
        assertNull(room.copy(isTemporary = true).savedVoiceEntry(restored, -1))
        assertNull(room.copy(id = 43, title = "Voice chat").savedVoiceEntry(restored, -1))
    }

    @Test fun voiceIconAndRowTapFollowTheSameIdentityAcrossUnreadAndGatewayChanges() {
        var rooms by mutableStateOf(emptySet<VoiceRoomIdentity>())
        var gateway by mutableStateOf(false)
        var opened: VoiceChatEntry? = null
        compose.setContent {
            MaterialTheme {
                ChatListItem(
                    room,
                    0,
                    HomeViewModel.ChatListState(chats = listOf(room), voiceRooms = rooms),
                    isGenerating = false,
                    hasUnreadResponse = !gateway,
                    usingPlatform = "My profile",
                    profileLabels = emptyList(),
                    isGateway = gateway,
                    onItemClick = { opened = room.savedVoiceEntry(rooms, -1) },
                    onItemLongClick = {}
                )
            }
        }
        compose.onNodeWithTag("ordinary_conversation_mode_SINGLE", useUnmergedTree = true).assertExists()
        compose.runOnIdle { rooms = setOf(requireNotNull(room.voiceIdentity())) }
        compose.onNodeWithTag("ordinary_conversation_mode_SINGLE", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Voice chat · unread reply", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("unread_reply", useUnmergedTree = true).assertExists()
        compose.onNodeWithText(room.title).performClick()
        compose.runOnIdle {
            assertEquals(VoiceChatEntry.RESUME, opened)
            gateway = true
        }
        compose.onNodeWithContentDescription("Gateway · Voice chat · read", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("gateway_conversation_cloud", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("conversation_privacy_badge", useUnmergedTree = true).assertExists()
    }
}
