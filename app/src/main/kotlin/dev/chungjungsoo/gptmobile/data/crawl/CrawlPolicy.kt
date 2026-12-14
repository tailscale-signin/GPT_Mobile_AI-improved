package dev.chungjungsoo.gptmobile.data.crawl

import java.net.URI

internal object CrawlPolicy {
    fun url(raw: String): String {
        require(raw.length in 1..8192 && raw.none { it <= ' ' }) { "Invalid crawler URL" }
        val uri = URI(raw)
        val host = uri.host.orEmpty().lowercase()
        require(uri.scheme in setOf("https", "http") && host.isNotBlank() && uri.userInfo == null && uri.port in setOf(-1, 80, 443)) { "Crawler needs a public HTTP(S) URL on a standard web port" }
        require(host != "localhost" && !host.endsWith(".local") && !host.endsWith(".internal") && !host.endsWith(".localhost")) { "Private crawler destinations are unavailable" }
        if (host.matches(Regex("[0-9.]+")) || host.contains(':')) require(!dev.chungjungsoo.gptmobile.data.agent.tool.SpecialUseAddress.isSpecialUse(java.net.InetAddress.getByName(host))) { "Private crawler destinations are unavailable" }
        return URI("${uri.scheme}://$host${if (uri.port == -1) "" else ":${uri.port}"}${uri.rawPath.ifBlank { "/" }}${uri.rawQuery?.let { "?$it" } ?: ""}").toASCIIString()
    }
    fun inScope(raw: String, hosts: Set<String>): String? = runCatching { url(raw).takeIf { URI(it).host in hosts } }.getOrNull()

    const val PRODUCT_TOKEN = "GPTMobileCrawler"
    const val USER_AGENT = "$PRODUCT_TOKEN/1.0"

    // RFC 9309 requires at least 500 KiB. A full extra byte is read to detect overflow.
    const val MAX_ROBOTS_BYTES = 1024 * 1024

    internal data class RobotsRule(val allow: Boolean, val pattern: String, val specificity: Int)
    internal class RobotsPolicy internal constructor(private val rules: List<RobotsRule>) {
        val estimatedBytes: Int = 64 + rules.sumOf { 64 + it.pattern.length * 2 }
        fun allows(target: String): Boolean {
            val uri = URI(target)
            val path = normalizeOctets(uri.rawPath.ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: ""))
            var selected: RobotsRule? = null
            for (rule in rules) {
                if (selected != null && (rule.specificity < selected.specificity || rule.specificity == selected.specificity && !rule.allow)) continue
                if (matches(rule.pattern, path)) selected = rule
            }
            return selected?.allow != false
        }
    }

    /** Policy bytes never pass through article extraction or a model-visible excerpt. */
    fun parseRobots(bytes: ByteArray, complete: Boolean = true): RobotsPolicy {
        require(complete && bytes.size <= MAX_ROBOTS_BYTES) { "ROBOTS_POLICY_INCOMPLETE" }
        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        val text = decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        data class Group(val agents: MutableList<String> = mutableListOf(), val rules: MutableList<RobotsRule> = mutableListOf(), var hasRecords: Boolean = false)
        val groups = mutableListOf<Group>()
        var group = Group()
        for (line in text.lineSequence()) {
            val clean = line.substringBefore('#').trim()
            val field = clean.substringBefore(':').trim().lowercase(java.util.Locale.ROOT)
            val value = clean.substringAfter(':', "").trim()
            if (field == "user-agent") {
                if (group.hasRecords) {
                    groups += group
                    group = Group()
                }
                group.agents += value.lowercase(java.util.Locale.ROOT)
            } else if (field in setOf("allow", "disallow") && group.agents.isNotEmpty()) {
                // An empty Disallow still terminates the group before the next User-agent.
                group.hasRecords = true
                if (value.startsWith('/')) {
                    val normalized = normalizeOctets(value)
                    val count = normalized.removeSuffix("$").split('*').sumOf(::octetLength)
                    group.rules += RobotsRule(field == "allow", normalized, count)
                }
            }
        }
        groups += group
        val token = PRODUCT_TOKEN.lowercase(java.util.Locale.ROOT)
        val specific = groups.filter { token in it.agents }
        return RobotsPolicy(specific.ifEmpty { groups.filter { "*" in it.agents } }.flatMap { it.rules }.distinct())
    }

    fun robotsAllows(text: String, target: String): Boolean = parseRobots(text.toByteArray(Charsets.UTF_8)).allows(target)

    /** Decode unreserved ASCII only. Reserved escapes keep their identity; UTF-8 becomes octets. */
    private fun normalizeOctets(value: String): String = buildString {
        var index = 0
        while (index < value.length) {
            val character = value[index]
            if (character == '%' && index + 2 < value.length && value[index + 1].digitToIntOrNull(16) != null && value[index + 2].digitToIntOrNull(16) != null) {
                val octet = value[index + 1].digitToInt(16) * 16 + value[index + 2].digitToInt(16)
                if (octet.toChar() in "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~") append(octet.toChar()) else appendOctet(octet)
                index += 3
            } else {
                val codePoint = value.codePointAt(index)
                if (codePoint < 128) append(character) else String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8).forEach { appendOctet(it.toInt() and 255) }
                index += Character.charCount(codePoint)
            }
        }
    }

    private fun StringBuilder.appendOctet(octet: Int) {
        append('%')
        append("0123456789ABCDEF"[octet ushr 4])
        append("0123456789ABCDEF"[octet and 15])
    }

    private fun octetLength(value: String): Int {
        var length = 0
        var index = 0
        while (index < value.length) {
            index += if (value[index] == '%' && index + 2 < value.length && value[index + 1].digitToIntOrNull(16) != null && value[index + 2].digitToIntOrNull(16) != null) 3 else 1
            length++
        }
        return length
    }

    /** Literal-segment matching avoids regex backtracking from attacker-controlled policies. */
    private fun matches(pattern: String, target: String): Boolean {
        val anchored = pattern.endsWith('$')
        val segments = pattern.removeSuffix("$").split('*')
        if (!target.startsWith(segments.first())) return false
        var offset = segments.first().length
        for (index in 1 until segments.size) {
            val segment = segments[index]
            if (anchored && index == segments.lastIndex) return target.endsWith(segment) && target.length - segment.length >= offset
            val found = target.indexOf(segment, offset)
            if (found < 0) return false
            offset = found + segment.length
        }
        return !anchored || offset == target.length
    }
}
