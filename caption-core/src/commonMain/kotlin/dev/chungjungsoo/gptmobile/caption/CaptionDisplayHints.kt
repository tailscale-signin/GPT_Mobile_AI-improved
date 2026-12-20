package dev.chungjungsoo.gptmobile.caption

/**
 * Optional display metadata, isolated from acoustic commits, evidence and replay.
 * All offsets are validated against the stream's text and final PCM by the owner.
 */
internal class CaptionDisplayHints(private val capacity: Int, private val sampleRate: Int) {
    private data class Entry(val cue: CaptionCue, val phraseStart: Int, val words: Int)

    private val entries = ArrayDeque<Entry>()
    private val ids = mutableSetOf<String>()
    private var open = false
    private var extensions = 0

    fun append(cue: CaptionCue, text: String, openTail: Boolean, elapsedThrough: Long, upperFrame: Long): Boolean {
        if (cue.provenance != CaptionProvenance.SDK_ESTIMATE ||
            cue.endFrameExclusive <= elapsedThrough ||
            cue.endFrameExclusive - cue.startFrame > sampleRate * 4L ||
            cue.endCharExclusive - cue.startChar > 128 ||
            text.substring(cue.startChar, cue.endCharExclusive).any(Char::isWhitespace)
        ) {
            return false
        }
        val last = entries.lastOrNull()
        val previous = last?.cue
        if (previous != null && previous.id == cue.id) {
            // A closing packet can shorten the last estimate just before the next
            // word arrives. Only the unplayed tail may move. A revision cannot
            // re-open a closed interval or move its start or source coordinates.
            val shortening = !open &&
                !openTail &&
                cue.revision - previous.revision == 1L &&
                cue.endFrameExclusive < previous.endFrameExclusive &&
                cue.endFrameExclusive > upperFrame
            if ((!open && !shortening) ||
                extensions >= 128 ||
                previous.segment != cue.segment ||
                previous.range != cue.range ||
                previous.startFrame != cue.startFrame ||
                !shortening &&
                previous.endFrameExclusive > cue.endFrameExclusive ||
                previous.sourceRevision != cue.sourceRevision ||
                cue.revision - previous.revision !in 0L..1L
            ) {
                return false
            }
            if (previous.endFrameExclusive == cue.endFrameExclusive && openTail) return false
            entries[entries.lastIndex] = last.copy(cue = cue)
            extensions++
            open = openTail
            return true
        }
        if (cue.revision != 0L ||
            cue.id in ids ||
            previous != null &&
            (
                cue.startFrame < previous.endFrameExclusive ||
                    cue.segment < previous.segment ||
                    cue.segment == previous.segment &&
                    cue.startChar < previous.endCharExclusive &&
                    cue.range != previous.range
                )
        ) {
            return false
        }
        if (entries.size >= capacity) {
            // Never evict the currently playing hint in favor of faster generation.
            if (entries.first().cue.endFrameExclusive > elapsedThrough) return false
            ids.remove(entries.removeFirst().cue.id)
        }
        // Keep a stable phrase start while neighboring words arrive, even when the
        // clock only supports coarse following. Never bridge a missing source word.
        val continuation = last?.takeIf {
            it.words < 4 && cue.endCharExclusive - it.phraseStart <= 128 && adjacent(it.cue, cue, text)
        }
        entries.addLast(Entry(cue, continuation?.phraseStart ?: cue.startChar, (continuation?.words ?: 0) + 1))
        ids.add(cue.id)
        open = openTail
        extensions = 0
        return true
    }

    fun adjacent(previous: CaptionCue, next: CaptionCue, text: String): Boolean =
        previous.segment == next.segment &&
            next.startFrame - previous.endFrameExclusive in 0..sampleRate / 4L &&
            next.startChar - previous.endCharExclusive in 0..128 &&
            text[previous.endCharExclusive - 1] !in ".!?。！？" &&
            text.substring(previous.endCharExclusive, next.startChar).all(Char::isWhitespace)

    private fun indexAt(frame: Long): Int {
        val match = entries.binarySearchBy(frame) { it.cue.startFrame }
        return if (match >= 0) match else -match - 2
    }

    fun wordAt(frame: Long): CaptionCue? = entries.getOrNull(indexAt(frame))?.cue?.takeIf { frame < it.endFrameExclusive }

    fun phraseAt(frame: Long): Pair<Int, IntRange>? {
        val index = indexAt(frame)
        val entry = entries.getOrNull(index) ?: return null
        val next = entries.getOrNull(index + 1)
        if (frame >= entry.cue.endFrameExclusive && (next == null || next.words == 1)) return null
        return entry.cue.segment to (entry.phraseStart until entry.cue.endCharExclusive)
    }

    fun retireThrough(segment: Int) {
        while (entries.isNotEmpty() && entries.first().cue.segment <= segment) ids.remove(entries.removeFirst().cue.id)
    }

    fun clear() {
        entries.clear()
        ids.clear()
        open = false
        extensions = 0
    }
}
