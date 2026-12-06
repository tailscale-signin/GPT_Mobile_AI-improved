package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class TranscriptWindow(val turns: Int = PAGE_TURNS, val end: Int? = null, val latestJump: Int = 0) {
    fun expanded() = (turns + PAGE_TURNS).coerceAtMost(MAX_TURNS)

    companion object {
        const val PAGE_TURNS = 40
        const val MAX_TURNS = 120
    }
}

/** Owns bounded navigation and rejects readbacks from a replaced conversation or page. */
internal class ConversationTranscriptController(
    private val scope: CoroutineScope,
    private val chatId: () -> Int,
    private val oldestUserId: () -> Int?,
    private val olderEnd: suspend (Int, Int, Int) -> Int?,
    private val newerEnd: suspend (Int, Int, Int) -> Int?,
    private val notice: (String) -> Unit
) {
    val window = MutableStateFlow(TranscriptWindow())

    fun older() {
        val page = window.value
        if (page.turns < TranscriptWindow.MAX_TURNS) {
            window.compareAndSet(page, page.copy(turns = page.expanded()))
            return
        }
        val owner = chatId()
        val first = oldestUserId() ?: return
        scope.launch {
            try {
                val end = olderEnd(owner, first, TranscriptWindow.MAX_TURNS - TranscriptWindow.PAGE_TURNS - 1) ?: return@launch
                if (owner == chatId()) window.compareAndSet(page, page.copy(end = end))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (owner == chatId() && window.value == page) notice("Older messages could not be loaded. Try again.")
            }
        }
    }

    fun newer() {
        val page = window.value
        val end = page.end ?: return
        val owner = chatId()
        scope.launch {
            try {
                val next = newerEnd(owner, end, TranscriptWindow.PAGE_TURNS)
                if (owner == chatId()) window.compareAndSet(page, page.copy(end = next))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (owner == chatId() && window.value == page) notice("Newer messages could not be loaded. Try again.")
            }
        }
    }

    fun latest() = window.update { TranscriptWindow(latestJump = it.latestJump + 1) }
}

internal fun oldestTranscriptUserId(messages: List<MessageV2>): Int? = messages.asSequence().map { it.id }.filter { it > 0 }.minOrNull()
