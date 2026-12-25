package dev.chungjungsoo.gptmobile.data.agent

import java.math.BigDecimal

/** Check explicit, standalone answer-format instructions. Ambiguous prose has no numeric contract. */
internal object RequestedNumericAnswer {
    private val instruction = Regex(
        """(?i)(?:^|[?.!\n]\s*)(?:(?:answer|reply|respond|return|output)(?: with)? (?:only (?:with )?(?:the |a |an )?(number|integer|reduced fraction)|(?:the |a |an )?(number|integer|reduced fraction) only)|(?:responda|responde) (?:apenas|solo) (?:com |con )?(?:o |el )?número|réponds (?:uniquement|seulement) (?:avec |par )?(?:le |un )?nombre)[.!]?\s*$"""
    )
    private val wholeNumber = Regex("""(?i)(?:^|[?.!\n]\s*)(?:return|give|answer with|reply with) (?:a |the )?whole number in digits(?:,? without (?:a |any )?units? or other text)?[.!]?\s*$""")
    private val decimal = Regex("""[+-]?[0-9]{1,64}(?:[.,][0-9]{1,32})?""")
    private val quantityInstruction = Regex(
        """(?i)(?:^|[?.!\n]\s*)(?:return|reply with|answer with) (?:only )?(?:the |a )?(?:number|value) (with|optionally with) (?:the )?unit (kg|g|km|m|cm|mm|s|ms|minutes?|hours?|°C|°F|%)\.?\s*$"""
    )
    private val integer = Regex("""[+-]?[0-9]{1,64}""")
    private val fraction = Regex("""([+-]?[0-9]{1,32})/([1-9][0-9]{0,31})""")
    private val expression = Regex("""(?i)\s*(?:(?:what is|calculate|compute)\s+)?([+-]?[0-9]{1,18}(?:[.,][0-9]{1,12})?)\s*([+*×−-])\s*([+-]?[0-9]{1,18}(?:[.,][0-9]{1,12})?)\s*""")

    fun formatRequested(request: String): Boolean = request.length <= 4096 &&
        (instruction.containsMatchIn(request) || wholeNumber.containsMatchIn(request) || quantityInstruction.containsMatchIn(request))

    fun failure(request: String, answer: String): String? {
        if (request.length > 4096) return null
        val quantity = quantityInstruction.find(request)
        if (quantity != null) {
            val value = answer.trim()
            val unit = quantity.groupValues[2]
            val magnitude = value.removeSuffix(unit).trimEnd()
            if (magnitude != value && decimal.matches(magnitude)) return null
            if (quantity.groupValues[1].equals("optionally with", true) && decimal.matches(value)) return null
            return "EXPECTED_NUMBER_WITH_REQUESTED_UNIT"
        }
        val whole = wholeNumber.find(request)
        val rule = whole ?: instruction.find(request) ?: return null
        val kind = if (whole != null) "integer" else rule.groupValues.drop(1).firstOrNull { it.isNotEmpty() }.orEmpty()
        val value = answer.trim()
        if (kind.equals("reduced fraction", true)) {
            val parts = fraction.matchEntire(value) ?: return "EXPECTED_REDUCED_FRACTION"
            return "EXPECTED_REDUCED_FRACTION".takeUnless { parts.groupValues[1].toBigInteger().gcd(parts.groupValues[2].toBigInteger()) == java.math.BigInteger.ONE }
        }
        if (!(if (kind.equals("integer", true)) integer else decimal).matches(value)) return "EXPECTED_NUMBER_WITHOUT_UNITS"
        val problem = request.substring(0, rule.range.first)
        fun number(raw: String) = BigDecimal(raw.replace(',', '.'))
        LinearAnswerVerification.matches(problem, number(value))?.let { matches ->
            return "INCORRECT_ARITHMETIC_VALUE".takeUnless { matches }
        }
        val arithmetic = expression.matchEntire(problem) ?: return null
        val left = number(arithmetic.groupValues[1])
        val right = number(arithmetic.groupValues[3])
        val expected = when (arithmetic.groupValues[2]) {
            "+" -> left + right
            "-", "−" -> left - right
            else -> left * right
        }
        return "INCORRECT_ARITHMETIC_VALUE".takeUnless { expected.compareTo(number(value)) == 0 }
    }
}
