package dev.chungjungsoo.gptmobile.data.privacy

import dev.chungjungsoo.gptmobile.data.context.DispatchPolicyChangedException
import dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationDispatchPolicyTest {
    private val room = ChatRoomV2(id = 28, title = "Draft", createdAt = 42)

    @Test fun onlyOrdinarySavedConversationsCanRetainRequestHistory() {
        assertFalse(null.allowsRequestHistory())
        assertFalse(room.copy(id = 0).allowsRequestHistory())
        for (temporary in listOf(false, true)) {
            for (locked in listOf(false, true)) {
                for (used in listOf(false, true)) {
                    val current = room.copy(isTemporary = temporary, privacyModeLocked = locked, privacyModeEnabled = used)
                    assertEquals(!temporary && !locked && !used, current.allowsRequestHistory())
                    assertEquals(locked, ConversationDispatchPolicy(current).locked)
                }
            }
        }
    }

    @Test fun queuedWorkRechecksDurableOwnerAfterSuspendingParentAndBeforeSending() = runBlocking {
        for (locked in listOf(true, false)) {
            val original = room.copy(privacyModeLocked = locked)
            val policy = ConversationDispatchPolicy(original)
            val changes = listOf(
                null,
                original.copy(id = 29),
                original.copy(createdAt = 43),
                original.copy(privacyModeLocked = !locked),
                original.copy(isTemporary = true)
            )
            for (changed in changes) {
                var current: ChatRoomV2? = original
                val parent = RequestAuthorizationGuard("saved") {
                    yield()
                    current = changed
                }
                val guard = policy.guard(parent) { id ->
                    assertEquals(28, id)
                    current
                }
                var sent = false
                val failure = runCatching {
                    guard.validate()
                    sent = true
                }.exceptionOrNull()
                assertTrue(failure is DispatchPolicyChangedException)
                assertFalse(sent)
            }
        }
    }

    @Test fun recordingFirstPrivateUseDoesNotInvalidateThePermanentLock() = runBlocking {
        val locked = room.copy(privacyModeLocked = true)
        val policy = ConversationDispatchPolicy(locked)
        policy.guard(null) { locked.copy(title = "Renamed", privacyModeEnabled = true) }.validate()
        assertFalse(policy.toString().contains(room.title))
    }
}
