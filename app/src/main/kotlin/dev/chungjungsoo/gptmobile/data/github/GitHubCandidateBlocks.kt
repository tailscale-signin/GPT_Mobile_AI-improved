package dev.chungjungsoo.gptmobile.data.github

/** A draft is untrusted context. Selection keeps complete paragraphs/list items and their section heading. */
internal object GitHubCandidateBlocks {
    private data class Block(val index: Int, val heading: String, val body: String)
    private val heading = Regex("^#{1,6}\\s+.*")
    private val item = Regex("^\\s*(?:[-*+] |[0-9]+[.)] )")
    private val terms = Regex("[A-Za-z_][A-Za-z0-9_]{3,}")

    fun selectUtf8(draft: String, requirements: List<String>, maxBytes: Int): String {
        var limit = maxBytes.coerceAtLeast(0)
        while (limit > 0) {
            val selected = select(draft, requirements, limit)
            if (selected.encodeToByteArray().size <= maxBytes) return selected
            limit /= 2
        }
        return ""
    }

    fun select(draft: String, requirements: List<String>, maxCharacters: Int = 3600): String {
        if (maxCharacters <= 0) return ""
        val blocks = mutableListOf<Block>()
        var section = ""
        var fence = false
        val body = mutableListOf<String>()
        fun flush() {
            if (body.any(String::isNotBlank)) blocks += Block(blocks.size, section, body.joinToString("\n").trim())
            body.clear()
        }
        for (line in draft.lineSequence().take(2048)) {
            if (line.trimStart().startsWith("```") || line.trimStart().startsWith("~~~")) fence = !fence
            when {
                !fence && heading.matches(line) -> {
                    flush()
                    section = line
                }
                !fence && line.isBlank() -> flush()
                !fence && item.containsMatchIn(line) -> {
                    flush()
                    body += line
                }
                else -> body += line
            }
        }
        flush()
        fun render(selected: Collection<Block>): String = buildString {
            var previous = ""
            for (block in selected.sortedBy { it.index }) {
                if (isNotEmpty()) append("\n\n")
                if (block.heading.isNotBlank() && previous != block.heading) append(block.heading).append("\n\n")
                append(block.body)
                previous = block.heading
            }
        }
        val selected = linkedSetOf<Block>()
        fun add(block: Block) {
            if (render(selected + block).length <= maxCharacters) selected += block
        }
        // Round-robin coverage reserves a complete answer block for each requested section.
        val groups = requirements.map { requirement ->
            val words = terms.findAll(requirement.lowercase()).map { it.value }.toSet()
            blocks.sortedByDescending { block -> words.count { (block.heading + " " + block.body).contains(it, true) } }
        }
        groups.forEach { candidates -> candidates.firstOrNull { render(selected + it).length <= maxCharacters }?.let(::add) }
        // Recommendations and their adjacent limitations survive noisy repeated status lines.
        val essential = Regex("(?i)repair|recommend|next (?:step|action)|hypothes|limitation|uncertaint|unverified")
        blocks.filter { essential.containsMatchIn(it.heading + " " + it.body) }.forEach(::add)
        groups.flatten().distinct().forEach(::add)
        return render(selected)
    }
}
