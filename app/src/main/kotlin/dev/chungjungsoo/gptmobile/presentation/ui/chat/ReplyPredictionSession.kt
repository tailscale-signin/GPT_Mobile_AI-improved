package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.queue.DurablePromptQueue
import dev.chungjungsoo.gptmobile.data.workspace.ReplyLearningGrant
import dev.chungjungsoo.gptmobile.data.workspace.ReplyPredictionStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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

internal data class SentWording(val turn: ReplyTurn, val reply: Int, val revision: Long, val grant: ReplyLearningGrant)

/** This instance belongs to one ChatViewModel. The admission receipt owns its frozen answer even after the UI moves on. */
internal class ReplyPredictionSession(
    val store: ReplyPredictionStore,
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher = Dispatchers.IO
) {
    private val pending = MutableStateFlow<SentWording?>(null)
    val offer = pending.asStateFlow()
    private var current: ReplyTurn? = null
    private var accepted: Pair<Int, String>? = null

    fun bind(turn: ReplyTurn?) {
        // Switching profiles changes the answer, but the chat still owns the same editable draft.
        if (turn != null && accepted?.first != turn.chat) clearDraft()
        current = turn
    }

    fun clearDraft() {
        accepted = null
    }

    fun accept(item: ComposerPrediction) {
        val turn = current?.takeIf { it.key == item.id } ?: return
        accepted = turn.chat to item.text
    }

    fun dismiss(item: ComposerPrediction, ids: List<Long>) {
        val turn = current?.takeIf { it.key == item.id } ?: return
        background { store.dismiss(turn.chat, turn.answer, ids) }
    }

    fun capture(chat: Int): Receipt? {
        val turn = current?.takeIf { it.chat == chat } ?: return null
        val grant = store.learningGrant() ?: return null
        return Receipt(turn, accepted?.takeIf { it.first == chat }?.second, grant)
    }

    // Hands-free chat can be active without a composed text field. Only an admitted
    // transcript can reach the same source checks as a typed reply.
    fun transcript(source: MessageV2): Receipt = Receipt(ReplyTurn(source), null, store.learningGrant())

    internal inner class Receipt(private val turn: ReplyTurn, private val inserted: String?, private val captured: ReplyLearningGrant?) {
        private val coldStart = captured == null && store.settings.value.revision == 0L

        fun saved(chat: Int, messageId: Int) {
            if (chat != turn.chat || messageId <= 0) return
            background {
                // A first spoken turn can precede the initial vault read. Only the original
                // persisted consent is eligible, never a grant issued after the utterance.
                if (coldStart) store.load()
                val grant = captured ?: store.learningGrant()?.takeIf { coldStart && it.revision == 0L } ?: return@background
                if (store.record(chat, turn.answer, messageId, inserted, grant = grant)) {
                    val item = SentWording(turn, messageId, store.settings.value.revision, grant)
                    pending.value = item
                    // The deadline survives hidden controls, screen rotation and draft edits.
                    delay(15_000)
                    pending.compareAndSet(item, null)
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
                store.record(item.turn.chat, item.turn.answer, item.reply, remember = true, grant = item.grant)
            }
        }
    }

    private fun background(action: suspend () -> Unit) {
        scope.launch(worker) {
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
