package dev.chungjungsoo.gptmobile.data.agent

/** Conservative joins for generated prose. Ambiguous suffixes (including words and numbers) remain literal. */
internal object ContinuationBoundary {
    private val heading = Regex("""^(?:(?:[-+*]|\d{1,3}[.)])\s+|#{1,6}\s+)?\*\*[^*\n]{2,96}\*\*""")
    private val restart = Regex("""^(?:[-+*]\s+|#{1,6}\s+)(?:\*\*[^*\n]{1,96}\*\*\s*)?""")
    private val words = Regex("""[\p{L}\p{N}]+""")
    private val spaces = Regex("""\s+""")
    private val joiners = setOf("but", "of", "the", "with", "from", "while", "which", "into", "after", "before", "between", "during", "under", "against", "through", "because", "until", "without")

    fun lookahead(previous: String, prefix: CharSequence): Boolean =
        prefix.length < 192 &&
            previous.isNotEmpty() &&
            !previous.last().isWhitespace() &&
            (prefix.firstOrNull() in setOf('-', '#', '+', '*') || prefix.startsWith("...") || prefix.startsWith("…")) &&
            !prefix.contains('\n')

    private fun protected(previous: String, line: String): Boolean {
        if ('|' in line ||
            '`' in line ||
            "://" in line ||
            line.trimStart().startsWith('>') ||
            line.startsWith("    ") ||
            line.count { it == '"' } % 2 != 0 ||
            line.lastIndexOf('“') > line.lastIndexOf('”')
        ) {
            return true
        }
        if ("```" !in previous && "~~~" !in previous) return false
        var fence = ""
        previous.lineSequence().forEach {
            val raw = it.trimStart()
            if (fence.isEmpty()) {
                if (raw.startsWith("```") || raw.startsWith("~~~")) fence = raw.takeWhile { c -> c == raw.first() }
            } else if (raw.trimEnd().let { s -> s.length >= fence.length && s.all { c -> c == fence.first() } }) {
                fence = ""
            }
        }
        return fence.isNotEmpty()
    }

    fun reconcile(previous: String, next: String): String {
        if (previous.isEmpty() || next.isEmpty() || previous.last().isWhitespace() || next.first().isWhitespace()) return next
        val line = previous.substringAfterLast('\n')
        if (protected(previous, line) || next.startsWith("`") || next.startsWith('|') || next.startsWith('>')) return next
        val prefix = next.take(192)
        val title = heading.find(prefix)?.value
        if (title != null && line.trim().replace(spaces, " ") == title.replace(spaces, " ")) {
            return next.drop(title.length)
        }
        val anchor = restart.find(prefix)?.value
        if (anchor != null) {
            val body = prefix.drop(anchor.length)
            for (size in minOf(line.length, body.length) downTo 12) {
                if (line.endsWith(body.take(size)) && words.findAll(body.take(size)).take(2).count() >= 2) {
                    return next.drop(anchor.length + size)
                }
            }
        }
        if (prefix.startsWith("...") || prefix.startsWith("…")) {
            if (previous.last().isLetter() && (prefix.startsWith("..., ") || prefix.startsWith("…, "))) return next.substring(next.indexOf(','))
            val tail = line.takeLast(128)
            val tokens = words.findAll(prefix).take(12).toList()
            for (start in tokens.indices.take(4)) {
                for (end in tokens.lastIndex downTo start + 2) {
                    val repeated = prefix.substring(tokens[start].range.first, tokens[end].range.last + 1)
                    if (repeated.length >= 12 && tail.endsWith(repeated)) return next.drop(tokens[end].range.last + 1)
                }
            }
        }
        val last = previous.last()
        if (last in ".!?" && (title != null || anchor != null)) return "\n\n$next"
        if (!last.isLowerCase() || !next.first().isLetter()) return next
        val left = line.takeLastWhile(Char::isLetter)
        val right = prefix.takeWhile(Char::isLetter)
        if (left.length < 3 || right.length < 2 || line.endsWith("_$left") || "@" in line) return next
        val separate = right in joiners &&
            left.endsWith('s') ||
            // A bare "while" can complete an interrupted word such as "meanwhile".
            right in setOf("but", "which", "because") &&
            left.length >= 4 ||
            left.length >= 5 &&
            left.endsWith("ist") &&
            // An isolated ending can be the rest of the interrupted word (resist + ance).
            right.length >= 6 &&
            right.first() !in "aeiou" &&
            (right.endsWith("ance") || right.endsWith("ism") || right.endsWith("tion")) ||
            right.first().isUpperCase() &&
            right.drop(1).all(Char::isLowerCase) &&
            right.length >= 3 &&
            left.all(Char::isLowerCase)
        return if (separate) " $next" else next
    }
}
