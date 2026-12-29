package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/** Declarative wire format. Normalize into the existing bounded row renderer. */
@Serializable
internal data class VisualSpecV2(
    val version: Int,
    val id: String = "",
    val type: String,
    val title: String,
    val xAxis: Axis = Axis(),
    val yAxis: Axis = Axis(),
    val categories: List<String>,
    val series: List<Series>,
    val dataStatus: String = "",
    val valueUnit: String = "",
    val caption: String = "",
    val sources: List<AnswerDatasetSource> = emptyList(),
    val rowSources: List<List<Int>> = emptyList(),
    val rowStatus: List<String> = emptyList(),
    val calculations: List<Calculation> = emptyList(),
    val interaction: Interaction = Interaction()
) {
    @Serializable
    data class Axis(val type: String = "", val label: String = "", val min: Double? = null, val max: Double? = null)

    @Serializable
    data class Series(val id: String, val label: String, val values: List<String?>, val color: String = "")

    @Serializable
    data class Calculation(val operation: String, val row: Int, val column: Int, val left: Int, val right: Int, val decimals: Int = 2)

    @Serializable
    data class Interaction(
        val tooltip: Boolean = true,
        val zoom: Boolean = true,
        val pan: Boolean = true,
        val legendToggle: Boolean = true,
        val fullscreen: Boolean = true,
        val tableView: Boolean = true
    )

    companion object {
        private val types = setOf("line", "area", "step", "sparkline", "bar", "grouped-bar", "stacked-bar", "stacked-area", "lollipop", "heatmap", "radar", "histogram", "waterfall", "survival")

        fun normalize(raw: String): String? {
            val obj = try {
                Json.parseToJsonElement(raw) as? JsonObject ?: return null
            } catch (_: SerializationException) {
                return null
            } catch (_: IllegalArgumentException) {
                return null
            }
            if ("series" !in obj) return raw
            val spec = try {
                Json.decodeFromJsonElement(serializer(), obj)
            } catch (_: SerializationException) {
                return null
            }
            if (spec.version != 2 ||
                spec.type !in types ||
                spec.categories.size !in 1..64 ||
                spec.series.size !in 1..7 ||
                spec.series.map { it.id }.distinct().size != spec.series.size ||
                spec.series.any { it.id.isBlank() || it.id.length > 80 || it.values.size != spec.categories.size } ||
                spec.xAxis.type !in setOf("", "category", "time") ||
                spec.yAxis.type !in setOf("", "number", "linear") ||
                spec.xAxis.min != null ||
                spec.xAxis.max != null ||
                spec.yAxis.min?.isFinite() == false ||
                spec.yAxis.max?.isFinite() == false ||
                spec.yAxis.min != null &&
                spec.yAxis.max != null &&
                spec.yAxis.min >= spec.yAxis.max
            ) {
                return null
            }
            val colors = if (spec.series.all { it.color.isNotEmpty() }) {
                spec.series.map { it.color }
            } else {
                if (spec.series.any { it.color.isNotEmpty() }) return null
                emptyList()
            }
            if (spec.rowSources.isNotEmpty() &&
                (
                    spec.rowSources.size != spec.categories.size ||
                        spec.rowSources.any { refs -> refs.size > 4 || refs.distinct().size != refs.size || refs.any { it !in spec.sources.indices } }
                    )
            ) {
                return null
            }
            if (spec.calculations.size > 64) return null
            val data = AnswerDataset(
                version = 2, type = spec.type, title = spec.title,
                columns = listOf(spec.xAxis.label.ifBlank { "Category" }) + spec.series.map { it.label },
                rows = spec.categories.mapIndexed { index, category ->
                    listOf(category) + spec.series.map { it.values[index].orEmpty() }
                },
                caption = spec.caption, sources = spec.sources,
                dataStatus = spec.dataStatus, valueUnit = spec.valueUnit, datasetId = spec.id, seriesColors = colors,
                xLabel = spec.xAxis.label, yLabel = spec.yAxis.label,
                yMin = spec.yAxis.min, yMax = spec.yAxis.max, interaction = spec.interaction,
                rowSources = spec.rowSources, rowStatus = spec.rowStatus
            )
            if (spec.calculations.any { !VisualNumericalValidation.matches(data, it) }) return null
            return Json.encodeToString(AnswerDataset.serializer(), data)
        }
    }
}
