package dev.chungjungsoo.gptmobile.data.photos

import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoTurnTest {
    private fun turn(prompt: String, reply: String? = null) = ConversationTurn(
        MessageV2(content = prompt, platformType = null),
        reply?.let { MessageV2(content = it, platformType = "fixture") },
        isCurrentTurn = reply == null
    )

    @Test
    fun theWholeConversationDecidesWhatAShortReplyMeans() {
        val history = listOf(turn("Show me pictures of a castle", "Which castle do you mean?"), turn("For the previous question, I choose Chambord", "You can find it on a gallery site."))
        val photos = PhotoTurn.from(history + turn("Display it in app"))
        assertEquals(PhotoIntent.REQUESTED, photos.intent)
        assertTrue(photos.onlyPhotos)
        assertEquals(PhotoIntent.NONE, PhotoTurn.from(listOf(turn("Display it in app"))).intent)
        assertEquals(PhotoIntent.NONE, PhotoTurn.from(emptyList()).intent)
    }

    @Test
    fun aRecoveredTaskIsReadFromItsOriginalRequest() {
        val history = listOf(turn("Show me pictures of a castle", "Here you go."))
        val recovered = PhotoTurn.from(history + turn("try again"), originalRequest = "Summarize the report")
        assertEquals(PhotoIntent.NONE, recovered.intent)
        assertFalse(recovered.onlyPhotos)
        assertEquals(PhotoIntent.REQUESTED, PhotoTurn.from(listOf(turn("Retry")), originalRequest = "Show me pictures of a castle").intent)
    }
}
