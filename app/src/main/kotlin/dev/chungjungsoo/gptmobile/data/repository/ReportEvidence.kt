package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.tool.PrimaryReport
import dev.chungjungsoo.gptmobile.data.agent.tool.canonicalSearchUrl
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal object ReportEvidence {
    private fun JsonObject.field(name: String) = (get(name) as? JsonPrimitive)?.content.orEmpty()

    fun scope(source: JsonObject): String? {
        val capture = source["pageCapture"] as? JsonObject ?: return null
        if (!PrimaryReport.pdf(source.field("url")) || capture.field("sourceSha256").length != 64) return null
        return (capture["citationMetadata"] as? JsonObject)?.field("reportScope")?.takeIf { it.isNotBlank() }
    }

    fun notice(source: JsonObject): String? {
        val text = scope(source) ?: return null
        val host = runCatching { java.net.URI(source.field("url")).host }.getOrNull() ?: return text
        val identity = (source["pageCapture"] as? JsonObject)?.field("sourceSha256").orEmpty()
        return "$text · $host · edition ${identity.take(8)}"
    }

    fun priority(task: String, source: JsonObject): Int =
        PrimaryReport.priority(task, source.field("url"), source.field("title") + " " + source.field("snippet"))

    fun leads(task: String, sources: List<JsonObject>, visited: Set<String>, landing: Boolean): List<String> {
        if (!PrimaryReport.relevant(task)) return emptyList()
        return sources.asSequence().filter { it.field("pageText").isNotBlank() && priority(task, it) >= 0 }
            .flatMap { source ->
                val capture = source["pageCapture"] as? JsonObject
                (capture?.get("links") as? JsonArray).orEmpty().asSequence()
            }
            .mapNotNull { (it as? JsonPrimitive)?.content }
            .filter { PrimaryReport.followable(it, landing) && canonicalSearchUrl(it) !in visited }
            .filter { PrimaryReport.priority(task, it, "") >= 0 }
            .distinctBy(::canonicalSearchUrl)
            .sortedByDescending { PrimaryReport.priority(task, it, "") }
            .take(4).toList()
    }

    /** Keep the page label and the whole sentence together. */
    fun fit(text: String, limit: Int): String = buildString {
        for (line in text.lineSequence()) {
            if (length + line.length + 1 > limit) break
            appendLine(line)
        }
    }.trim()

    fun guidance(sources: List<JsonObject>, task: String): String {
        if (sources.none { scope(it) != null }) {
            if (PrimaryReport.wantsAll(task) ||
                sources.any {
                    it.field("pageText").contains(Regex("""(?i)\b\d{1,4}[- ]page (?:police |investigative |final )?report\b"""))
                }
            ) {
                return "No direct report review was verified. Attribute accounts to their publishers. If discussing the report, disclose this limit and omit PDF page citations.\n"
            }
            return ""
        }
        return "Distinguish the local page scan from delivered excerpts. State the review scope. " +
            "Cite only supplied [PDF p. N] passages using [p. N](source-url#page=N). Never infer unseen text, images or exhibits. " +
            "Qualify OCR. Separate firsthand statements, quoted findings and the issuing agency’s conclusion.\n"
    }
}
