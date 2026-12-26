package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedState
import dev.chungjungsoo.gptmobile.data.workspace.AssistFollow
import dev.chungjungsoo.gptmobile.data.workspace.AssistFollowNotice
import dev.chungjungsoo.gptmobile.data.workspace.AssistPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class AssistFollowFeedbackTest {
    private val follow = AssistFollow("test", "Test team", 1_000, sourceChat = 75, sourceMessage = 42)

    @Test fun onlyTheSourceChatCanConsumeTheNoticeOnceIncludingDuringFirstChatCreation() = runTest {
        suspend fun notice(chat: Int) = withTimeoutOrNull(100) { AssistFollowNotice.forChat(chat).first() }
        AssistFollowNotice.added(follow)
        assertNull(notice(99))
        val notice = requireNotNull(notice(75))
        assertEquals(42, notice.message)
        assertFalse(notice.fresh(notice.created + 12_000_000_001L))
        assertNull(notice(75))
        AssistFollowNotice.added(follow.copy(sourceChat = 0))
        AssistFollowNotice.added(follow.copy(pinned = true))
        assertNull(notice(75))
    }

    @Test fun privacyAndReplacementRevokeTheOriginalUndoTarget() {
        val notice = AssistFollowNotice.Event(75, 42, 1_000, 0)
        val feed = AssistFeedState(preferences = AssistPreferences(learning = true, autoTeams = true), follows = listOf(follow))
        assertEquals(follow, notice.followIn(feed))
        assertNull(notice.followIn(AssistFeedState(configured = true)))
        assertNull(notice.followIn(feed.copy(preferences = AssistPreferences())))
        for (changed in listOf(follow.copy(paused = true), follow.copy(pinned = true), follow.copy(started = 2_000), follow.copy(sourceMessage = 99))) {
            assertNull(notice.followIn(feed.copy(follows = listOf(changed))))
        }
    }
}
