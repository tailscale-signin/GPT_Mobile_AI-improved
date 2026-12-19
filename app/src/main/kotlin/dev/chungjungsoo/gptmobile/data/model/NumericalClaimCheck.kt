package dev.chungjungsoo.gptmobile.data.model

import java.math.BigDecimal

/** Check narrowly phrased changes only when both rates share an explicit denominator. */
internal object NumericalClaimCheck {
    private val rateChange = Regex(
        """(?i)\bfrom\s+([0-9]{1,18}(?:\.[0-9]{1,12})?)\s+to\s+([0-9]{1,18}(?:\.[0-9]{1,12})?)\s+per\s+([0-9,]{1,18})\s*[,;()]?\s*(?:an?\s+)?(?:absolute\s+)?(increase|decrease|difference)\s+(?:of|by)\s+([0-9]{1,18}(?:\.[0-9]{1,12})?)\s+per\s+([0-9,]{1,18})\b"""
    )

    fun failure(answer: String): String? {
        if (answer.length > 100_000) return null
        for (match in rateChange.findAll(answer)) {
            val start = match.groupValues[1]
            val end = match.groupValues[2]
            val denominator = match.groupValues[3]
            val direction = match.groupValues[4]
            val stated = match.groupValues[5]
            val otherDenominator = match.groupValues[6]
            val firstDenominator = denominator.replace(",", "").toBigDecimalOrNull() ?: continue
            val secondDenominator = otherDenominator.replace(",", "").toBigDecimalOrNull() ?: continue
            if (firstDenominator.signum() <= 0 || firstDenominator.compareTo(secondDenominator) != 0) continue
            val delta = BigDecimal(end) - BigDecimal(start)
            val expected = when (direction.lowercase()) {
                "increase" -> delta
                "decrease" -> delta.negate()
                else -> delta.abs()
            }
            if (expected.compareTo(BigDecimal(stated)) != 0) return "INCONSISTENT_RATE_DIFFERENCE"
        }
        return null
    }
}
