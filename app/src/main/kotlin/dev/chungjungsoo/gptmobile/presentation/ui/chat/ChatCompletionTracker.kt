package dev.chungjungsoo.gptmobile.presentation.ui.chat

/** The selected answer can finish before a sibling profile or before its text is committed. */
internal data class ChatCompletionSignal(val runId: String?, val live: Boolean, val ready: Boolean)

/** One instance per room and prompt. Historical loads and selecting another tab are not completions. */
internal class ChatCompletionTracker {
    private var observed: String? = null
    private var awaitingIdentity = false
    private var delivered: String? = null

    fun consume(signal: ChatCompletionSignal): Boolean {
        if (signal.live) {
            observed = signal.runId
            awaitingIdentity = signal.runId == null
            return false
        }
        val run = signal.runId ?: return false
        if (awaitingIdentity) {
            observed = run
            awaitingIdentity = false
        }
        if (!signal.ready || observed != run || delivered == run) return false
        delivered = run
        observed = null
        return true
    }
}
