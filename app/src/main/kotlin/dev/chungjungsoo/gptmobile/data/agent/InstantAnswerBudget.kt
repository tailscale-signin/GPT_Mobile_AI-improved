package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import java.util.concurrent.atomic.AtomicBoolean

/** Owned by one ordinary answer on one route. A transient retry, continuation and correction share one slot. */
internal class InstantAnswerBudget(private val now: () -> Long = System::nanoTime) {
    private val start = now()
    private val used = AtomicBoolean()
    private var spent = 0L
    private var hidden = 0L
    var usefulBytes = 0L
        private set
    val elapsedMillis: Long get() = (now() - start).coerceAtLeast(0) / 1_000_000

    fun observe(output: Int?, reasoning: Int?, bytes: Int) {
        val total = output?.coerceAtLeast(0) ?: 0
        spent += total
        hidden += reasoning?.coerceIn(0, total) ?: 0
        usefulBytes += bytes.coerceAtLeast(0)
    }

    fun acquire(): Boolean = elapsedMillis < 30_000 && spent < 2048 && used.compareAndSet(false, true)

    fun recoveryTokens(cap: Int): Int {
        val desired = if (spent == 0L) 1024L else 384L + hidden
        return minOf(cap.coerceAtLeast(1), desired.coerceIn(512L, 1024L).toInt(), (2048L - spent).coerceIn(1, 1024).toInt())
    }

    companion object {
        const val INSTRUCTION = "\nFor this short Instant answer, lead with the answer or a needed clarification. For ordinary questions, answer in one to three short sentences, normally under 60 words. Put the decisive fact first; stop as soon as the request is satisfied. Skip optional background, exhaustive research, URLs, headings and post-answer suggestions. No tools are attached. Do not imply live verification. Close any optional visual and all Markdown. Preserve explicit user requirements."
        private val more = Regex("""(?i)\b(?:detailed|comprehensive|complete|entire|every|all|essay|chapter|report|research|sources?|citations?|code|implement|write|story|continue|expand|rewrite|previous|above|attached|file|long|verbatim|step.by.step|latest|today|current)\b|[`\n]""")
        private val standalone = Regex("""(?i)^(?:(?:give me |tell me |explain |describe |summarize )?(?:a |the )?history of |what (?:is|was|are) |who (?:is|was) )[\p{L}\p{N} ,'’-]{2,160}[?.!]?$""")
        private val referential = Regex("""(?i)\b(?:that|it|this|these|they|them|their|those|my|our|its|his|her|he|she|same)\b""")

        // Lookup requests retain their search/evidence policy. They still need room for
        // visible output when hidden reasoning shares the completion allowance.
        fun reserveReasoning(effort: IntelligenceEffort, request: String, profileReasoning: Boolean, hasReasoningPreference: Boolean): Boolean =
            effort == IntelligenceEffort.INSTANT &&
                (simple(request) || (profileReasoning || hasReasoningPreference) && IntelligenceExecutionPolicy.briefLookup(request.trim()))

        /** A short visible answer does not imply a short total completion on shared-token routes.
         * Keep the latency hint on the visible portion and stay inside the original admission. */
        fun writerTokens(admitted: Int, compactLookup: Boolean, slowLookup: Boolean, sharedCompletion: Boolean): Int {
            val visible = when {
                !compactLookup -> 512
                slowLookup -> 192
                else -> 256
            }
            val ceiling = IntelligenceEffort.INSTANT.budget.output
            val reserve = if (sharedCompletion) ceiling / 2 else 0
            return minOf(admitted.takeIf { it > 0 } ?: ceiling, ceiling, visible + reserve)
        }

        fun simple(request: String): Boolean = request.length in 3..320 &&
            !more.containsMatchIn(request) &&
            !SafetyCriticalIntent.needsEvidence(request) &&
            !IntelligenceExecutionPolicy.briefLookup(request) &&
            unrestrictedIntelligenceProse(request)

        /** Discard just the redundant, adjacent standalone answer. Leave contextual turns and source history intact. */
        fun distinctTurns(turns: List<ConversationTurn>): List<ConversationTurn> {
            val current = turns.lastOrNull()?.takeIf { it.isCurrentTurn } ?: return turns
            val request = current.userMessage.content.trim()
            if (!standalone.matches(request) || referential.containsMatchIn(request)) return turns
            val previous = turns.dropLast(1).lastOrNull()?.takeUnless { it.isCurrentTurn } ?: return turns
            val answer = previous.assistantMessage ?: return turns
            if (previous.userMessage.content.trim() != request ||
                answer.content.length < 1024 ||
                answer.attachments.isNotEmpty() ||
                listOf(previous, current).any {
                    it.userMessage.attachments.isNotEmpty() || it.sourceArtifactDigests.isNotEmpty() || it.sourceArtifactTextDigest != null
                }
            ) {
                return turns
            }
            return turns.dropLast(2) + current
        }
    }
}
