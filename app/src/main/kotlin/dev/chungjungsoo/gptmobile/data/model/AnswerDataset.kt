package dev.chungjungsoo.gptmobile.data.model

import java.math.BigDecimal
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** A presentation value only. Decoding a response never executes tools or establishes provenance. */
@Serializable
internal data class AnswerDataset(
    val version: Int,
    val type: String,
    val title: String,
    val columns: List<String>,
    val rows: List<List<String>>,
    val caption: String = "",
    val units: List<String> = emptyList(),
    val notes: List<String> = emptyList(),
    val sources: List<AnswerDatasetSource> = emptyList(),
    val valueUnit: String = "",
    val dataStatus: String = "",
    val xUnit: String = "",
    val intervalLabel: String = "",
    val datasetId: String = "",
    val seriesColors: List<String> = emptyList(),
    val xLabel: String = "",
    val yLabel: String = "",
    val yMin: Double? = null,
    val yMax: Double? = null,
    val interaction: VisualSpecV2.Interaction = VisualSpecV2.Interaction(),
    val rowSources: List<List<Int>> = emptyList(),
    val rowStatus: List<String> = emptyList()
) {
    fun statusAt(index: Int): String = rowStatus.getOrNull(index) ?: dataStatus

    // Only an explicit classification can mark the projection boundary.
    fun isProjected(index: Int): Boolean = statusAt(index).trim().lowercase() in setOf("projected", "forecast", "forecasted")

    internal fun detailColumns() = exportColumns() + listOfNotNull(
        "Unit".takeIf { units.isNotEmpty() },
        "Note".takeIf { notes.isNotEmpty() },
        "Status".takeIf { rowStatus.isNotEmpty() }
    )

    internal fun detailsAt(index: Int) = listOfNotNull(units.getOrNull(index), notes.getOrNull(index), rowStatus.getOrNull(index))

    val supportsStatisticalChart: Boolean
        get() = version == 2 &&
            rows.isNotEmpty() &&
            when (type) {
                "candlestick" ->
                    columns.size == 5 &&
                        rows.all { row ->
                            val values = row.drop(1).mapNotNull(::number)
                            values.size == 4 &&
                                row[0].isNotBlank() &&
                                values[1] >= maxOf(values[0], values[3]) &&
                                values[2] <= minOf(values[0], values[3])
                        }
                "bullet" ->
                    columns.size == 5 &&
                        rows.all { row ->
                            val values = row.drop(1).mapNotNull(::number)
                            values.size == 4 &&
                                row[0].isNotBlank() &&
                                values[2] < values[3] &&
                                values[0] in values[2]..values[3] &&
                                values[1] in values[2]..values[3]
                        }
                "bubble" -> columns.size == 3 && rows.all { row -> row.size == 3 && row.all { number(it) != null } && (number(row[2])?.signum() ?: -1) > 0 }
                "box" ->
                    columns.size == 6 &&
                        rows.all { row ->
                            val values = row.drop(1).mapNotNull(::number)
                            row.size == 6 && row[0].isNotBlank() && values.size == 5 && values.zipWithNext().all { (a, b) -> a <= b }
                        }
                "scatter" -> columns.size == 2 && rows.all { row -> row.size == 2 && row.all { number(it) != null } }
                "interval", "band", "forest" ->
                    columns.size == 4 &&
                        (type != "band" || rows.size >= 2) &&
                        rows.map { it.firstOrNull() }.distinct().size == rows.size &&
                        intervalLabel.isNotBlank() &&
                        rows.all { row ->
                            if (row.size != 4 || row[0].isBlank()) {
                                false
                            } else {
                                val estimate = number(row[1])
                                val lower = number(row[2])
                                val upper = number(row[3])
                                estimate != null && lower != null && upper != null && lower <= estimate && estimate <= upper
                            }
                        }
                else -> false
            }

    fun statisticalScale(columnIndices: List<Int>): AnswerBarScale {
        val values = rows.flatMap { row -> columnIndices.mapNotNull { number(row[it]) } }
        val min = values.minOrNull() ?: BigDecimal.ZERO
        val max = values.maxOrNull() ?: BigDecimal.ZERO
        if (min != max) return AnswerBarScale(min, max)
        val padding = min.abs().multiply(BigDecimal("0.05")).max(BigDecimal("0.000000000001"))
        return AnswerBarScale(min.subtract(padding), max.add(padding))
    }

    fun statisticalValue(row: Int, column: Int): String {
        val unit = if (type in setOf("scatter", "bubble") && column == 0) {
            xUnit
        } else if (column > 0) {
            valueUnit
        } else {
            ""
        }
        val raw = rows[row][column]
        return if (unit.isBlank()) raw else "$raw $unit"
    }

    val supportsSeriesChart: Boolean
        get() = version == 2 &&
            type in seriesTypes &&
            columns.size in 2..8 &&
            rows.isNotEmpty() &&
            rows.all { it.size == columns.size && it.first().isNotBlank() && it.drop(1).all { cell -> cell.isBlank() || number(cell) != null } } &&
            rows.map { it.first() }.distinct().size == rows.size &&
            (1 until columns.size).all { column -> rows.any { number(it[column]) != null } }

    fun seriesScale(): AnswerBarScale {
        val values = rows.flatMap { row -> row.drop(1).mapNotNull(::number) }
        val low = minOf(values.minOrNull() ?: BigDecimal.ZERO, BigDecimal.ZERO)
        val high = maxOf(values.maxOrNull() ?: BigDecimal.ZERO, BigDecimal.ZERO)
        return AnswerBarScale(yMin?.toBigDecimal() ?: low, yMax?.toBigDecimal() ?: high)
    }

    fun seriesValue(row: Int, column: Int): String {
        val value = rows[row][column]
        return if (value.isBlank()) {
            "Not available"
        } else {
            value + when (valueUnit) {
                "" -> ""
                "%", "°" -> valueUnit
                else -> " $valueUnit"
            }
        }
    }

    val supportsBarChart: Boolean
        get() = type in setOf("bars", "table") &&
            columns.size == 2 &&
            rows.all {
                it[0].isNotBlank() && (it[1].isBlank() || number(it[1]) != null)
            } &&
            rows.any { number(it[1]) != null } &&
            units.distinct().size <= 1

    fun ordered(column: Int?, descending: Boolean): List<List<String>> = orderedIndices(column, descending).map(rows::get)

    fun orderedIndices(column: Int?, descending: Boolean): List<Int> {
        if (column == null || column !in columns.indices) return rows.indices.toList()
        val (present, missing) = rows.indices.partition { rows[it][column].isNotBlank() }
        val numeric = present.all { number(rows[it][column]) != null }
        val comparator = if (numeric) compareBy<Int> { number(rows[it][column]) } else compareBy(String.CASE_INSENSITIVE_ORDER) { index: Int -> rows[index][column] }
        return present.sortedWith(if (descending) comparator.reversed() else comparator) + missing
    }

    fun displayedValue(index: Int): String {
        val value = rows[index][1]
        if (value.isBlank()) return "Not available"
        return value + units.getOrNull(index)?.takeIf(String::isNotBlank)?.let { if (it in setOf("%", "°")) it else " $it" }.orEmpty()
    }

    /** Both ends and zero share one domain, including negative, zero and missing observations. */
    fun barScale(): AnswerBarScale {
        val values = rows.mapNotNull { number(it.getOrElse(1) { "" }) }
        return AnswerBarScale(minOf(values.minOrNull() ?: BigDecimal.ZERO, BigDecimal.ZERO), maxOf(values.maxOrNull() ?: BigDecimal.ZERO, BigDecimal.ZERO))
    }

    fun csvWithDetails(indices: List<Int>): String {
        val header = detailColumns()
        val records = indices.map { index -> rows[index] + detailsAt(index) }
        return csvRows(listOf(header) + records)
    }

    internal fun exportColumns(): List<String> = columns.mapIndexed { index, name ->
        val unit = if (index == 0) xUnit else valueUnit
        if (unit.isBlank()) name else "$name ($unit)"
    }

    fun csv(orderedRows: List<List<String>>): String = csvRows(listOf(exportColumns()) + orderedRows)

    fun markdown(): String = buildString {
        append("**").append(markdownCell(title)).append("**\n\n")
        if (caption.isNotEmpty()) append(markdownCell(caption)).append("\n\n")
        if (dataStatus.isNotBlank()) append("Data status: ").append(markdownCell(dataStatus)).append("\n\n")
        if (intervalLabel.isNotBlank()) append("Interval: ").append(markdownCell(intervalLabel)).append("\n\n")
        val header = detailColumns()
        append("| ").append(header.joinToString(" | ", transform = ::markdownCell)).append(" |\n")
        append("| ").append(header.joinToString(" | ") { "---" }).append(" |\n")
        rows.forEachIndexed { index, row ->
            val cells = row.map { it.ifBlank { "Not available" } } + detailsAt(index)
            append("| ").append(cells.joinToString(" | ", transform = ::markdownCell)).append(" |\n")
        }
        if (type == "distribution") append("\nShares are relative to the listed values.\n")
        sources.forEach { append("\n").append(markdownCell(it.title)).append(": <").append(it.url).append(">\n") }
    }

    companion object {
        private val seriesTypes = setOf("line", "area", "grouped-bar", "step", "sparkline", "stacked-bar", "stacked-area", "lollipop", "heatmap", "radar", "histogram", "waterfall", "survival")
        private val graphNounRequest = Regex("""(?i)^(?:please\s+)?(?:an?\s+)?(?:(?:bar|line|scatter|area|pie)\s+)?(?:chart|graph|plot)\s+(?:of|showing|comparing)\s+\S""")
        private val numericLiteral = Regex("""-?\d{1,24}(?:\.\d{1,12})?""")
        private val request = Regex("""(?i)\b(?:charts?|graphs?|tabulate|tables?|plots?|map|sources|diagram|flowchart|timeline|compare|comparison|versus|vs|difference between|metrics?|counts?|statistics|data|diagnostics?|benchmarks?|breakdown|trends?|reports?|results|performance|dashboard|rankings?|rates?|percentages?|prices|costs|growth|decline|projections?|forecasts?|depopulation|population|over time|time series|by (?:year|month|quarter|country|region)|year[ -]over[ -]year|correlation|scatter|relationship between|proportions?|market shares?|composition|heat ?map|capability matrix|key (?:figures|numbers)|exact values|chronology|historical change)\b""")
        private val measurement = Regex("""(?<![\w.])[-+−]?\d{1,24}(?:\.\d{1,12})?%?(?!\w|\.\d)""")
        private val textOnly = Regex("""(?i)\b(?:plain[ -]?text(?:\s+only)?|(?:text|prose)[ -]only|only\s+(?:text|prose)|(?:no|without|avoid|do\s+not\s+(?:use|include|show)|don['’]t\s+(?:use|include|show))\s+(?:any\s+)?(?:charts?|graphs?|visuals?|visualizations?|tables?|diagrams?|markdown))\b""")
        private val restrictedFormat = Regex("""(?i)\b(?:(?:as|in|return|output|only|use)\s+(?:valid\s+)?(?:json|csv|tsv|yaml|xml)|(?:json|csv|tsv|yaml|xml|code|bullets?)\s+only|(?:in|as|use)\s+(?:a\s+)?(?:markdown\s+)?table|(?:single|one|1)\s+(?:sentence|word|line)|exactly\s+[\d,]+\s+words?|(?:bullet(?:ed)?|numbered)\s+(?:points?|list))\b""")
        private const val STATUS_HINT = "For version 2, omit dataStatus or use only observed, estimated, projected, calculated, illustrative or target. For mixed data omit dataStatus and use rowStatus with one of these labels per row, and put projection dates and assumptions in caption. Avoid duplicating the same rows in Markdown."

        fun hasDataCue(task: String): Boolean {
            val current = task.take(4096)
            return request.containsMatchIn(current) ||
                (current.any(Char::isLetter) && measurement.findAll(current).take(3).count() == 3)
        }

        fun requiresGraph(task: String): Boolean {
            val current = task.trim().take(4096)
            if (textOnly.containsMatchIn(current)) return false
            // Only direct deliverables, not requests to design, implement or explain chart code.
            val direct = Regex("""(?i)^(?:please\s+)?(?:can you\s+|could you\s+)?(?:plot|graph|chart)\s+\S""").containsMatchIn(current)
            return (direct || graphNounRequest.containsMatchIn(current) || Regex("""(?i)^(?:please\s+)?(?:can you\s+|could you\s+)?(?:show|provide|give|draw|plot|graph|chart|generate|create|make|include)\b[^\n.!?]{0,180}\b(?:charts?|graphs?|plots?)\b""").containsMatchIn(current)) &&
                !Regex("""(?i)\b(?:how to|design plan|example code)\b|\b(?:chart|graph|plot)s?\s+(?:code|library|libraries|renderer|implementation|component|widget)\b|\b(?:code|implementation|renderer|library)\s+(?:for|of|to)\b""").containsMatchIn(current)
        }

        fun allowsAutomaticVisuals(task: String): Boolean {
            val current = task.take(4096)
            return !textOnly.containsMatchIn(current) && !restrictedFormat.containsMatchIn(current)
        }

        fun proVisualInstruction(capacity: Int): String {
            if (capacity < 4096) return ""
            return "\nFor PRO research, place each gptmobile-visual beside its finding. Include verified source URLs, dates and scope when available. Label projections and uncertainty. Never chart speculation."
        }

        fun isVisualFence(language: String?): Boolean = language?.trim()?.lowercase(java.util.Locale.ROOT) in setOf("gpt-ui", "gptmobile-visual", "gpt-visual", "chart", "chartjs", "chart.js", "graph", "visual", "nexus-visual", "diagram", "mermaid", "chart-json", "graph-json", "gptmobile-chart")

        fun number(text: String): BigDecimal? = text.takeIf(numericLiteral::matches)?.toBigDecimalOrNull()

        // A mixed historical/projected series can have more than one status. Keep the
        // supplied scope visible as plain text, never as a verification badge or link.
        private val statusKind = Regex("""(?i)\b(?:observed|calculated|estimated?|estimates|illustrative|target|projected|projections?|forecasts?|forecasted)\b""")
        private val authorityClaim = Regex("""(?i)\b(?:verified|validated|certified|guaranteed|confirmed|proven)\b""")

        private fun validStatus(status: String): Boolean = status.isEmpty() ||
            (
                status.length <= 160 &&
                    status.all { it.isLetterOrDigit() || it in " .,:;()/%+–—-'’" } &&
                    statusKind.containsMatchIn(status) &&
                    !authorityClaim.containsMatchIn(status)
                )

        /** Longest text that a diagram node can show. */
        const val DIAGRAM_LABEL = 64

        fun parse(raw: String): AnswerDataset? {
            if (raw.length !in 2..32768 || raw.lastOrNull { !it.isWhitespace() } != '}' || !boundedNesting(raw)) return null
            val normalized = VisualSpecV2.normalize(raw) ?: return null
            val decoded = try {
                Json.decodeFromString(serializer(), normalized)
            } catch (_: SerializationException) {
                return null
            }
            // Accept common names for the bounded, selectable distribution donut.
            val data = if (decoded.version == 2 && decoded.type == "bar") {
                decoded.copy(type = "grouped-bar")
            } else if (decoded.version == 1 && decoded.type in setOf("donut", "doughnut")) {
                decoded.copy(type = "distribution")
            } else {
                decoded
            }
            fun label(text: String, max: Int) = text.isNotBlank() && text.length <= max && text.none(Char::isISOControl)
            val legacy = data.version == 1 && data.type in setOf("table", "bars", "metrics", "overview", "timeline", "distribution", "places", "sources", "diagram")
            val series = data.version == 2 && data.type in seriesTypes
            val statistical = data.version == 2 && data.type in setOf("scatter", "bubble", "box", "candlestick", "bullet", "interval", "band", "forest")
            if ((!legacy && !series && !statistical) || !label(data.title, 120)) return null
            if (data.datasetId.length > 80 ||
                data.datasetId.any(Char::isISOControl) ||
                data.xLabel.length > 80 ||
                data.xLabel.any(Char::isISOControl) ||
                data.yLabel.length > 80 ||
                data.yLabel.any(Char::isISOControl) ||
                data.seriesColors.size > 7 ||
                data.seriesColors.any { !Regex("#[0-9a-fA-F]{6}").matches(it) } ||
                data.seriesColors.isNotEmpty() &&
                data.seriesColors.size != data.columns.size - 1
            ) {
                return null
            }
            if (data.rowStatus.isNotEmpty()) {
                val allowed = setOf("observed", "calculated", "estimated", "projected", "illustrative", "target")
                if (legacy || data.rowStatus.size != data.rows.size || data.rowStatus.any { it !in allowed }) return null
                if (data.dataStatus.lowercase() in allowed && data.rowStatus.any { it != data.dataStatus.lowercase() }) return null
            }
            if (data.rowSources.isNotEmpty() &&
                (
                    data.rowSources.size != data.rows.size ||
                        data.rowSources.any { refs -> refs.size > 4 || refs.distinct().size != refs.size || refs.any { it !in data.sources.indices } }
                    )
            ) {
                return null
            }
            if (data.yMin?.let { !it.isFinite() || kotlin.math.abs(it) > 1e24 } == true ||
                data.yMax?.let { !it.isFinite() || kotlin.math.abs(it) > 1e24 } == true ||
                data.yMin != null &&
                data.yMax != null &&
                data.yMin >= data.yMax
            ) {
                return null
            }
            if (data.yMin != null || data.yMax != null) {
                val values = data.rows.flatMap { it.drop(1).mapNotNull(::number) }
                if (values.any { data.yMin != null && it < data.yMin.toBigDecimal() || data.yMax != null && it > data.yMax.toBigDecimal() }) return null
            }
            if (data.type in setOf("histogram", "waterfall") && data.columns.size != 2) return null
            if (data.type == "waterfall" && data.rows.any { it.getOrNull(1)?.isBlank() != false }) return null
            if (data.type in setOf("histogram", "radar") && data.rows.any { row -> row.drop(1).any { (number(it)?.signum() ?: 0) < 0 } }) return null
            if (data.type == "radar" && data.rows.size < 3) return null
            if (data.type == "survival") {
                if (data.columns.size != 2 || data.rows.any { row -> row.getOrNull(1)?.let(::number)?.let { value -> value < BigDecimal.ZERO || value > BigDecimal.ONE } != false }) return null
                if (data.rows.mapNotNull { number(it[1]) }.zipWithNext().any { (a, b) -> b > a }) return null
            }
            if (data.type in setOf("stacked-bar", "stacked-area") &&
                (data.yMin != null || data.yMax != null || data.rows.any { row -> row.drop(1).any { (number(it)?.signum() ?: 0) < 0 } })
            ) {
                return null
            }
            if (legacy && (data.datasetId.isNotEmpty() || data.seriesColors.isNotEmpty() || data.xLabel.isNotEmpty() || data.yLabel.isNotEmpty() || data.yMin != null || data.yMax != null || data.interaction != VisualSpecV2.Interaction() || data.rowSources.isNotEmpty())) return null
            if (data.valueUnit.length > 24 || data.valueUnit.any(Char::isISOControl) || !validStatus(data.dataStatus)) return null
            if (legacy && (data.valueUnit.isNotEmpty() || data.dataStatus.isNotEmpty())) return null
            if (data.xUnit.isNotEmpty() && (data.type !in setOf("scatter", "bubble") || !label(data.xUnit, 24))) return null
            if (data.intervalLabel.isNotEmpty() && (data.type !in setOf("interval", "band", "forest") || !label(data.intervalLabel, 80))) return null
            if (data.columns.size !in 1..8 || data.columns.any { !label(it, 80) } || data.columns.distinct().size != data.columns.size) return null
            if (data.rows.size !in 1..64 || data.rows.any { row -> row.size != data.columns.size || row.any { it.length > 256 || it.any(Char::isISOControl) } }) return null
            if (data.caption.length > 400 || data.caption.any(Char::isISOControl)) return null
            if (data.units.isNotEmpty() && (data.columns.size != 2 || data.units.size != data.rows.size || data.units.any { it.length > 24 || it.any(Char::isISOControl) })) return null
            if (data.notes.isNotEmpty() && (data.notes.size != data.rows.size || data.notes.any { it.length > 200 || it.any(Char::isISOControl) })) return null
            if (data.sources.size > 4 || data.sources.any { !label(it.title, 80) || it.url.length > 2048 || sourceHost(it.url) == null }) return null
            if (series && (!data.supportsSeriesChart || data.units.isNotEmpty())) return null
            if (statistical && (!data.supportsStatisticalChart || data.units.isNotEmpty())) return null
            if (data.type == "bars" && !data.supportsBarChart) return null
            if (data.type == "metrics" &&
                (
                    data.columns.size != 2 ||
                        data.rows.size > 6 ||
                        data.rows.any { !label(it[0], 64) || it[1].isNotBlank() && number(it[1]) == null } ||
                        data.rows.distinctBy { it[0] }.size != data.rows.size
                    )
            ) {
                return null
            }
            if (data.type == "overview" && (data.columns.size != 2 || data.rows.size > 12 || data.rows.any { !label(it[0], 80) })) return null
            if (data.type == "timeline" && (data.columns.size != TimelinePanels.COLUMNS || data.rows.size !in TimelinePanels.MIN..TimelinePanels.MAX || data.rows.any { !label(it[0], TimelinePanels.DATE) || !label(it[1], TimelinePanels.EVENT) })) return null
            if (data.type == "distribution" &&
                (data.columns.size != 2 || data.rows.size > 12 || data.units.distinct().size > 1 || data.rows.any { !label(it[0], 80) || (number(it[1])?.signum() ?: -1) < 0 })
            ) {
                return null
            }
            if (data.type == "places" &&
                (
                    data.rows.size > 12 ||
                        data.columns.size != 3 ||
                        data.rows.any { row ->
                            row[0].isBlank() ||
                                number(row[1])?.toDouble()?.let { it in -90.0..90.0 } != true ||
                                number(row[2])?.toDouble()?.let { it in -180.0..180.0 } != true
                        }
                    )
            ) {
                return null
            }
            if (data.type == "sources" && (data.columns.size != 2 || data.rows.any { it[0].isBlank() || sourceHost(it[1]) == null })) return null
            if (data.type == "diagram" &&
                (
                    data.columns.size != 2 ||
                        data.rows.size > 32 ||
                        data.rows.flatten().distinct().size > 16 ||
                        data.rows.distinct().size != data.rows.size ||
                        data.rows.any { edge -> edge.any { !label(it, 256) } }
                    )
            ) {
                return null
            }
            // A node box cannot hold a long label, but its facts are still valid.
            // Show the same edges as a table instead of rejecting the whole answer.
            if (data.type == "diagram" && data.rows.any { edge -> edge.any { it.length > DIAGRAM_LABEL } }) return data.copy(type = "table")
            return data
        }

        fun sourceHost(value: String): String? = try {
            val uri = java.net.URI(value)
            uri.host?.takeIf { uri.scheme.equals("https", ignoreCase = true) && uri.userInfo == null && value.none { char -> char.isWhitespace() || char.isISOControl() || char in "<>" } }
        } catch (_: java.net.URISyntaxException) {
            null
        }

        fun instruction(task: String, capacity: Int): String {
            val currentTask = task.take(4096)
            if (textOnly.containsMatchIn(currentTask)) return ""
            if (requiresGraph(currentTask) && capacity >= 2048) {
                return "\nIf the user requests a graph, include a complete native graph rather than only a table when the data supports it. " +
                    """Use a gptmobile-visual fenced JSON object: {"version":2,"type":"line","title":"…","columns":["Category","Series A","Series B"],"rows":[["A","12","15"],["B","18",""]],"valueUnit":"%","dataStatus":"illustrative"}. """ +
                    "Types: line, step, sparkline or area for ordered trends; stacked-bar or stacked-area for additive same-unit series; lollipop for category comparisons; heatmap for a numeric matrix; radar for comparable nonnegative metrics; histogram for pre-binned counts; waterfall for additive changes; grouped-bar for comparisons; scatter uses two numeric X,Y columns with xUnit and valueUnit; bubble uses numeric X,Y,positive size; candlestick uses date, open, high, low, close; bullet uses label, actual, target, minimum, maximum; survival uses ordered time and nonincreasing probabilities from 0 to 1; box uses category, minimum, Q1, median, Q3, maximum; forest uses interval columns; interval or band uses four columns category, estimate, lower, upper and intervalLabel (e.g. reported 95% CI); band requires ordered categories and at least two rows. Never invent intervals or claim causation from scatter. For line, area and grouped-bar all series must share a unit; use separate graphs otherwise. Numbers are unformatted strings; blank means unknown, never zero. Keep source citations and scope in prose. $STATUS_HINT Never invent evidence; if a graph is impossible explain why. Keep the block compact and complete."
            }
            if (capacity < 4096 || !allowsAutomaticVisuals(currentTask)) return ""
            val relevant = hasDataCue(currentTask)
            if (!relevant && (capacity < 16384 || currentTask.trim().length < 32)) return ""
            if (!relevant) {
                return "\nIf retrieved evidence contains comparable records, include a compact gptmobile-visual fenced JSON table: " +
                    """{"version":1,"type":"table","title":"…","columns":["Item","Value"],"rows":[["…","…"]]}. """ +
                    "Use only supported data. Honor the requested format and keep simple answers in prose."
            }
            return "\nFor a meaningful comparison, trend or structured lookup, include a compact gptmobile-visual fenced JSON block beside the finding. " +
                """Example shape: {"version":2,"type":"line","title":"Trend","columns":["Year","Value"],"rows":[["2023","12"],["2024","15"]],"valueUnit":"%","dataStatus":"illustrative"}. """ +
                "Replace all example labels and values. Use version 2 line for ordered trends or grouped-bar for comparable series with a common valueUnit. $STATUS_HINT " +
                "Use version 1 without valueUnit or dataStatus for table (exact records or mixed units), bars (same-unit comparisons), metrics (up to six numeric pairs), or distribution (nonnegative parts of a stated whole). " +
                (if (capacity >= 8192) "For version 1 use overview for label/text pairs, timeline for dated events, places for name/latitude/longitude or diagram for explicit from/to edges. Optional units and notes arrays match the rows. Sources use title and HTTPS url. " else "") +
                "Numbers are unformatted strings. A blank means unknown, never zero. Never invent values. Cite evidence and explain the finding in prose. Honor the requested format. Use prose alone for simple answers."
        }

        private fun csvRows(rows: List<List<String>>): String = rows.joinToString("\r\n", postfix = "\r\n") { row ->
            row.joinToString(",") { cell ->
                val prefix = if (cell.trimStart().firstOrNull() in listOf('=', '+', '-', '@') && number(cell) == null) "'" else ""
                "\"" + prefix + cell.replace("\"", "\"\"") + "\""
            }
        }

        private fun markdownCell(value: String): String = buildString {
            value.forEach {
                if (it in "\\|*_`[]<>") append('\\')
                append(it)
            }
        }

        internal fun boundedNesting(raw: String): Boolean {
            var depth = 0
            var quoted = false
            var escaped = false
            raw.forEach { character ->
                if (escaped) {
                    escaped = false
                } else if (quoted && character == '\\') {
                    escaped = true
                } else if (character == '"') {
                    quoted = !quoted
                } else if (!quoted) {
                    if (character == '{' || character == '[') depth++
                    if (character == '}' || character == ']') depth--
                    if (depth !in 0..6) return false
                }
            }
            return depth == 0 && !quoted
        }
    }
}

@Serializable
internal data class AnswerDatasetSource(val title: String, val url: String)

internal data class AnswerBarScale(val minimum: BigDecimal, val maximum: BigDecimal) {
    fun position(value: BigDecimal): Float {
        val span = maximum.subtract(minimum).toDouble()
        return if (span > 0.0) (value.subtract(minimum).toDouble() / span).toFloat().coerceIn(0f, 1f) else 0f
    }

    val zero: Float get() = position(BigDecimal.ZERO)
}
