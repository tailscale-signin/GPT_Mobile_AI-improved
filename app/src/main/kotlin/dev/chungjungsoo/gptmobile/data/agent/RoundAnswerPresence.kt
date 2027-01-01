package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.conversation.AnswerProjection

/** Match the chat's progress separation before deciding whether another answer round is needed. */
internal class RoundAnswerPresence(private val sourceTranslation: Boolean = false) {
    companion object {
        fun visible(raw: String): Boolean = AnswerProjection.hasAnswer(PublicProgressParser.answerBody(raw))
    }

    private val progress = PublicProgressParser()
    private val candidate = StringBuilder()
    var hasAnswer: Boolean = false
        private set

    fun accept(text: String) {
        if (sourceTranslation) {
            hasAnswer = hasAnswer || text.isNotBlank()
        } else {
            // Keep observing tag state after the first answer: a later unfinished
            // progress block must not absorb the next provider round's response.
            acceptSegments(progress.accept(text))
        }
    }

    /** True requests a presentation boundary, without completing the task. */
    fun finish(): Boolean {
        if (sourceTranslation) return false
        val needsBoundary = progress.hasPendingText || progress.insideProgress
        acceptSegments(progress.accept("", flush = true))
        if (!hasAnswer) observeCandidate(final = true)
        progress.reset()
        return needsBoundary
    }

    fun replace(text: String) {
        progress.reset()
        candidate.clear()
        hasAnswer = if (sourceTranslation) text.isNotBlank() else visible(text)
    }

    private fun acceptSegments(segments: List<Pair<Boolean, String>>) {
        if (hasAnswer) return
        for ((isProgress, text) in segments) {
            if (isProgress) continue
            candidate.append(text)
            observeCandidate()
            if (hasAnswer) return
        }
    }

    private fun observeCandidate(final: Boolean = false) {
        val visible = AnswerProjection.text(candidate.toString()).trimStart()
        // Raw reasoning markup can arrive in fragments before the provider has
        // separated it. A partial opening marker is not yet a visible answer.
        if (visible.isNotBlank() && (final || !"<think>".startsWith(visible, ignoreCase = true))) {
            hasAnswer = true
            candidate.clear()
        }
    }
}
