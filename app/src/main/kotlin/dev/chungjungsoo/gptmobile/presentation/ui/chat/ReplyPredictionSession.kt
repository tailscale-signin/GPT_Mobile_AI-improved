package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.queue.DurablePromptQueue
import dev.chungjungsoo.gptmobile.data.workspace.ReplyPredictionStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Only identities survive recomposition. Never put a proposed reply in a Room draft or SavedStateHandle. */
internal data class ReplyTurn(val chat: Int, val answer: Int, val run: String?, val fence: Long) {
    val key = "$chat:$answer:$run:$fence"

    constructor(message: MessageV2) : this(message.chatId, message.id, message.currentRunId, message.ownershipFence)
}

internal data class SentWording(val turn: ReplyTurn, val reply: Int, val revision: Long)

/** This instance belongs to one ChatViewModel. The admission receipt owns its frozen answer even after the UI moves on. */
internal class ReplyPredictionSession(
    val store: ReplyPredictionStore,
    private val scope: CoroutineScope
) {
    private val pending = MutableStateFlow<SentWording?>(null)
    val offer = pending.asStateFlow()
    private var current: ReplyTurn? = null
    private var accepted: Pair<ReplyTurn, String>? = null

    fun bind(turn: ReplyTurn?) {
        if (turn != null && accepted?.first != turn) accepted = null
        current = turn
    }

    fun accept(item: ComposerPrediction) {
        val turn = current?.takeIf { it.key == item.id } ?: return
        accepted = turn to item.text
    }

    fun dismiss(item: ComposerPrediction, ids: List<Long>) {
        val turn = current?.takeIf { it.key == item.id } ?: return
        background { store.dismiss(turn.chat, turn.answer, ids) }
    }

    fun capture(chat: Int): Receipt? {
        val turn = current?.takeIf { it.chat == chat } ?: return null
        val prefs = store.settings.value
        if (!prefs.enabled || !prefs.learning) return null
        return Receipt(turn, accepted?.takeIf { it.first == turn }?.second)
    }

    // Hands-free chat can be active without a composed text field. Only an admitted
    // transcript can reach the same source checks as a typed reply.
    fun transcript(source: MessageV2): Receipt = Receipt(ReplyTurn(source), null, spoken = true)

    internal inner class Receipt(private val turn: ReplyTurn, private val inserted: String?, private val spoken: Boolean = false) {
        fun saved(chat: Int, messageId: Int) {
            if (chat != turn.chat || messageId <= 0) return
            background {
                if (spoken) store.load()
                if (store.record(chat, turn.answer, messageId, inserted)) {
                    pending.value = SentWording(turn, messageId, store.settings.value.revision)
                }
            }
        }

        // The Gateway goes through the durable queue even when it is idle. A queued draft
        // can still be removed. Wait for the row committed with the real user message.
        fun queued(queue: DurablePromptQueue, requestId: String) {
            background {
                val result = withTimeoutOrNull(15 * 60_000L) {
                    queue.observeRequest(turn.chat, requestId).first { it == null || it.userMessageId != null }
                }
                result?.userMessageId?.let { saved(turn.chat, it) }
            }
        }
    }

    fun finish(item: SentWording, remember: Boolean) {
        if (!pending.compareAndSet(item, null) || !remember) return
        background {
            if (store.settings.value.revision == item.revision) {
                store.record(item.turn.chat, item.turn.answer, item.reply, remember = true)
            }
        }
    }

    private fun background(action: suspend () -> Unit) {
        scope.launch(Dispatchers.IO) {
            try {
                action()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // A privacy change, unavailable vault or removed turn cannot interrupt dispatch.
                pending.value = null
            }
        }
    }
}
