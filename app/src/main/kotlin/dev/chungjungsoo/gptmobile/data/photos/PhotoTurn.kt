package dev.chungjungsoo.gptmobile.data.photos

import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * What the accepted message asks for, read together with the conversation. Tool selection sees one message at
 * a time, so it takes the answer from here. This never starts a search or grants a permission.
 */
internal class PhotoTurn private constructor(
    val intent: PhotoIntent,
    /** Showing the photos is the whole answer. */
    val onlyPhotos: Boolean
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PhotoTurn> {
        /** A recovered task keeps its [originalRequest]. "Retry" must not be read as the request itself. */
        fun from(turns: List<ConversationTurn>, originalRequest: String? = null): PhotoTurn {
            val current = turns.lastOrNull()
            val prompt = originalRequest ?: current?.userMessage?.content.orEmpty()
            val previous = if (originalRequest != null || current?.userMessage?.attachments.orEmpty().isNotEmpty()) emptyList() else turns.dropLast(1)
            val earlier = previous.map { it.userMessage.content }
            val reply = previous.lastOrNull()?.assistantMessage?.content.orEmpty()
            return PhotoTurn(PhotoIntent.of(prompt, earlier, reply), PhotoIntent.isOnlyPhotos(prompt, earlier, reply))
        }
    }
}
