package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Small declarative subsets only. Never load scripts, HTML, callbacks or external data. */
internal object VisualFenceAdapter {
    private val edge = Regex("""([\w-]+)(?:\[([^\[\]<>]{1,80})])?\s*-->\s*([\w-]+)(?:\[([^\[\]<>]{1,80})])?""")
    private val header = Regex("""(?:graph|flowchart)\s+(?:TD|TB|LR|RL|BT)""")
    private fun diagram(raw: String): AnswerDataset? {
        val lines = raw.trim().lines().map { it.trim().removeSuffix(";") }.filter(String::isNotEmpty)
        if (lines.size !in 2..33 || !header.matches(lines.first())) return null
        val names = mutableMapOf<String, String>()
        val links = lines.drop(1).map {
            val match = edge.matchEntire(it) ?: return null
            val (from, a, to, b) = match.destructured
            for ((key, name) in listOf(from to a, to to b)) {
                if (name.isNotBlank()) {
                    if (names[key]?.let { old -> old != name } == true) return null
                    names[key] = name
                }
            }
            listOf(from, to)
        }
        return AnswerDataset(1, "diagram", "Flow", listOf("From", "To"), links.map { pair -> pair.map { names[it] ?: it } })
    }

    fun standalone(payload: String): AnswerDataset? =
        if (payload.length in 2..32768 && payload.startsWith("{")) parse("json", payload) else null

    fun parse(language: String?, payload: String): AnswerDataset? {
        if (payload.length !in 2..32768) return null
        if (language == "mermaid") return diagram(payload)?.validated()
        if (payload.trimStart().firstOrNull() != '{' || !AnswerDataset.boundedNesting(payload)) return null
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
        if (root.keys.any { it !in setOf("type", "data", "title", "options") }) return null
        val type = when ((root["type"] as? JsonPrimitive)?.content) {
            "bar" -> "grouped-bar"
            "line" -> "line"
            "doughnut", "pie" -> "distribution"
            else -> return null
        }
        val values = root["data"] as? JsonObject ?: return null
        val categories = values["labels"] as? JsonArray ?: return null
        val series = values["datasets"] as? JsonArray ?: return null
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
        val title = (root["title"] as? JsonPrimitive)?.content ?: columns.drop(1).joinToString(" · ")
        return AnswerDataset(if (type == "distribution") 1 else 2, type, title, columns, rows).validated()
    }

    private fun AnswerDataset.validated() = AnswerDataset.parse(Json.encodeToString(this))
}
