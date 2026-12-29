package dev.chungjungsoo.gptmobile.presentation.ui.setting

import java.net.URI
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val researchLabel = Regex("""Research ([A-Za-z0-9_-]{1,48})""")
private val spacing = Regex("""[\p{Cc}\p{Cf}\p{Z}]+""")
private val inlineReference = Regex("""!?\[([^\[\]\r\n]{1,400})\]\([^)]{0,4096}\)""")
private val addresses = Regex("""(?i)(?:[a-z][a-z0-9+.-]{0,20}://|www\.|(?:mailto|javascript|intent|file|data):)\S+""")
private val markup = Regex("""[\\`*_{}\[\]<>|!~#$]""")

/** Render excerpts as prose only. The provider cannot supply report links, images or tool markup. */
private fun reportText(value: String, limit: Int): String {
    val normalized = value.take(4096)
        .replace(inlineReference) { it.groupValues[1] }
        .replace(addresses, "")
        .replace(spacing, " ")
        .trim()
    val clipped = if (normalized.length <= limit && value.length <= 4096) {
        normalized
    } else {
        val start = normalized.take(limit).dropLastWhile { it.isHighSurrogate() }
        val end = start.lastIndexOf(' ').takeIf { it >= limit * 3 / 4 } ?: start.length
        start.take(end).trimEnd() + "…"
    }
    return markup.replace(clipped) { "\\${it.value}" }
}

private data class ReportReference(val host: String, val link: String, val title: String)

private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun reportReference(value: JsonObject): ReportReference? {
    val url = value.string("url")?.takeIf { it.length in 1..4096 } ?: return null
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    val host = uri.host?.lowercase() ?: return null
    if (!uri.scheme.equals("https", true) || uri.rawUserInfo != null || uri.port !in setOf(-1, 443)) return null
    if ('.' !in host || host.substringAfterLast('.').firstOrNull()?.isLetter() != true) return null
    if (host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal")) return null
    val ascii = runCatching { uri.toASCIIString() }.getOrNull() ?: return null
    val link = ascii.replace("(", "%28").replace(")", "%29")
    return ReportReference(host, link, reportText(value.string("title").orEmpty(), 100))
}

private fun suppliedReferences(prompt: String): List<ReportReference> {
    val payload = prompt.substringAfter(" | Deliverable: ", "").substringAfter(" | Sources: ", "")
    if (!payload.startsWith('[')) return emptyList()
    val sources = runCatching { Json.parseToJsonElement(payload) as? JsonArray }.getOrNull() ?: return emptyList()
    return sources.mapNotNull { (it as? JsonObject)?.let(::reportReference) }.distinctBy { it.link }
}

private data class ResearchFinding(val id: String, val question: String, val highlight: String, val references: List<Int>)

/**
 * The collector already matched every answer with its original row across split jobs.
 * Require both the encrypted manifest and the exact submitted prompt for every task.
 * No new inference, URL fetching or writes outside the normal conversation transaction.
 */
internal fun List<BatchChatTurn>.withResearchReport(outputs: List<BatchOutput>, sources: Map<String, String>): List<BatchChatTurn> {
    if (isEmpty() || size != sources.size || size != outputs.size) return this
    val ids = hashSetOf<String>()
    val references = linkedMapOf<String, Pair<Int, ReportReference>>()
    val excerptLimit = minOf(1200, 96_000 / size)
    val findings = mapIndexed { index, turn ->
        val output = outputs[index]
        val label = sources[output.id] ?: return this
        val id = researchLabel.matchEntire(label)?.groupValues?.get(1) ?: return this
        if (!ids.add(id) || !turn.prompt.startsWith("[$label] ")) return this
        val task = turn.prompt.removePrefix("[$label] ").substringBefore(" | Objective: ", "").trim()
        if (task.isEmpty()) return this
        val numbers = suppliedReferences(turn.prompt).map { source ->
            references.getOrPut(source.link) { (references.size + 1) to source }.first
        }
        ResearchFinding(id, task, reportText(output.text, excerptLimit), numbers)
    }
    val objective = first().prompt.substringAfter(" | Objective: ", "").substringBefore(" | Deliverable: ")
    val report = buildString {
        appendLine("# Research report")
        appendLine()
        if (objective.isNotBlank()) {
            appendLine(reportText(objective, 500))
            appendLine()
        }
        appendLine("Completed tasks · ${findings.size}  ")
        appendLine("Distinct sources · ${references.size}")
        appendLine()
        appendLine("## Answer highlights")
        appendLine()
        appendLine("These excerpts are unverified. Each source list shows what the task received. Full answers appear above.")
        for (finding in findings) {
            appendLine()
            appendLine("### ${finding.id} · ${reportText(finding.question, 180)}")
            appendLine()
            appendLine(finding.highlight.ifBlank { "See the full answer above." })
            appendLine()
            if (finding.references.isEmpty()) {
                appendLine("No usable sources were supplied for this task.")
            } else {
                appendLine("Sources · " + finding.references.joinToString(", ") { "R$it" })
            }
        }
        if (references.isNotEmpty()) {
            appendLine()
            appendLine("## References")
            for ((number, source) in references.values) {
                appendLine()
                append("[R$number · ${source.host}](${source.link})")
                if (source.title.isNotBlank()) append(" · ${source.title}")
                appendLine()
            }
        }
    }.trimEnd()
    val tasks = mapIndexed { index, turn ->
        val finding = findings[index]
        turn.copy(prompt = "[Research ${finding.id}] ${finding.question}")
    }
    return tasks + BatchChatTurn("Research report · compiled on this device", report)
}
