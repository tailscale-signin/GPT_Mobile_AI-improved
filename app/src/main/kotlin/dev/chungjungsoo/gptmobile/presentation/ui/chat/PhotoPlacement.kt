package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.photos.PhotoGroup
import java.text.Normalizer
import java.util.Locale

/** One uninterrupted passage of the answer and the photo rows drawn directly below it. */
internal data class PhotoPassage(val text: String, val start: Int, val groups: List<PhotoGroup> = emptyList(), val named: Boolean = false)

internal data class PhotoLayout(val passages: List<PhotoPassage>, val rest: List<PhotoGroup>)

/**
 * Places photo rows beside the words they belong to. Text is never changed, only split between blocks, so
 * copying, speech, search and saved highlights keep seeing one answer.
 *
 * One row follows the opening paragraph. Several rows each follow the first section that names their subject.
 */
internal object PhotoPlacement {
    /** [prose] is false for a heading or a line that is only a bold label. */
    private data class Block(val start: Int, val end: Int, val text: String, val prose: Boolean)

    private val headingLine = Regex("""^ {0,3}#{1,6} +\S""")
    private val labelLine = Regex("""^\s*(?:\d{1,2}[.)] +)?\*\*[^*\n]{2,120}\*\*[:.]?\s*$""")
    private val fenceLine = Regex("""^ {0,3}(`{3,}|~{3,})""")
    private val words = Regex("""[\p{L}\p{N}]+""")
    private val portrait = Regex("""(?i)\b(?:portrait|headshot|close[- ]up)\b""")
    private val marks = Regex("""\p{M}+""")
    private val fillers = setOf("the", "and", "of", "in", "at", "on", "de", "da", "do", "la", "le", "les", "el", "los", "del", "du", "des", "photo", "photos", "picture", "pictures", "view", "views")

    /** A short prose introduction and one portrait can share a row without crowding long answers. */
    fun isCompactPortraitLead(passage: PhotoPassage): Boolean =
        passage.start == 0 &&
            passage.text.trim().length in 1..160 &&
            passage.text.lineSequence().none { headingLine.containsMatchIn(it) } &&
            passage.groups.singleOrNull()?.let { group -> group.photos.size == 1 && portrait.containsMatchIn(group.title) } == true &&
            passage.text.lineSequence().none { it.trimStart().startsWith("|") || fenceLine.containsMatchIn(it) || listLine.containsMatchIn(it) }

    fun layout(text: String, groups: List<PhotoGroup>, streaming: Boolean): PhotoLayout {
        if (groups.isEmpty()) return PhotoLayout(listOf(PhotoPassage(text, 0)), emptyList())
        val blocks = blocks(text)
        // The last block can still grow while the answer streams. Anchoring to it would move the row.
        val settled = if (streaming) blocks.dropLast(1) else blocks
        val anchors = sortedMapOf<Int, MutableList<PhotoGroup>>()
        val rest = mutableListOf<PhotoGroup>()
        val named = mutableSetOf<Int>()
        if (groups.size == 1) {
            val match = singleAnchor(settled, groups.single(), streaming)
            if (match == null) {
                rest += groups
            } else {
                anchors.getOrPut(match.first) { mutableListOf() } += groups
                if (match.second) named += match.first
            }
        } else {
            val subjects = subjects(groups)
            groups.forEachIndexed { index, group ->
                val lead = settled.indices.firstOrNull { settled[it].prose }
                val person = terms(portrait.replace(group.title, " "))
                val hero = index == 0 &&
                    portrait.containsMatchIn(group.title) &&
                    lead != null &&
                    person.size >= 2 &&
                    named(terms(settled[lead].text), person.toList())
                val match = if (hero && lead != null) lead to true else anchor(settled, index, subjects, streaming)
                if (match == null) {
                    rest += group
                } else {
                    anchors.getOrPut(match.first) { mutableListOf() } += group
                    if (match.second) named += match.first
                }
            }
        }
        if (anchors.isEmpty()) return PhotoLayout(listOf(PhotoPassage(text, 0)), rest)
        val passages = mutableListOf<PhotoPassage>()
        var start = 0
        for ((index, placed) in anchors) {
            // The separating blank lines go to the next passage, so offsets still cover the whole answer.
            val end = settled[index].end
            passages += PhotoPassage(text.substring(start, end), start, placed.toList(), index in named && placed.size == 1)
            start = end
        }
        if (start < text.length) passages += PhotoPassage(text.substring(start), start)
        return PhotoLayout(passages, rest)
    }

    /** Prefer the first settled mention, so a later heading cannot move an already displayed row.
     * An unmatched photo stays separate instead of implying that it depicts the opening claim. */
    private fun singleAnchor(blocks: List<Block>, group: PhotoGroup, streaming: Boolean): Pair<Int, Boolean>? {
        val subject = terms(portrait.replace(group.title.substringBefore(','), " ")).toList()
        if (subject.isEmpty()) return null
        for ((index, block) in blocks.withIndex()) {
            val present = terms(block.text)
            if (!named(present, subject) && !roughlyNamed(present, subject)) continue
            if (block.prose) return index to true
            val next = blocks.getOrNull(index + 1)
            if (next == null) return if (streaming) null else index to true
            if (next.prose) return index + 1 to true
        }
        return null
    }

    /** The block to draw below, and whether a heading above it already names this subject alone. */
    private fun anchor(blocks: List<Block>, index: Int, subjects: List<List<String>>, streaming: Boolean): Pair<Int, Boolean>? {
        val subject = subjects[index]
        if (subject.isEmpty()) return null
        val structured = blocks.any { !it.prose }
        var best: Pair<Int, Boolean>? = null
        var bestRank = Int.MAX_VALUE
        for ((position, block) in blocks.withIndex()) {
            val present = terms(block.text)
            val exact = named(present, subject)
            if (!exact && !roughlyNamed(present, subject)) continue
            // A title or introduction that lists every subject is not the section for one of them.
            val alone = subjects.withIndex().none { (other, words) -> other != index && words.isNotEmpty() && named(present, words) }
            if (streaming && (!alone || block.prose && (structured || position == 0))) continue
            val target = if (block.prose) {
                position
            } else {
                // Draw below the section's first paragraph. A heading with nothing after it yet keeps waiting.
                val next = blocks.getOrNull(position + 1)
                if (next == null) {
                    if (streaming) continue
                    position
                } else if (next.prose) {
                    position + 1
                } else {
                    position
                }
            }
            val rank = (if (alone) 0 else 4) + (if (block.prose) 2 else 0) + (if (exact) 0 else 1)
            if (rank < bestRank) {
                bestRank = rank
                best = target to (!block.prose && alone)
            }
        }
        return best
    }

    private fun matches(present: Set<String>, word: String) =
        word in present || word.length > 3 && present.any { it.length > 3 && (it.startsWith(word) || word.startsWith(it)) }

    private fun named(present: Set<String>, subject: List<String>) = subject.all { matches(present, it) }

    /** "Eiffel Tower Paris" belongs under "The Eiffel Tower". The leading word must match so two bridges stay apart. */
    private fun roughlyNamed(present: Set<String>, subject: List<String>) =
        matches(present, subject.first()) && subject.count { matches(present, it) } * 2 >= subject.size

    /** A word in every subject, such as the city in "Louvre Paris" and "Montmartre Paris", cannot tell rows apart. */
    private fun subjects(groups: List<PhotoGroup>): List<List<String>> {
        val all = groups.map { terms(it.title.substringBefore(',')).toList() }
        val common = all.map { it.toSet() }.reduce { left, right -> left intersect right }
        return all.map { words -> words.filterNot { it in common }.ifEmpty { words } }
    }

    private fun terms(value: String): Set<String> = words.findAll(marks.replace(Normalizer.normalize(value, Normalizer.Form.NFD), "").lowercase(Locale.ROOT))
        .map { it.value }.filterNot { it.length < 2 || it in fillers }.toCollection(linkedSetOf())

    /** Blank lines separate blocks, except inside fences, tables and lists, which must stay whole. */
    private fun blocks(text: String): List<Block> {
        val result = mutableListOf<Block>()
        var start = -1
        var end = 0
        var fence: String? = null
        var offset = 0
        fun flush() {
            if (start >= 0) {
                val value = text.substring(start, end)
                val line = value.trim('\n')
                result += Block(start, end, value, prose = !headingLine.containsMatchIn(line) && !labelLine.matches(line))
            }
            start = -1
        }
        for (line in text.split('\n')) {
            val lineEnd = minOf(offset + line.length + 1, text.length)
            val marker = fenceLine.find(line)?.groupValues?.get(1)
            if (fence == null && line.isBlank()) {
                flush()
            } else {
                val standalone = fence == null && (headingLine.containsMatchIn(line) || labelLine.matches(line))
                if (standalone) flush()
                if (start < 0) start = offset
                end = lineEnd
                if (marker != null) {
                    fence = when {
                        fence == null -> marker
                        marker.first() == fence.first() && marker.length >= fence.length -> null
                        else -> fence
                    }
                }
                if (standalone) flush()
            }
            offset += line.length + 1
        }
        flush()
        return joinLists(result)
    }

    private val listLine = Regex("""^\s*(?:[-*+]|\d{1,3}[.)])\s+\S""")
    private val continued = Regex("""^(?: {2,}|\t)\S""")

    /** A loose list has blank lines between its items. Splitting there would restart its numbering. */
    private fun joinLists(blocks: List<Block>): List<Block> {
        val result = mutableListOf<Block>()
        for (block in blocks) {
            val last = result.lastOrNull()
            val item = listLine.containsMatchIn(block.text) || continued.containsMatchIn(block.text)
            if (last != null && last.prose && block.prose && item && listLine.containsMatchIn(last.text)) {
                result[result.lastIndex] = last.copy(end = block.end, text = last.text + "\n" + block.text)
            } else {
                result += block
            }
        }
        return result
    }
}
