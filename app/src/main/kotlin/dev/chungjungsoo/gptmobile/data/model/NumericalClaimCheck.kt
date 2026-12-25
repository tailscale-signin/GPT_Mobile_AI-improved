package dev.chungjungsoo.gptmobile.data.model

import java.math.BigDecimal
import java.math.RoundingMode

/** Recalculate fully specified comparisons at the precision stated in the answer. */
internal object NumericalClaimCheck {
    private const val DECIMAL = """[0-9]{1,18}(?:\.[0-9]{1,12})?"""
    private val percentageChange = Regex(
        """(?i)\bfrom\s+($DECIMAL)\s*%\s+to\s+($DECIMAL)\s*%\s*[,;()]?\s*(?:an?\s+)?(?:(absolute|relative)\s+)?(increase|decrease|difference)\s+(?:of|by)\s+($DECIMAL)\s*(percentage\s+points?\b|%)"""
    )
    private val proportion = Regex(
        """(?i)(?<![.\d,+-])(\d{1,12})\s+(?:out\s+)?of\s+(\d{1,12})\s*\(\s*($DECIMAL)\s*%\s*\)"""
    )
    private val equation = Regex(
        """(?m)^[ \t]*($DECIMAL)[ \t]*([+\-*/×÷])[ \t]*($DECIMAL)[ \t]*=[ \t]*(-?$DECIMAL)\.?[ \t]*$"""
    )
    private val verbatim = Regex("""(?s)```.*?(?:```|$)|~~~.*?(?:~~~|$)|`[^`\n]*`|(?m:^[ \t]*>[^\n]*)""")
    private val rateChange = Regex(
        """(?i)\bfrom\s+([0-9]{1,18}(?:\.[0-9]{1,12})?)\s+to\s+([0-9]{1,18}(?:\.[0-9]{1,12})?)\s+per\s+([0-9,]{1,18})\s*[,;()]?\s*(?:an?\s+)?(?:absolute\s+)?(increase|decrease|difference)\s+(?:of|by)\s+([0-9]{1,18}(?:\.[0-9]{1,12})?)\s+per\s+([0-9,]{1,18})\b"""
    )

    fun failure(answer: String): String? {
        if (answer.length > 100_000) return null
        val prose = verbatim.replace(answer, "\n")
        for (match in equation.findAll(prose)) {
            val (left, operation, right, stated) = match.destructured
            val a = BigDecimal(left)
            val b = BigDecimal(right)
            val result = BigDecimal(stated)
            val consistent = when (operation) {
                "+" -> (a + b).compareTo(result) == 0
                "-" -> (a - b).compareTo(result) == 0
                "*", "×" -> (a * b).compareTo(result) == 0
                else -> b.signum() != 0 &&
                    if (result.scale() == 0) {
                        a.compareTo(b * result) == 0
                    } else {
                        a.divide(b, result.scale(), RoundingMode.HALF_UP).compareTo(result) == 0
                    }
            }
            if (!consistent) return "INCONSISTENT_ARITHMETIC"
        }
        for (match in proportion.findAll(prose)) {
            val (part, whole, reported) = match.destructured
            val total = BigDecimal(whole)
            val percent = BigDecimal(reported)
            if (total.signum() == 0 || BigDecimal(part).movePointRight(2).divide(total, percent.scale(), RoundingMode.HALF_UP).compareTo(percent) != 0) {
                return "INCONSISTENT_PROPORTION"
            }
        }
        for (match in percentageChange.findAll(prose)) {
            val (start, end, qualifier, direction, stated, unit) = match.destructured
            val initial = BigDecimal(start)
            val claim = BigDecimal(stated)
            val delta = BigDecimal(end) - initial
            val change = when (direction.lowercase()) {
                "increase" -> delta
                "decrease" -> delta.negate()
                else -> delta.abs()
            }
            val expected = if (unit == "%") {
                // An unqualified "difference of X%" has multiple common denominators.
                if (direction.equals("difference", true) || qualifier.equals("absolute", true)) continue
                if (initial.signum() == 0) return "UNDEFINED_RELATIVE_CHANGE"
                change.movePointRight(2).divide(initial, claim.scale(), RoundingMode.HALF_UP)
            } else {
                change.setScale(claim.scale(), RoundingMode.HALF_UP)
            }
            if (expected.compareTo(claim) != 0) return "INCONSISTENT_PERCENTAGE_CHANGE"
        }
        for (match in rateChange.findAll(prose)) {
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
