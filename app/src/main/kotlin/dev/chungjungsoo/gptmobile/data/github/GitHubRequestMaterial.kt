package dev.chungjungsoo.gptmobile.data.github

/** A request projection, never a replacement for the retained original or its authorization. */
internal object GitHubRequestMaterial {
    data class Projection(val lines: List<String>, val intent: String, val sourceLines: List<String>, val sourceLineIndices: Set<Int> = emptySet())

    private val listMarker = Regex("^(?:[-*+]\\s+(?:\\[[ xX]]\\s+)?|\\d+[.)]\\s+)")
    private val quoteOpening = Regex("`+|~{3,}|\"|“|‘|(?<![\\p{L}\\p{N}])'")
    private const val POLITE = "(?:please\\s+)?(?:(?:can|could|would|will)\\s+you\\s+(?:please\\s+)?)?"
    private const val ACTION = "(?:add|implement|fix|patch|refactor|repair|rebuild|redesign|rewrite|upgrade|build|create|make|merge|publish|push|commit|delete|remove|change|update|run|test|deploy|install|cancel|rerun|continue|resume|apply)"
    private val adopted = Regex("(?i)^$POLITE(?:implement|apply|make|perform|execute|complete|follow|address|do|carry out)\\b")
    private val review = Regex("(?i)^$POLITE(?:say|review|assess|evaluate|inspect|check|analy[sz]e|compare|summari[sz]e|explain|tell me|what|which|how|does|do|is|are|has|have|would)\\b")
    private val reference = Regex("(?i)\\b(?:below|following|pasted|quoted|attached|(?:this|that|the)\\s+(?:implementation\\s+)?(?:report|summary|update))\\b")
    private val reportSubject = Regex("(?i)\\b(?:reports?|summar(?:y|ies)|updates?|implemented|implementation|changes|recommendations)\\b")
    private val reportEvidence = Regex("(?i)^(?:#{1,6}\\s+)?(?:\\*\\*)?(?:implementation update|what changed|changes made|validation|test results|verification|limitations|summary|implemented|completed|added|updated|fixed|passed|worked for)\\b")
    private val endReport = Regex("(?i)^(?:end (?:of (?:the )?)?(?:pasted )?(?:report|summary|update)|</(?:report|summary|update)>|\\[end (?:report|summary|update)])\\s*[.:]?$")
    private val directTail = Regex("(?i)^(?:(?:and|then|also|now|next|additionally)[, ]+)?(?:if (?:needed|necessary|not|so),?\\s+)?$POLITE(?:$ACTION|do not|don['’]t|never|keep|preserve|avoid)\\b")
    private val strongTail = Regex("(?i)^(?:(?:and|then|also|now|next|additionally)[, ]+|please\\s+|(?:can|could|would|will)\\s+you\\s+|(?:my|the current)\\s+request\\s*:)")
    private val duration = Regex("(?i)^(?:worked|thought|reasoned)(?:\\s+for)?\\s*(?:\\d+(?:[.,]\\d+)?\\s*(?:hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)\\s*)+[.!]?$")

    fun presentationOnly(line: String): Boolean = line.isBlank() || line.none(Char::isLetterOrDigit) || duration.matches(line.trim())

    fun item(line: String): String = line.trim().replaceFirst(listMarker, "")

    fun project(request: String): Projection {
        val original = request.lines()
        val masked = prose(request).lines()
        val first = masked.indices.firstOrNull { !presentationOnly(masked[it]) }
        val opening = first?.let { item(masked[it]) }.orEmpty()
        val adoptsMaterial = adopted.containsMatchIn(opening) && Regex("(?i)\\b(?:all|every|following|below|these|checklist|instructions|requirements)\\b").containsMatchIn(opening)
        // Unformatted source is recognized only with explicit review framing and
        // report context. An ordinary checklist keeps every requested item.
        val reportBodyObserved = first != null && masked.drop(first + 1).any { reportEvidence.containsMatchIn(it.trim()) || duration.matches(it.trim()) }
        val reportStart = if (first != null &&
            !adoptsMaterial &&
            review.containsMatchIn(opening) &&
            reference.containsMatchIn(opening) &&
            reportBodyObserved &&
            (reportSubject.containsMatchIn(opening) || masked.drop(first + 1).any { reportEvidence.containsMatchIn(it.trim()) })
        ) {
            first + 1
        } else {
            null
        }
        val end = reportStart?.let { from -> (from until original.size).firstOrNull { endReport.matches(original[it].trim()) } }
        val tail = if (reportStart != null && end == null) trailingRequest(original, masked, reportStart) else end?.plus(1)
        val selected = mutableListOf<String>()
        val intent = mutableListOf<String>()
        val source = mutableListOf<String>()
        val sourceIndices = mutableSetOf<Int>()
        for (index in original.indices) {
            val raw = original[index].trim()
            val plain = masked.getOrElse(index) { "" }.trim()
            val reportBody = reportStart != null && index >= reportStart && (tail == null || index < tail)
            val quotedOnly = presentationOnly(plain) && raw.isNotBlank()
            val fenceOnly = Regex("^(?:`{3,}|~{3,})[^\\r\\n]*$").matches(raw)
            val value = if (adoptsMaterial && raw.startsWith('>')) raw.removePrefix(">").trimStart() else raw
            if (reportBody || presentationOnly(value) || quotedOnly && !adoptsMaterial || fenceOnly && quotedOnly) {
                if (raw.isNotBlank()) source += raw
                sourceIndices += index
                continue
            }
            selected += value
            if (adoptsMaterial && quotedOnly) {
                intent += item(value)
            } else if (plain.isNotBlank()) {
                intent += item(plain)
            }
        }
        return Projection(selected, intent.joinToString("\n"), source, sourceIndices)
    }

    /** Captured assistant progress reports remain data even beside an implementation request. */
    fun capturedReportLines(request: String): Set<Int> {
        val original = request.lines()
        val masked = prose(request).lines()
        val first = masked.indices.firstOrNull { !presentationOnly(masked[it]) } ?: return emptySet()
        val opening = item(masked[first])
        if (adopted.containsMatchIn(opening) && Regex("(?i)\\b(?:all|every|following|below|these|checklist|instructions|requirements)\\b").containsMatchIn(opening)) return emptySet()
        val from = masked.indices.firstOrNull { it > first && duration.matches(masked[it].trim()) } ?: return emptySet()
        if (masked.drop(from + 1).none { reportEvidence.containsMatchIn(it.trim()) }) return emptySet()
        val end = (from until original.size).firstOrNull { endReport.matches(original[it].trim()) }
        val tail = end?.plus(1) ?: trailingRequest(original, masked, from)
        return (from until (tail ?: original.size)).toSet()
    }

    private fun trailingRequest(original: List<String>, masked: List<String>, from: Int): Int? {
        val last = masked.indices.lastOrNull { it >= from && !presentationOnly(masked[it]) } ?: return null
        var start = last
        while (start > from && original[start - 1].isNotBlank() && directTail.containsMatchIn(item(masked[start - 1]))) start--
        val candidate = item(masked[start])
        val directives = (start..last).all { presentationOnly(masked[it]) || directTail.containsMatchIn(item(masked[it])) }
        if (!directives || start == from) return null
        val constraint = Regex("(?i)^(?:do not|don['’]t|never|keep|preserve|avoid)\\b").containsMatchIn(candidate)
        if (!strongTail.containsMatchIn(candidate) && !constraint) return null
        // A past-tense test result or a report field is not a new imperative.
        if (Regex("(?i)^(?:run|test|build)\\b.*:\\s*(?:passed|failed|complete|blocked|skipped|not run)\\b").containsMatchIn(candidate)) return null
        return start
    }

    // One checklist round asks for the same accepted request hundreds of times. An entry lives only
    // as long as its request does, and an unmasked request is stored as null, never as its own key.
    private val masked = java.util.WeakHashMap<String, String?>()

    /** Preserve offsets and newlines while masking quoted examples, fenced code and blockquotes. */
    fun prose(request: String): String {
        synchronized(masked) {
            if (masked.containsKey(request)) return masked[request] ?: request
        }
        val prose = mask(request)
        synchronized(masked) {
            if (masked.size < 64) masked[request] = prose.takeUnless { it == request }
        }
        return prose
    }

    private fun mask(request: String): String {
        val result = request.toCharArray()
        fun mask(start: Int, end: Int) {
            for (index in start until end) if (result[index] != '\n' && result[index] != '\r') result[index] = ' '
        }
        var cursor = 0
        while (cursor < request.length) {
            val match = quoteOpening.find(request, cursor) ?: break
            val start = match.range.first
            var prior = start - 1
            while (prior >= 0 && request[prior] == '\\') prior--
            if ((start - prior - 1) % 2 == 1) {
                cursor = match.range.last + 1
                continue
            }
            val end = quoteEnd(request, start, match.range.last + 1)
            mask(start, end)
            cursor = end
        }
        Regex("(?m)^\\s*>[^\\r\\n]*").findAll(request).forEach { mask(it.range.first, it.range.last + 1) }
        return String(result)
    }

    /** Preserve an exact inline reference without exposing commands inside quoted source. */
    fun replaceQuotedReferences(request: String, replacement: (String) -> String?): String {
        val result = StringBuilder()
        var cursor = 0
        var copied = 0
        while (cursor < request.length) {
            val match = quoteOpening.find(request, cursor) ?: break
            val start = match.range.first
            var prior = start - 1
            while (prior >= 0 && request[prior] == '\\') prior--
            if ((start - prior - 1) % 2 == 1) {
                cursor = match.range.last + 1
                continue
            }
            val contentStart = match.range.last + 1
            val end = quoteEnd(request, start, contentStart)
            val opening = request[start]
            val delimiter = when (opening) {
                '“' -> "”"
                '‘' -> "’"
                else -> request.substring(start, contentStart)
            }
            val closingStart = end - delimiter.length
            val code = opening == '`' || opening == '~'
            val fence = code && delimiter.length >= 3 && fenceStart(request, start)
            var beforeClosing = closingStart - 1
            while (beforeClosing >= contentStart && request[beforeClosing] == '\\') beforeClosing--
            val escapedClosing = !code && (closingStart - beforeClosing - 1) % 2 == 1
            val extraClosingCode = code && closingStart > contentStart && request[closingStart - 1] == opening
            if (!fence && !escapedClosing && !extraClosingCode && closingStart >= contentStart && request.substring(closingStart, end) == delimiter) {
                val value = request.substring(contentStart, closingStart)
                if (value.none { it == '\r' || it == '\n' }) {
                    replacement(value)?.let { reference ->
                        result.append(request, copied, start).append(reference)
                        copied = end
                    }
                }
            }
            cursor = end
        }
        return result.append(request, copied, request.length).toString()
    }

    private fun quoteEnd(request: String, start: Int, contentStart: Int): Int {
        val opening = request[start]
        var cursor = contentStart
        if (opening == '`' || opening == '~') {
            val length = contentStart - start
            val fence = length >= 3 && fenceStart(request, start)
            while (cursor < request.length) {
                val next = request.indexOf(opening, cursor)
                if (next < 0) return request.length
                var end = next + 1
                while (end < request.length && request[end] == opening) end++
                cursor = end
                if ((if (fence) end - next >= length else end - next == length) && (!fence || fenceStart(request, next) && fenceEnd(request, end))) return end
            }
            return request.length
        }
        val closing = when (opening) {
            '“' -> '”'
            '‘' -> '’'
            else -> opening
        }
        while (cursor < request.length) {
            if (request[cursor] == '\\') {
                cursor += if (cursor + 1 < request.length) 2 else 1
                continue
            }
            if (request[cursor] == closing) {
                val apostrophe = (closing == '\'' || closing == '’') &&
                    cursor > 0 &&
                    cursor + 1 < request.length &&
                    Character.isLetterOrDigit(Character.codePointBefore(request, cursor)) &&
                    Character.isLetterOrDigit(Character.codePointAt(request, cursor + 1))
                if (!apostrophe) return cursor + 1
            }
            cursor++
        }
        return request.length
    }

    private fun fenceStart(request: String, offset: Int): Boolean {
        var prior = offset - 1
        var spaces = 0
        while (prior >= 0 && request[prior] == ' ' && spaces < 4) {
            prior--
            spaces++
        }
        return spaces <= 3 && (prior < 0 || request[prior] == '\r' || request[prior] == '\n')
    }

    private fun fenceEnd(request: String, offset: Int): Boolean {
        var next = offset
        while (next < request.length && request[next] in " \t") next++
        return next == request.length || request[next] == '\r' || request[next] == '\n'
    }
}
