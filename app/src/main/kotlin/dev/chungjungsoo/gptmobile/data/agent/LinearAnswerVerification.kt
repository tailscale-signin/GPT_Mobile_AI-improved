package dev.chungjungsoo.gptmobile.data.agent

import java.math.BigDecimal
import java.math.BigInteger

/** Compare a requested linear expression to the unique solution, without rounding or reading fixture answers. */
internal object LinearAnswerVerification {
    data class ExactProjection(val numerator: BigInteger, val denominator: BigInteger)

    private val problem = Regex(
        """(?i:solve)\s+([^=.;]+)=([^=.;]+?)(?:\s+(?i:and)\s+|\s*;\s*)([^=.;]+)=([^=.;]+)[.;]\s*(?i:give|find|compute|calculate|evaluate)\s+([^=.;]+)"""
    )
    private val term = Regex("""\s*([+-]?)\s*(?:([0-9]{1,12})(?:\s*\*\s*([a-zA-Z])|([a-zA-Z]))?|([a-zA-Z]))\s*""")

    private data class LinearForm(val coefficients: Map<Char, BigInteger>, val offset: BigInteger) {
        fun coefficient(variable: Char) = coefficients.getOrDefault(variable, BigInteger.ZERO)
    }

    private fun form(raw: String): LinearForm? {
        if (raw.length !in 1..128) return null
        val coefficients = mutableMapOf<Char, BigInteger>()
        var offset = BigInteger.ZERO
        val input = raw.trim()
        var index = 0
        while (index < input.length) {
            val token = term.matchAt(input, index) ?: return null
            val parts = token.groupValues
            if (index > 0 && parts[1].isEmpty()) return null
            val amount = parts[2].ifEmpty { "1" }.toBigInteger().let { if (parts[1] == "-") -it else it }
            val variable = (parts[3] + parts[4] + parts[5]).singleOrNull()
            if (variable == null) offset += amount else coefficients[variable] = coefficients.getOrDefault(variable, BigInteger.ZERO) + amount
            index = token.range.last + 1
        }
        return LinearForm(coefficients, offset)
    }

    fun matches(request: String, answer: BigDecimal): Boolean? {
        val projection = project(request) ?: return null
        return (answer * projection.denominator.toBigDecimal()).compareTo(projection.numerator.toBigDecimal()) == 0
    }

    /** Expose the same exact derivation for a premise-bound caller; no rounded division. */
    fun project(request: String): ExactProjection? {
        if (request.length > 512) return null
        val parts = problem.matchEntire(request.trim())?.groupValues ?: return null
        val (left, right, otherLeft, otherRight, goal) = parts.drop(1).map { form(it) ?: return null }
        val variables = left.coefficients.keys + right.coefficients.keys + otherLeft.coefficients.keys + otherRight.coefficients.keys
        if (variables.size != 2 || !variables.containsAll(goal.coefficients.keys) || goal.coefficients.isEmpty()) return null
        val (x, y) = variables.toList()
        val a = left.coefficient(x) - right.coefficient(x)
        val b = left.coefficient(y) - right.coefficient(y)
        val c = right.offset - left.offset
        val d = otherLeft.coefficient(x) - otherRight.coefficient(x)
        val e = otherLeft.coefficient(y) - otherRight.coefficient(y)
        val f = otherRight.offset - otherLeft.offset
        val determinant = a * e - b * d
        if (determinant.signum() == 0) return null
        val projected = goal.coefficient(x) * (c * e - b * f) + goal.coefficient(y) * (a * f - c * d) + goal.offset * determinant
        return ExactProjection(projected, determinant)
    }
}
