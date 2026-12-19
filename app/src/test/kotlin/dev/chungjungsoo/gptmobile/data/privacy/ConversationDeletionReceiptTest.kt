package dev.chungjungsoo.gptmobile.data.privacy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationDeletionReceiptTest {
    @Test fun incompleteFileCleanupAndIndependentCopiesAreDisclosed() {
        val text = ConversationDeletionReceipt(2, 3, 1, 2, 1, true, true).summary()
        assertTrue(text.contains("file cleanup is incomplete"))
        assertTrue(text.contains("1 files still used"))
        assertTrue(text.contains("2 files outside app-owned storage"))
        assertTrue(text.contains("Saved memories were retained"))
        assertTrue(text.contains("Exported files, backups and remote Gateway or provider records are retained separately"))
        assertTrue(text.contains("Anonymous daily cost totals may remain"))
    }

    @Test fun unobservedCleanupDoesNotClaimDerivedDataOrMemoryWasErased() {
        val text = ConversationDeletionReceipt(1).summary()
        assertTrue(text.contains("cleanup was not recorded"))
        assertTrue(text.contains("memory removal was not confirmed"))
        assertFalse(text.contains("research records and conversation diagnostics were removed"))
    }

    @Test fun confirmedConversationMemoryRemovalDoesNotClaimExternalCopiesWereRemoved() {
        val text = ConversationDeletionReceipt(1, localCleanupObserved = true, savedMemoriesRetained = false).summary()
        assertTrue(text.contains("Conversation-linked saved memories were removed"))
        assertTrue(text.contains("this action does not delete them"))
    }
}
