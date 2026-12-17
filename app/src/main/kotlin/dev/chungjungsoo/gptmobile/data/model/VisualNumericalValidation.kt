package dev.chungjungsoo.gptmobile.data.model

import java.math.BigDecimal
import java.math.RoundingMode

/** Validate declared derived cells against their source rows in the same series. */
internal object VisualNumericalValidation {
    fun matches(data: AnswerDataset, calculation: VisualSpecV2.Calculation): Boolean {
        if (calculation.decimals !in 0..12 || calculation.column !in 1 until data.columns.size) return false
        val column = calculation.column
        fun value(row: Int): BigDecimal? = data.rows.getOrNull(row)?.getOrNull(column)?.let { AnswerDataset.number(it) }
        val actual = value(calculation.row) ?: return false
        val left = value(calculation.left) ?: return false
        val right = value(calculation.right) ?: return false
        val expected = when (calculation.operation) {
            "difference" -> right - left
            "relative-change" -> if (left.signum() == 0) {
                return false
            } else {
                (right - left).multiply(BigDecimal(100)).divide(left.abs(), calculation.decimals, RoundingMode.HALF_UP)
            }
            "percent-of" -> if (right.signum() <= 0) {
                return false
            } else {
                left.multiply(BigDecimal(100)).divide(right, calculation.decimals, RoundingMode.HALF_UP)
            }
            else -> return false
        }
        return actual.compareTo(expected.setScale(calculation.decimals, RoundingMode.HALF_UP)) == 0
    }
}
