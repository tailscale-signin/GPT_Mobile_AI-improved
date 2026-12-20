package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class CombinedReplyRatingTest {
    @Test
    fun ratingsPersistAcrossReloadsButStayWithTheirAnswerAndRun() {
        val reply = MessageV2(content = "answer", platformType = "writer", id = 3, chatId = 1, currentRunId = "combined-synthesis:a")
        val key = combinedRatingKey(reply, "body")
        assertEquals(key, combinedRatingKey(reply.copy(), "body"))
        assertNotEquals(key, combinedRatingKey(reply, "edit"))
        assertNotEquals(key, combinedRatingKey(reply.copy(id = 4), "body"))
        assertNotEquals(key, combinedRatingKey(reply.copy(chatId = 2), "body"))
        assertNotEquals(key, combinedRatingKey(reply.copy(currentRunId = "combined-synthesis:b"), "body"))
    }
}
