package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTurnKeysTest {
    private fun prompt(id: Int, createdAt: Long, text: String = "Question") = MessageV2(id = id, chatId = 1, content = text, platformType = null, createdAt = createdAt)

    @Test
    fun savingAPromptKeepsItsKeyForTheWholeSession() {
        val keys = ChatTurnKeys()
        val first = keys.key(prompt(0, 100), 2)
        assertEquals(first, keys.key(prompt(41, 100), 2))
        val second = keys.key(prompt(0, 160), 3)
        assertNotEquals(first, second)
        // The earlier turn keeps its place while the next one is sent, saved and paged.
        assertEquals(first, keys.key(prompt(41, 100), 2))
        assertEquals(second, keys.key(prompt(42, 160), 3))
        assertEquals(first, keys.key(prompt(41, 100), 22))
        assertTrue(keys.sentHere(prompt(42, 160)))
    }

    @Test
    fun savedMessagesUseTheirIdAndNeverTakeADraftKey() {
        val keys = ChatTurnKeys()
        assertEquals("message-7", keys.key(prompt(7, 100), 0))
        assertFalse(keys.sentHere(prompt(7, 100)))
        keys.key(prompt(0, 200), 1)
        assertEquals("message-8", keys.key(prompt(8, 150), 1))
        assertEquals("message-9", keys.key(prompt(9, 200), 0))
    }

    @Test
    fun savingTheFirstMessageIsNotAnotherConversation() {
        val keys = ChatTurnKeys()
        val new = keys.conversation(0)
        assertEquals(new, keys.conversation(12))
        assertNotEquals(new, keys.conversation(13))
    }
}
