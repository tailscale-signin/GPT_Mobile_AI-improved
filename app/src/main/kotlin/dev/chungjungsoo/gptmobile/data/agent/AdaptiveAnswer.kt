package dev.chungjungsoo.gptmobile.data.agent

/** Local results are restricted to an entire, unambiguous numeric expression. */
internal object AdaptiveAnswer {
    private val expression = Regex("""(?i)(?:what is |calculate )?(-?\d{1,24}(?:\.\d{1,12})?) *([+*/×÷-]) *(-?\d{1,24}(?:\.\d{1,12})?)[?=]?""")
    private val binary = Regex("""(?i)^(?:is|are|was|were|did|does|do|has|have|can|will)\b""")
    private val comparison = Regex("""(?i)\b(?:compare|versus|vs|difference between)\b""")
    private val definition = Regex("""(?i)^(?:define|what does .+ mean|what is an?)\b""")
    private val explanation = Regex("""(?i)^(?:how|why|explain)\b""")

    fun calculate(request: String): String? {
        if (request.length > 96) return null
        val (left, op, right) = expression.matchEntire(request.trim())?.destructured ?: return null
        val a = left.toBigDecimal()
        val b = right.toBigDecimal()
        val result = when (op) {
            "+" -> a.add(b)
            "-" -> a.subtract(b)
            "*", "×" -> a.multiply(b)
            else -> try {
                a.divide(b)
            } catch (_: ArithmeticException) {
                return null
            }
        }
        return result.stripTrailingZeros().toPlainString()
    }

    fun precision(request: String): String {
        val layout = dev.chungjungsoo.gptmobile.data.model.AdaptiveAnswerLayout.instruction(request)
        return precisionHint(request) + layout
    }

    private fun precisionHint(request: String): String {
        val target = when {
            request.length > 240 || request.count { it == '?' } > 1 -> return ""
            comparison.containsMatchIn(request) -> "100–250"
            definition.containsMatchIn(request) -> "30–100"
            explanation.containsMatchIn(request) -> "50–150"
            binary.containsMatchIn(request) -> "15–50"
            request.endsWith("?") -> "20–80"
            else -> return ""
        }
        return "\nAnswer first. Aim for $target words only when sufficient. Skip routine confidence headings and recaps. Preserve material caveats, citations and all explicit requirements."
    }
}
