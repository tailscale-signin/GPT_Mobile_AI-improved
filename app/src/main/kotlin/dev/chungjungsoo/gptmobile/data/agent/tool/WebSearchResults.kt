package dev.chungjungsoo.gptmobile.data.agent.tool

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** The shared acquisition/delivery contract. Normalization never discards source provenance. */
internal fun normalizedSearchSources(value: JsonElement?): List<JsonObject> = extractSearchSources(value).filter { source ->
    val url = (source["url"] as? JsonPrimitive)?.contentOrNull ?: return@filter false
    runCatching {
        java.net.URI(url).let { uri ->
            uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.userInfo == null
        }
    }.getOrDefault(false)
}

/** Handles structured MCP content, JSON text blocks, and the providers' labeled text/YAML. */
internal fun parseSearchPayload(text: String): JsonElement {
    runCatching { Json.parseToJsonElement(text) }.getOrNull()?.let { return it }
    // MCP providers may wrap pretty-printed JSON in Markdown fences. Parse
    // each complete block once and keep fenced error text out of the label parser.
    val blocks = mutableListOf<JsonElement>()
    val outside = StringBuilder()
    val block = StringBuilder()
    val fenceMarker = "```"
    var fenced = false
    var oversized = false
    for (line in text.lineSequence()) {
        val marker = line.trim()
        if (fenced) {
            if (marker == fenceMarker) {
                if (!oversized && blocks.size < 16) {
                    runCatching { Json.parseToJsonElement(block.toString()) }.getOrNull()
                        ?.takeIf { it is JsonObject || it is JsonArray }?.let(blocks::add)
                }
                fenced = false
                block.clear()
                oversized = false
            } else if (!oversized) {
                if (block.length + line.length > 262_144) {
                    oversized = true
                    block.clear()
                } else {
                    block.appendLine(line)
                }
            }
            continue
        }
        if (marker.equals(fenceMarker + "json", ignoreCase = true) || marker == fenceMarker) {
            fenced = true
        } else {
            outside.appendLine(line)
        }
    }
    val plain = outside.toString()
    // Brave also returns one compact JSON object per MCP text block.
    val jsonLines = plain.lineSequence().mapNotNull { line ->
        runCatching { Json.parseToJsonElement(line) }.getOrNull()?.takeIf { it is JsonObject || it is JsonArray }
    }.toList()
    return JsonArray(blocks + jsonLines + labeledSearchSources(plain))
}

/** Preserve provider diagnostics through the MCP text/structured envelope. */
internal fun searchProviderPayload(value: JsonElement?, depth: Int = 0): JsonObject? {
    if (depth > 8) return null
    return when (value) {
        is JsonObject -> searchProviderPayload(value["structuredContent"], depth + 1)
            ?: value.takeIf { it["results"] is JsonArray || it["sources"] is JsonArray }
            ?: listOf("result", "data", "text", "content", "payload").firstNotNullOfOrNull { searchProviderPayload(value[it], depth + 1) }
        is JsonArray -> value.firstNotNullOfOrNull { searchProviderPayload(it, depth + 1) }
        is JsonPrimitive -> if (value.isString) runCatching { Json.parseToJsonElement(value.content) }.getOrNull()?.let { searchProviderPayload(it, depth + 1) } else null
        else -> null
    }
}

internal fun extractSearchSources(value: JsonElement?, depth: Int = 0): List<JsonObject> {
    if (depth > 8) return emptyList()
    return when (value) {
        is JsonArray -> value.flatMap { extractSearchSources(it, depth + 1) }
        is JsonObject -> {
            if (value.stringValue("status") in setOf("unavailable", "failed", "error")) return emptyList()
            if (value["payload_type"] != null && value["payload"] is JsonPrimitive) return extractSearchSources(value["payload"], depth + 1)
            val url = value.stringValue("url", "link", "uri")
            if (url != null) {
                listOf(
                    buildJsonObject {
                        // Page captures, publication provenance, partial-result flags and
                        // verification scope must survive the same contract as URL/title.
                        value.forEach { (key, item) -> put(key, item) }
                        put("url", resolveSearchRedirect(url) ?: url)
                        if (value["truncated"] == JsonPrimitive(true) || evidenceHasTruncation(value)) put("partial", true)
                        if (value["truncated"] == JsonPrimitive(false) && evidenceHasTruncation(value)) put("truncationInconsistent", true)
                        put("title", value.stringValue("title", "name") ?: url)
                        val highlights = (value["highlights"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.joinToString("\n")
                        put("snippet", value.stringValue("snippet", "description", "passage", "content", "text", "raw_content") ?: highlights.orEmpty())
                        if (value.stringValue("evidenceKind") == "CAPTURED_PASSAGE" && value.stringValue("pageText") == null) {
                            value.stringValue("passage")?.let { put("pageText", it) }
                        }
                        value.stringValue("publishedDate", "published_date", "published_at", "date")?.let { put("publishedDate", it) }
                        value.stringValue("engine")?.let { put("engine", it) }
                        (value["engines"] as? JsonArray)?.let { put("engines", it) }
                        for (key in listOf("similarSources", "similarSourceCount", "publisher", "language", "date_source", "published_age", "retrieved_at", "originalUrl", "syndicatedFrom", "canonicalUrl")) value[key]?.let { put(key, it) }
                    }
                )
            } else {
                // A normalized envelope's selected sources are authoritative for
                // delivery. Do not duplicate them through its raw/retained payload.
                val selected = value["sources"] as? JsonArray
                if (selected != null) {
                    extractSearchSources(selected, depth + 1)
                } else {
                    listOf("results", "result", "data", "web", "organic", "organic_results", "search_results", "items", "content", "text", "structuredContent", "resourceLinks", "engines", "detail", "pages", "payload")
                        .flatMap { extractSearchSources(value[it], depth + 1) }
                }
            }
        }
        is JsonPrimitive -> if (value.isString) extractSearchSources(parseSearchPayload(value.content), depth + 1) else emptyList()
        else -> emptyList()
    }
}

private fun JsonObject.stringValue(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
}

private val sourceField = Regex("^(?:\\[\\d+]\\s*)?([A-Za-z][A-Za-z ]*):\\s*(.*)$")
private val markdownSource = Regex("^\\s*(?:#{1,6}\\s+|\\d+\\.\\s+|[-*]\\s+)?\\[([^]\\n]+)]\\((https?://[^\\s)]+)\\)")
private val resultHeading = Regex("^### \\d+\\. (.+)$")
private val boldField = Regex("^\\*\\*([A-Za-z ]+:)\\*\\*\\s*")

private fun labeledSearchSources(text: String): List<JsonObject> {
    val results = mutableListOf<JsonObject>()
    val fields = linkedMapOf<String, String>()
    var activeField: String? = null
    fun finish() {
        if (!fields["url"].isNullOrBlank()) {
            val payload = fields.mapValues { JsonPrimitive(it.value.trim()) }.toMutableMap()
            resolveSearchRedirect(fields.getValue("url"))?.let { payload["url"] = JsonPrimitive(it) }
            if (evidenceHasTruncation(JsonPrimitive(text))) payload["partial"] = JsonPrimitive(true)
            results += JsonObject(payload)
        }
        fields.clear()
        activeField = null
    }
    for (line in text.lineSequence()) {
        // Tavily image results are a separate section, not web sources.
        if (line == "Images:") break
        if (line.trim() == "---") {
            finish()
            continue
        }
        val heading = resultHeading.matchEntire(line)
        if (heading != null) {
            finish()
            fields["title"] = heading.groupValues[1]
            continue
        }
        val match = sourceField.matchEntire(line.replace(Regex("^\\*\\*([A-Za-z ]+)\\*\\*:\\s*"), "$1: ").replace(boldField, "$1 "))
        if (match != null) {
            val key = when (match.groupValues[1].lowercase()) {
                "title" -> "title"
                "url", "url source", "link" -> "url"
                "description", "snippet", "content", "content snippet", "text", "highlights" -> "snippet"
                "published", "published date", "publisheddate" -> "publishedDate"
                else -> null
            }
            if ((key == "title" && "title" in fields && "url" in fields) || (key == "url" && "url" in fields)) finish()
            activeField = if (key == "url" || key == "publishedDate") "snippet" else key
            if (key != null) fields[key] = unquoteSearchScalar(match.groupValues[2])
        } else {
            val link = markdownSource.find(line)
            if (link != null) {
                finish()
                fields["title"] = link.groupValues[1]
                fields["url"] = link.groupValues[2]
                activeField = "snippet"
            } else {
                activeField?.let { key -> fields[key] = listOf(fields[key].orEmpty(), line.trim()).filter { it.isNotEmpty() }.joinToString("\n") }
            }
        }
    }
    finish()
    return results
}

private fun unquoteSearchScalar(value: String): String {
    val text = value.trim()
    if (text in setOf("|", "|-", "|+", ">", ">-", ">+")) return ""
    if (text.startsWith('"') && text.endsWith('"')) {
        return (runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonPrimitive)?.content ?: text.removeSurrounding("\"")
    }
    if (text.startsWith('\'') && text.endsWith('\'')) return text.removeSurrounding("'").replace("''", "'")
    return text
}
