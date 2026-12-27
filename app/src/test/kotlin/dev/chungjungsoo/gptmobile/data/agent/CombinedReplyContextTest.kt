package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatResponseActionParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedReplyContextTest {
    @Test fun singleAndBatchTapsKeepOnlyTheRelevantHistory() {
        val turns = listOf("History of Portugal", "How does Room handle transactions?")
        val single = requireNotNull(ChatResponseActionParser.answerRequest("What happens if a write fails?"))
        val batch = requireNotNull(ChatResponseActionParser.answerRequest("Please address each of these: How do rollbacks work?; Can I nest transactions?"))
        assertEquals(listOf(1), CombinedTaskContract.relevantHistoryIndices(single, turns))
        assertEquals(listOf(1, 2), CombinedTaskContract.relevantHistoryIndices(batch, turns + single))
        assertEquals("FOLLOW_UP", CombinedTaskContract.from(single, turns.last()).relationship)
        assertTrue(CombinedTaskContract.relevantHistoryIndices("What is a compiler?", turns + single).isEmpty())
    }

    @Test fun promptKeepsTheSharedQuestionFormatAndAnswerFirstPolicy() {
        assertTrue(CHAT_QUICK_REPLY_INSTRUCTION.contains("Finish the answer first"))
        assertTrue(CHAT_QUICK_REPLY_INSTRUCTION.contains("Next questions:"))
        assertTrue(CHAT_QUICK_REPLY_INSTRUCTION.contains("Never assume user facts"))
    }
}
