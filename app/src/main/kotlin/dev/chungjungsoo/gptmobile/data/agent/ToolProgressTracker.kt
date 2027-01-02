package dev.chungjungsoo.gptmobile.data.agent

/** Deterministic activity summary; never invents model reasoning or copies tool payloads. */
class ToolProgressTracker {
    private val completed = linkedMapOf<String, Pair<String, Boolean>>()
    fun complete(callId: String, name: String, failed: Boolean): String? {
        if (completed.putIfAbsent(callId, name to failed) != null || completed.size % INTERVAL != 0) return null
        val recent = completed.values.toList().takeLast(INTERVAL)
        val names = recent.map { it.first.replace('_', ' ').take(64) }.distinct().take(4).joinToString(", ")
        val failures = recent.count { it.second }
        return "${completed.size} tool calls finished. Recent work: $names." +
            (if (failures > 0) " $failures of the last $INTERVAL calls failed." else "")
    }
    companion object {
        const val INTERVAL = 10
        const val SUMMARY_INSTRUCTION = "Progress checkpoint: before calling more tools, write a useful public update in <progress_update>...</progress_update>. Use two to four connected sentences when there is new evidence: name the specific finding or change, explain its practical effect, and say what you will check or change next. Mention a concrete file, feature or failing check only when observed. Separate a proposed change from an applied change and inspection from an executed test. Preserve blockers and uncertainty; do not invent success. Avoid operation-count recaps, generic reassurance and repeating your last update. If nothing material changed, keep the update to the current wait or blocker. Share conclusions and actions, never private reasoning, credentials or raw tool output. Close the tag and make the tool call in the same turn. If no call follows, skip the update and answer directly outside any tags. Never end with just a progress update."
    }
}

/** Separates public progress tags across arbitrary streaming chunk boundaries. */
class PublicProgressParser {
    companion object {
        /** Project the exact visible answer at a round boundary, including standalone space tokens. */
        internal fun answerBody(raw: String): String {
            if ("<progress_update>" !in raw) return raw
            return PublicProgressParser().accept(raw, flush = true).filterNot { it.first }.joinToString("") { it.second }
        }
    }

    internal data class Segment(val progress: Boolean, val text: String, val closesProgress: Boolean = false)

    private var pending = ""
    private var inside = false
    val hasPendingText: Boolean get() = pending.isNotEmpty()
    val insideProgress: Boolean get() = inside

    fun reset() {
        pending = ""
        inside = false
    }

    fun accept(chunk: String, flush: Boolean = false): List<Pair<Boolean, String>> =
        acceptSegments(chunk, flush).filter { it.text.isNotEmpty() }.map { it.progress to it.text }

    /** Closing boundaries survive even when a provider combines several public updates in one chunk. */
    internal fun acceptSegments(chunk: String, flush: Boolean = false): List<Segment> {
        pending += chunk
        val result = mutableListOf<Segment>()
        while (pending.isNotEmpty()) {
            val marker = if (inside) "</progress_update>" else "<progress_update>"
            val index = pending.indexOf(marker)
            if (index >= 0) {
                if (index > 0 || inside) result += Segment(inside, pending.substring(0, index), closesProgress = inside)
                pending = pending.substring(index + marker.length)
                inside = !inside
            } else {
                val keep = if (flush) 0 else (1 until marker.length).lastOrNull { pending.endsWith(marker.take(it)) } ?: 0
                val length = pending.length - keep
                if (length > 0) result += Segment(inside, pending.take(length))
                pending = pending.takeLast(keep)
                break
            }
        }
        return result
    }
}
