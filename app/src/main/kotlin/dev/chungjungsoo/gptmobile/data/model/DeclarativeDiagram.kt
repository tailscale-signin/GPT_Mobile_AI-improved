package dev.chungjungsoo.gptmobile.data.model

/** A bounded subset of Mermaid. No WebView, JavaScript, links, directives or remote data. */
internal object DeclarativeDiagram {
    private val flowHeader = Regex("""(?:graph|flowchart)\s+(?:TD|TB|LR|RL|BT)""")
    private val node = Regex("""([\w-]{1,64})(?:\[([^\[\]<>]{1,66})\]|\(([^()<>]{1,66})\)|\{([^{}<>]{1,66})\})?""")
    private val pieHeader = Regex("""pie(?:\s+showData)?(?:\s+title\s+(.{1,120}))?""")
    private val pieSlice = Regex("""["]([^"<>]{1,80})["]\s*:\s*([0-9]+(?:\.[0-9]+)?)""")

    fun read(input: String): AnswerDataset? {
        if (input.length !in 2..32768 || '<' in input || "%%" in input) return null
        val lines = input.lineSequence().map { it.trim().removeSuffix(";") }.filter { it.isNotEmpty() }.take(67).toList()
        if (lines.size !in 2..66) return null
        val first = lines.first()
        val body = lines.drop(1)
        val pie = pieHeader.matchEntire(first)
        return when {
            flowHeader.matches(first) -> flow(body)
            pie != null -> {
                val rows = body.map { line ->
                    val values = pieSlice.matchEntire(line)?.groupValues ?: return null
                    listOf(values[1], values[2])
                }
                if (rows.map { it.first() }.distinct().size != rows.size) return null
                AnswerDataset(1, "distribution", pie.groupValues[1].ifBlank { "Distribution" }, listOf("Category", "Value"), rows)
            }
            first == "xychart-beta" || first == "xychart" -> series(body)
            else -> null
        }
    }

    private fun flow(lines: List<String>): AnswerDataset? {
        val labels = mutableMapOf<String, String>()
        val links = mutableListOf<List<String>>()
        for (line in lines) {
            val chain = line.split("-->", limit = 34)
            if (chain.size !in 2..33 || links.size + chain.size - 1 > 32) return null
            val ids = chain.map { expression ->
                val parts = node.matchEntire(expression.trim())?.groupValues ?: return null
                val id = parts[1]
                val label = parts.drop(2).firstOrNull(String::isNotBlank)?.removeSurrounding("\"")
                if (label != null) {
                    if (labels[id]?.let { it.isNotEmpty() && it != label } == true) return null
                    labels[id] = label
                } else {
                    labels.putIfAbsent(id, "")
                }
                id
            }
            links.addAll(ids.zipWithNext { a, b -> listOf(a, b) })
        }
        val names = labels.mapValues { (id, label) -> label.ifBlank { id } }
        if (names.values.distinct().size != names.size) return null
        return AnswerDataset(1, "diagram", "Flow", listOf("From", "To"), links.map { pair -> pair.map(names::getValue) })
    }

    // Accept one explicit series. Mixed axes or ambiguous data should never be guessed.
    private fun series(lines: List<String>): AnswerDataset? {
        var title: String? = null
        var categories: List<String>? = null
        var yLabel: String? = null
        var kind: String? = null
        var values: List<String>? = null
        for (line in lines) {
            val key = line.substringBefore(' ')
            val body = line.substringAfter(' ', "").trim()
            when {
                key == "title" && title == null -> title = body.removeSurrounding("\"")
                key == "y-axis" && yLabel == null -> {
                    val label = Regex("""["]([^"]{1,80})["](?:\s+-?\d+(?:\.\d+)?\s*-->\s*-?\d+(?:\.\d+)?)?""").matchEntire(body) ?: return null
                    yLabel = label.groupValues[1]
                }
                key in setOf("x-axis", "bar", "line") && body.startsWith("[") && body.endsWith("]") -> {
                    val parts = body.drop(1).dropLast(1).split(',', limit = 65).map { it.trim().removeSurrounding("\"") }
                    if (parts.size !in 1..64 || parts.any { '"' in it || it.isBlank() }) return null
                    if (key == "x-axis" && categories == null) {
                        categories = parts
                    } else if (key != "x-axis" && values == null) {
                        kind = if (key == "bar") "grouped-bar" else "line"
                        values = parts
                    } else {
                        return null
                    }
                }
                else -> return null
            }
        }
        val labels = categories ?: return null
        val data = values ?: return null
        if (labels.size != data.size) return null
        return AnswerDataset(2, kind ?: return null, title ?: yLabel ?: "Chart", listOf("Category", yLabel ?: "Value"), labels.zip(data) { x, y -> listOf(x, y) })
    }
}
