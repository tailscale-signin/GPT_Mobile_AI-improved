package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.canonicalSearchUrl
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow

/**
 * Compares each Markdown link in an answer with the addresses this turn actually observed.
 * A copied address with a few wrong characters is restored. An address that matches nothing
 * is removed and its label kept. A match says the source was seen, never that it supports the claim.
 */
internal class CitationLinks(observed: Collection<String>, compact: Boolean = false) {
    private val linked = if (compact) mutableSetOf<String>() else null
    private val exact = observed.associateBy(::canonicalSearchUrl)
    private val byHost = observed.distinct().groupBy(::host)
    private val held = StringBuilder()
    private var last = ' '
    private var ticks = 0
    private var fenced = false

    /** Text that is safe to show. A link that is still arriving stays held until it is complete. */
    fun accept(text: String): String {
        held.append(text)
        val ready = StringBuilder()
        while (held.isNotEmpty()) {
            val start = held.indexOf("[")
            if (start < 0) {
                release(held.length, ready)
                break
            }
            release(start, ready)
            val step = link()
            when {
                step == null -> break
                step.replacement == null -> release(step.length, ready)
                else -> {
                    held.delete(0, step.length)
                    ready.append(step.replacement)
                    step.replacement.lastOrNull()?.let { last = it }
                }
            }
        }
        return ready.toString()
    }

    /** The stream ended. Whatever is left is not a complete link. */
    fun finish(): String = StringBuilder().also { release(held.length, it) }.toString()

    private data class Step(val length: Int, val replacement: String?)

    /** Null waits for more text. A null replacement leaves the text exactly as written. */
    private fun link(): Step? {
        val close = held.indexOf("]")
        if (close < 0) return if (held.length > MAXIMUM_LABEL || '\n' in held) Step(1, null) else null
        if (close == held.length - 1) return null
        if (held[close + 1] != '(') return Step(close + 1, null)
        var depth = 0
        var end = -1
        for (index in close + 1 until held.length) {
            when (held[index]) {
                '(' -> depth++
                ')' -> if (--depth == 0) end = index
                '\n' -> return Step(index, null)
            }
            if (end >= 0) break
        }
        if (end < 0) return if (held.length > MAXIMUM_LINK) Step(close + 1, null) else null
        val target = held.substring(close + 2, end)
        val url = target.trim().substringBefore(' ')
        if (fenced || last == '!' || !url.startsWith("http://", true) && !url.startsWith("https://", true)) return Step(end + 1, null)
        val label = held.substring(1, close)
        val marker = citationId.matches(label)
        val retained = if (canonicalSearchUrl(url) in exact) url else nearest(url) ?: return Step(end + 1, if (marker) "" else label)
        // Repeated claim markers must stay bound so the renderer can reuse
        // the same number. A bare numeric label would leak into streaming prose.
        if (linked?.add(retained) == false && !marker) return Step(end + 1, label)
        if (retained == url) return Step(end + 1, null)
        return Step(end + 1, "[$label](${target.replaceFirst(url, retained)})")
    }

    private fun release(count: Int, ready: StringBuilder) {
        for (index in 0 until count) {
            val char = held[index]
            ticks = if (char == '`') ticks + 1 else 0
            if (ticks == 3) fenced = !fenced
            last = char
        }
        ready.append(held, 0, count)
        held.delete(0, count)
    }

    /** One clear winner on the same site, within a small number of wrong characters. */
    private fun nearest(url: String): String? {
        // Page numbers are evidence locations. A nearby number can refer to an unrelated finding.
        if ("#page=" in url) return null
        val candidates = byHost[host(url)].orEmpty().filterNot { "#page=" in it }.take(200)
        val limit = maxOf(3, minOf(12, url.length / 12))
        val ranked = candidates.map { it to distance(url, it, limit) }.filter { it.second <= limit }.sortedBy { it.second }
        val best = ranked.firstOrNull() ?: return null
        return best.first.takeIf { ranked.size == 1 || ranked[1].second > best.second }
    }

    companion object {
        private val citationId = Regex("""(?i)(?:[1-9]\d{0,3}|S(?:[1-9]\d{0,3}|[a-f0-9]{16}))""")
        private const val MAXIMUM_LABEL = 400
        private const val MAXIMUM_LINK = 4_400
        private val urls = Regex("""https?://[^\s"<>\\]+""", RegexOption.IGNORE_CASE)

        private fun host(url: String): String = runCatching { URI(url).host?.lowercase(Locale.ROOT)?.removePrefix("www.") }.getOrNull().orEmpty()

        /** Addresses in retained text, without the punctuation that surrounds them in prose or JSON. */
        fun observedIn(text: String): Set<String> = urls.findAll(text).mapTo(linkedSetOf()) { match ->
            var url = match.value.trimEnd('.', ',', ']', '}', ';', '!', '\'')
            while (url.endsWith(')') && url.count { it == ')' } > url.count { it == '(' }) url = url.dropLast(1)
            url
        }

        fun check(text: String, observed: Collection<String>): String = CitationLinks(observed).let { it.accept(text) + it.finish() }

        /** Edit distance that stops as soon as the limit is out of reach. */
        private fun distance(first: String, second: String, limit: Int): Int {
            if (kotlin.math.abs(first.length - second.length) > limit) return limit + 1
            var previous = IntArray(second.length + 1) { it }
            for (row in 1..first.length) {
                val current = IntArray(second.length + 1)
                current[0] = row
                var smallest = row
                for (column in 1..second.length) {
                    current[column] = minOf(
                        previous[column] + 1,
                        current[column - 1] + 1,
                        previous[column - 1] + if (first[row - 1] == second[column - 1]) 0 else 1
                    )
                    smallest = minOf(smallest, current[column])
                }
                if (smallest > limit) return limit + 1
                previous = current
            }
            return previous[second.length]
        }
    }
}

/** Checks links while the answer streams. Text outside links passes through unchanged. */
internal class CitationCheckedSession(
    private val delegate: AgentProviderSession,
    private val compact: Boolean = false,
    private val observed: () -> Collection<String>
) : AgentProviderSession by delegate {
    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
        val links = CitationLinks(
            observed() + exchanges.flatMap { exchange -> exchange.results.flatMap { CitationLinks.observedIn(it.content.toString()) } },
            compact
        )
        var lineage: OutputLineage? = null
        suspend fun release(text: String, owner: OutputLineage?) {
            if (text.isNotEmpty() && owner != null) emit(ProviderEvent.TextDelta(text, owner))
        }
        delegate.streamRound(tools, exchanges).collect { event ->
            when (event) {
                is ProviderEvent.TextDelta -> {
                    if (lineage != null && lineage != event.lineage) release(links.finish(), lineage)
                    lineage = event.lineage
                    release(links.accept(event.text), event.lineage)
                }
                is ProviderEvent.ThinkingDelta -> emit(event)
                else -> {
                    release(links.finish(), lineage)
                    emit(event)
                }
            }
        }
        release(links.finish(), lineage)
    }
}
