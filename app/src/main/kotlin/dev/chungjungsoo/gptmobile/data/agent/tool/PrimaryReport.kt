package dev.chungjungsoo.gptmobile.data.agent.tool

import java.net.URI
import java.text.BreakIterator
import java.util.Locale

/** Index one fixed edition. Only pages whose text was actually screened earn coverage. */
internal object PrimaryReport {
    private val record = Regex("""(?i)\b(?:reports?|investigations?|findings|conclusions?|disposition|inquest|audit|rulings?|inquiry|records?|coroner|police|case files?|study|appendix|supplement|judgment|pdf)\b""")
    private val death = Regex("""(?i)\b(?:dead|die|died|death|passed away|alive|deceased|autopsy|fatality)\b""")
    private val whole = Regex("""(?i)\b(?:every page|all (?:\d+ )?pages|page[- ]by[- ]page|(?:entire|whole|full|complete) (?:\d+[- ]pages? )?(?:(?:police|incident|investigation|audit|official|medical|final) )?(?:document|report|pdf|file))\b""")
    private val conclusion = Regex("""(?i)\b(?:conclusions?|case summary|disposition|findings|determination|case (?:is |will be )?closed|final assessment|recommendations?|ruling)\b""")
    private val overview = Regex("""(?i)\b(?:executive summary|overview|abstract|introduction|incident summary|synopsis)\b""")
    private val correction = Regex("""(?i)\b(?:correction|corrected|erratum|revised|supersedes|contradicts|retracted|amendment)\b""")
    private val unrelated = Regex("""(?i)\b(?:forum|fan reactions?|career highlights?|wrestlingforum|testimony|exhibit|lawsuit|bankruptcy|divorce|deposition|courtlistener)\b""")
    private val specificDate = Regex("""(?i)\b(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:tember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\s+\d{1,2}\b|\b\d{4}-\d{2}-\d{2}\b""")
    private val eventYear = Regex("""(?i)\b(?:incident date|date of death|date of incident|died on)\b[^\n.]{0,36}?\b((?:19|20)\d{2})\b""")
    private val year = Regex("""\b(?:19|20)\d{2}\b""")
    private val tokens = Regex("""[\p{L}\p{N}]{3,}""")
    private val whitespace = Regex("""\s+""")
    private val noise = "the and for was what who did why are when how about has his her had this that from which does please read entire full all page pages every review inspect check summarize with into according information file official released".split(" ").toSet()

    fun wantsAll(task: String) = whole.containsMatchIn(task.take(4000))
    fun relevant(task: String) = record.containsMatchIn(task) || death.containsMatchIn(task) || wantsAll(task)
    fun pdf(url: String) = runCatching { URI(url).path.orEmpty().endsWith(".pdf", true) }.getOrDefault(false)

    fun priority(task: String, url: String, description: String): Int {
        val lead = (url.take(1024) + " " + description.take(1500)).replace('_', ' ')
        if (!relevant(task)) return 0
        if (death.containsMatchIn(task) && unrelated.containsMatchIn(lead) && !unrelated.containsMatchIn(task)) return -1
        if (pdf(url)) {
            val host = runCatching { URI(url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
            return if (host.endsWith(".gov") || host.endsWith(".gc.ca") || host.contains("police")) 4 else 2
        }
        if (!record.containsMatchIn(lead)) return 0
        return if (url.contains(".gov/") || url.contains("police", true)) 2 else 1
    }

    fun followable(url: String, landing: Boolean): Boolean = runCatching {
        val uri = URI(url)
        val path = uri.path.orEmpty().replace('_', ' ')
        uri.scheme == "https" &&
            !uri.host.isNullOrBlank() &&
            uri.userInfo == null &&
            uri.fragment == null &&
            url.length <= 2048 &&
            (
                pdf(url) ||
                    landing &&
                    record.containsMatchIn(path) &&
                    (uri.host.endsWith(".gov") || uri.host.contains("police", true) || path.contains("report", true))
                )
    }.getOrDefault(false)

    /** Untrusted local identity hints only. These are never search terms. */
    private val alternateName = Regex("""(?i:\b(?:whose real name (?:is|was)|legally known as|real name|born|also known as|legal name|a\.?k\.?a\.?)\s*[:,]?\s+)(\p{Lu}[\p{L}’'-]{1,35}(?:\s+\p{Lu}[\p{L}’'-]{1,35}){1,3})""")

    fun aliases(task: String, text: String): Set<String> {
        if (!death.containsMatchIn(task)) return emptySet()
        val subject = tokens.findAll(task.take(600).lowercase(Locale.ROOT)).map { it.value }
            .filterNot { it in noise || death.matches(it) || record.matches(it) }.take(2).toList()
        if (subject.size != 2) return emptySet()
        val body = text.take(20_000)
        return alternateName.findAll(body).filter { m ->
            val before = body.substring((m.range.first - 90).coerceAtLeast(0), m.range.first).substringAfterLast('.')
            before.contains(subject.joinToString(" "), true)
        }.map { it.groupValues[1] }.take(2).toSet()
    }

    fun split(text: String, first: Int, last: Int, ends: List<Int>): Map<Int, String> {
        require(first >= 1 && last >= first && ends.size == last - first + 1 && ends.last() == text.length)
        var begin = 0
        return ends.mapIndexed { index, end ->
            require(end in begin..text.length)
            val value = text.substring(begin, end).trim()
            begin = end
            first + index to value
        }.toMap()
    }

    data class Page(val number: Int, val text: String, val ocr: Boolean = false, val incomplete: Boolean = false)
    data class Passage(val page: Int, val score: Int, val text: String)

    data class Review(val total: Int, val exhaustive: Boolean, val selected: List<Int>, val missing: List<Int>, val excerpts: List<Passage>) {
        val count get() = selected.size - missing.size
        val complete get() = exhaustive && count == total && missing.isEmpty()
        val scope: String get() = buildString {
            append(
                if (complete) {
                    "All PDF pages screened"
                } else if (exhaustive || missing.isNotEmpty()) {
                    "Partial PDF review"
                } else {
                    "Selected PDF pages"
                }
            )
            append(" · $count/$total")
            if (!exhaustive) append(" · selected " + selected.joinToString())
            if (missing.isNotEmpty()) append(" · unchecked " + ranges(missing))
            append(". Text only. The scan does not verify images or handwritten notes.")
        }

        fun render(limit: Int): String = buildString {
            for (passage in excerpts) {
                val label = if (passage.page in missing) "Unverified OCR" else "PDF"
                val line = "[$label p. ${passage.page}] ${passage.text}"
                if (length + line.length + 1 <= limit) appendLine(line)
            }
        }.trim()

        private fun ranges(values: List<Int>): String {
            val ranges = mutableListOf<String>()
            var start = values.first()
            var last = start
            fun close() {
                ranges += if (last == start) "$start" else "$start–$last"
            }
            for (n in values.drop(1)) {
                if (n != last + 1) {
                    close()
                    start = n
                }
                last = n
            }
            close()
            return ranges.joinToString(", ")
        }
    }

    /** Locate headings cheaply for PRO. Ultra screens every sentence including appendix corrections. */
    fun review(task: String, total: Int, pages: Collection<Page>, ultra: Boolean, direct: Boolean = false, aliases: Set<String> = emptySet()): Review? {
        require(total in 1..10000)
        val byNumber = pages.associateBy { it.number }
        require(byNumber.size == pages.size && byNumber.keys.all { it in 1..total })
        val exhaustive = ultra || wantsAll(task)
        val terms = tokens.findAll(task.take(4000).lowercase(Locale.ROOT)).map { it.value }
            .filterNot { it in noise || record.matches(it) || death.matches(it) }.distinct().take(24).toList()
        val status = death.containsMatchIn(task)
        val cover = byNumber[1]?.text.orEmpty().take(1500)
        if (!direct && status && unrelated.containsMatchIn(cover) && !death.containsMatchIn(cover)) return null
        val expectedYear = year.findAll(task.take(4000)).map { it.value }.distinct().singleOrNull()
        val recordedYear = eventYear.find(cover)?.groupValues?.get(1)
        if (!direct && expectedYear != null && recordedYear != null && expectedYear != recordedYear) return null
        val targetDates = specificDate.findAll(task.take(4000)).map { it.value }.distinct().take(3).toList()
        val indexed = pages.sortedBy { it.number }
        val findings = indexed.lastOrNull { conclusion.containsMatchIn(it.text.take(350)) }?.number
        val start = indexed.firstOrNull { overview.containsMatchIn(it.text.take(350)) }?.number
        val relevant = if (exhaustive) {
            emptyList()
        } else {
            indexed.sortedByDescending { page ->
                val heading = page.text.take(500)
                terms.count { heading.contains(it, true) } + if (correction.containsMatchIn(heading)) 1 else 0
            }
        }
        val dateMatches = if (exhaustive || targetDates.isEmpty()) {
            emptyList()
        } else {
            relevant.filter { page -> targetDates.any { page.text.contains(it, true) } }.take(2).map { it.number }
        }
        val selected = if (exhaustive) {
            (1..total).toList()
        } else {
            (
                listOfNotNull(1, start, findings) + dateMatches +
                    listOfNotNull(relevant.firstOrNull()?.number, findings?.minus(1), findings?.plus(1), 2, total) +
                    relevant.map { it.number }
                ).distinct().filter { it in 1..total }.take(6).sorted()
        }
        val sentences = BreakIterator.getSentenceInstance(Locale.ROOT)
        val ranked = mutableListOf<Passage>()
        val missing = mutableListOf<Int>()
        val matched = mutableSetOf<String>()
        var eventFound = false
        var aliasFound = false
        for (n in selected) {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("Interrupted report review")
            val page = byNumber[n]
            if (page == null || page.text.isBlank() || page.incomplete || '\uFFFD' in page.text) {
                missing += n
                continue
            }
            val text = page.text.replace(whitespace, " ").trim()
            if (death.containsMatchIn(text)) eventFound = true
            val best = mutableListOf<Passage>()
            sentences.setText(text)
            var begin = sentences.first()
            var followFinding = false
            while (true) {
                val end = sentences.next()
                if (end == BreakIterator.DONE) break
                val sentence = text.substring(begin, end).trim()
                begin = end
                val words = tokens.findAll(sentence.lowercase(Locale.ROOT)).map { it.value }.toSet()
                val hits = terms.filter { it in words }
                matched += hits
                val named = aliases.any { alias ->
                    val names = alias.lowercase(Locale.ROOT).split(whitespace)
                    names.size >= 2 && names.first() in words && names.last() in words
                }
                if (named) aliasFound = true
                val corrected = correction.containsMatchIn(sentence)
                val decisive = conclusion.containsMatchIn(sentence)
                val score = (if (named) 34 else 0) + hits.size * 17 + (if (corrected) 95 else 0) +
                    (if (targetDates.any { sentence.contains(it, true) }) 60 else 0) +
                    (if (followFinding) 55 else 0) +
                    (if (decisive) 72 else 0) +
                    (if (overview.containsMatchIn(sentence)) 40 else 0) +
                    (if (status && death.containsMatchIn(sentence)) 28 else 0)
                // Keep a finding with its qualifying sentence. Both stay bound to this exact page.
                if (followFinding && best.isNotEmpty() && best.last().text.length + sentence.length < 1100) {
                    val prior = best.removeAt(best.lastIndex)
                    best += Passage(n, maxOf(prior.score, score), prior.text + " " + sentence)
                } else if (sentence.length in 8..1200) {
                    best += Passage(n, score, sentence)
                }
                followFinding = (decisive || corrected) && sentence.length in 8..1200
            }
            if (best.isEmpty() || page.ocr) missing += n
            ranked += best.sortedByDescending { it.score }.take(8)
        }
        if (!direct && ((!aliasFound && (terms.isEmpty() || matched.size < minOf(2, terms.size))) || status && !eventFound)) return null
        val ordered = ranked.sortedByDescending { it.score }.distinctBy { it.text }
        return Review(total, exhaustive, selected, missing, (ordered.distinctBy { it.page } + ordered).distinctBy { it.text }.take(160))
    }
}
