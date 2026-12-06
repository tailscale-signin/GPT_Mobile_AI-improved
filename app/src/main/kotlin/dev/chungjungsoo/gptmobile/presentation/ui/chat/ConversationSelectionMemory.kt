package dev.chungjungsoo.gptmobile.presentation.ui.chat

/** Small navigation metadata survives page eviction without retaining reply text. */
internal class ConversationSelectionMemory {
    private val selected = LinkedHashMap<Int, Int>(256, 0.75f, true)

    fun retain(messageIds: List<Int>, indices: List<Int>) {
        messageIds.forEachIndexed { index, id -> if (id > 0) selected[id] = indices.getOrElse(index) { 0 } }
        while (selected.size > 256) selected.remove(selected.keys.first())
    }

    fun restore(messageIds: List<Int>): List<Int> = messageIds.map { selected[it] ?: 0 }
}
