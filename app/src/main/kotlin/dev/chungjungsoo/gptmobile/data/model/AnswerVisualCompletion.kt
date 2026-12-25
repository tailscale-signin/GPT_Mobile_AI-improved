package dev.chungjungsoo.gptmobile.data.model

/** Detect only observable structural problems. A valid graph does not prove its source claims. */
internal object AnswerVisualCompletion {
    private val noData = Regex("""(?i)\b(?:insufficient|not enough|no reliable|no numerical|no usable|no comparable|not available|unavailable)\b[^.!?\n]{0,100}\b(?:data|values|figures|observations|measurements)\b|\b(?:data|values|figures|observations|measurements)\b[^.!?\n]{0,100}\b(?:unavailable|insufficient|not available|not provided)\b""")
    fun failures(request: String, answer: String): List<String> {
        val required = AnswerDataset.requiresGraph(request)
        val timeline = TimelinePanels.required(request)
        if (!timeline && !required && "```" !in answer && "~~~" !in answer) return emptyList()
        var fence = ""
        var visual = false
        var candidate = false
        var invalid = false
        var graphs = 0
        var timelines = 0
        val payload = StringBuilder()
        val prose = StringBuilder()
        for (raw in answer.lineSequence()) {
            val line = raw.trimStart(' ')
            val indented = raw.length - line.length > 3
            if (fence.isEmpty()) {
                val char = line.firstOrNull()
                if (!indented && (char == '`' || char == '~')) {
                    val marker = line.takeWhile { it == char }
                    if (marker.length >= 3) {
                        fence = marker
                        val language = line.drop(marker.length).trim().lowercase()
                        visual = AnswerDataset.isVisualFence(language)
                        candidate = (required || timeline) && language in setOf("json", "")
                        payload.clear()
                        continue
                    }
                }
                if (prose.length < 8192) prose.appendLine(raw.take(8192 - prose.length))
            } else if (!indented && line.trimEnd().let { it.length >= fence.length && it.all { ch -> ch == fence.first() } }) {
                if (visual || candidate) {
                    val data = if (payload.length <= 32768) VisualFenceAdapter.parse(null, payload.toString()) else null
                    if (data == null) {
                        if (visual) invalid = true
                    } else if (data.type == "timeline") {
                        timelines++
                    } else if (data.supportsStatisticalChart || data.supportsSeriesChart || data.type == "bars" || data.type == "distribution") {
                        graphs++
                    }
                }
                fence = ""
                visual = false
                candidate = false
            } else if ((visual || candidate) && payload.length <= 32768) {
                payload.appendLine(raw.take(32769 - payload.length))
            }
        }
        return buildList {
            if (invalid || visual) add("INVALID_OR_INCOMPLETE_VISUAL")
            if (timeline && timelines == 0 && !noData.containsMatchIn(prose)) add("REQUESTED_TIMELINE_MISSING")
            // Permit a transparent lack-of-data response; never require fabricated values.
            if (required && graphs == 0 && !noData.containsMatchIn(prose)) add("REQUESTED_GRAPH_MISSING")
        }
    }
}
