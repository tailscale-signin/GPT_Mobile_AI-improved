package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Small declarative subsets only. Never load scripts, HTML, callbacks or external data. */
internal object VisualFenceAdapter {
    private val chartType = Regex(""""type"\s*:\s*"(?:line|bar|pie|doughnut|grouped-bar|timeline|diagram)"""")
    private val schema = Regex(""""version"\s*:\s*[12]\b""")
    private val columns = Regex(""""columns"\s*:\s*\[""")
    private val series = Regex(""""datasets"\s*:\s*\[""")

    fun looksVisual(payload: String): Boolean {
        val start = payload.take(768).trimStart()
        if (!start.startsWith("{")) return false
        return chartType.containsMatchIn(start) ||
            series.containsMatchIn(start) ||
            schema.containsMatchIn(start) &&
            columns.containsMatchIn(start)
    }

    fun standalone(payload: String): AnswerDataset? =
        if (payload.length in 2..32768 && payload.startsWith("{")) parse("json", payload) else null

    /** Recovery is presentation-only. An unsupported chart is never treated as a completed graph. */
    fun tableFallback(payload: String): AnswerDataset? {
        if (payload.length !in 2..32768 || !AnswerDataset.boundedNesting(payload)) return null
        val root = try {
            Json.parseToJsonElement(payload) as? JsonObject ?: return null
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (root["version"] != JsonPrimitive(2) || "rows" !in root || "columns" !in root) return null
        val kind = (root["type"] as? JsonPrimitive)?.content
        if (kind !in setOf("column", "column-chart", "horizontal-bar", "bar-chart", "ranking", "bars", "table")) return null
        // Reuse the entire numeric, metadata, link and size validator before exposing cells.
        return parse(null, JsonObject(root + ("type" to JsonPrimitive("grouped-bar"))).toString())
    }

    fun parse(language: String?, payload: String): AnswerDataset? {
        if (payload.length !in 2..32768) return null
        if (payload.trimStart().firstOrNull() != '{') {
            return if (language.isNullOrBlank() || language.equals("mermaid", true) || AnswerDataset.isVisualFence(language)) {
                DeclarativeDiagram.read(payload)?.validated()
            } else {
                null
            }
        }
        if (!AnswerDataset.boundedNesting(payload)) return null
        AnswerDataset.parse(payload)?.let { return it }
        val root = try {
            Json.parseToJsonElement(payload) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: return null
        if ("version" in root && "columns" in root && "rows" in root) {
            // Some providers emit JSON numbers where the native protocol requires decimal strings.
            val rows = root["rows"] as? JsonArray ?: return null
            if (rows.size !in 1..64) return null
            val fixed = JsonArray(
                rows.map { row ->
                    val cells = row as? JsonArray ?: return null
                    if (cells.size !in 1..8) return null
                    JsonArray(
                        cells.map { cell ->
                            when {
                                cell == JsonNull -> JsonPrimitive("")
                                cell !is JsonPrimitive -> return null
                                cell.isString -> cell
                                AnswerDataset.number(cell.content) != null -> JsonPrimitive(cell.content)
                                else -> return null
                            }
                        }
                    )
                }
            )
            return AnswerDataset.parse(JsonObject(root + ("rows" to fixed)).toString())
        }
        // Providers also emit compact {type, labels, values} or {type, labels, datasets}.
        val compact = "labels" in root
        val allowed = if (compact) setOf("type", "title", "labels", "values", "data", "datasets", "label") else setOf("type", "data", "title", "options")
        if (root.keys.any { it !in allowed }) return null
        if (compact && listOf("data", "values", "datasets").count { it in root } != 1) return null
        val type = when ((root["type"] as? JsonPrimitive)?.content) {
            "bar" -> "grouped-bar"
            "line" -> "line"
            "doughnut", "pie" -> "distribution"
            else -> return null
        }
        val values = if (compact) root else root["data"] as? JsonObject ?: return null
        val categories = values["labels"] as? JsonArray ?: return null
        val series = if (compact && "datasets" !in values) {
            val data = (values["values"] ?: values["data"]) as? JsonArray ?: return null
            JsonArray(listOf(JsonObject(mapOf("data" to data, "label" to (values["label"] ?: JsonPrimitive("Value"))))))
        } else {
            values["datasets"] as? JsonArray ?: return null
        }
        if (series.size !in 1..7 || categories.size !in 1..64 || type == "distribution" && series.size != 1) return null
        val columns = mutableListOf("Category")
        val data = series.mapIndexed { index, item ->
            val seriesObject = item as? JsonObject ?: return null
            if ("yAxisID" in seriesObject || "type" in seriesObject || "stack" in seriesObject) return null
            columns.add((seriesObject["label"] as? JsonPrimitive)?.content ?: "Series ${index + 1}")
            (seriesObject["data"] as? JsonArray)?.takeIf { it.size == categories.size } ?: return null
        }
        val rows = categories.mapIndexed { i, label ->
            if (label !is JsonPrimitive || label == JsonNull) return null
            listOf(label.content) + data.map { seriesData ->
                val cell = seriesData[i] as? JsonPrimitive ?: return null
                if (cell == JsonNull) "" else cell.content.also { if (AnswerDataset.number(it) == null) return null }
            }
        }
        val options = root["options"] as? JsonObject
        val plugins = options?.get("plugins") as? JsonObject
        val heading = (plugins?.get("title") ?: options?.get("title")) as? JsonObject
        val title = (root["title"] as? JsonPrimitive)?.content ?: (heading?.get("text") as? JsonPrimitive)?.content ?: columns.drop(1).joinToString(" · ")
        return AnswerDataset(if (type == "distribution") 1 else 2, type, title, columns, rows).validated()
    }

    private fun AnswerDataset.validated() = AnswerDataset.parse(Json.encodeToString(this))
}
