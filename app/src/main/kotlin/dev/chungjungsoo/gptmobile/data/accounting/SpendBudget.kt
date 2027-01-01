package dev.chungjungsoo.gptmobile.data.accounting

import kotlinx.serialization.Serializable

@Serializable
data class ModelPrice(val model: String, val inputMicrosPerMillion: Long, val outputMicrosPerMillion: Long, val source: String, val checkedAt: Long) {
    fun cost(input: Int, output: Int): Long = cost(input.toLong(), output.toLong())

    fun cost(input: Long, output: Long): Long = dev.chungjungsoo.gptmobile.core.tokenCostMicros(input, output, inputMicrosPerMillion, outputMicrosPerMillion)
}

@Serializable
data class SpendBudgetSettings(val currency: String = "USD", val perTurnMicros: Long = 0, val perDayMicros: Long = 0, val prices: Map<String, ModelPrice> = emptyMap()) {
    val enforced get() = perTurnMicros > 0 || perDayMicros > 0
    fun validate() {
        require(currency.matches(Regex("[A-Z]{3}"))) { "Use a three-letter currency code." }
        java.util.Currency.getInstance(currency)
        require(perTurnMicros in 0..1_000_000_000_000 && perDayMicros in 0..1_000_000_000_000)
        prices.values.forEach {
            require(it.source.isNotBlank() && it.model.isNotBlank())
            it.cost(1, 1)
        }
    }
}
class SpendAllowanceReached(message: String) : IllegalStateException(message)

/**
 * Reduce only the admission limit of optional work. The DAO compares that
 * limit with the whole turn under the same transaction as the reservation.
 * The writer keeps the original allowance and is charged only when dispatched.
 */
internal data class WriterReserve(val input: Long, val output: Long) {
    init {
        require(input >= 0 && output >= 0 && input <= Long.MAX_VALUE - output)
    }

    fun helperTokens(total: Int): Int = if (total == Int.MAX_VALUE) total else (total - (input + output)).coerceAtLeast(0L).toInt()

    fun helperSpend(spend: SpendBudgetSettings, price: ModelPrice?): SpendBudgetSettings {
        if (!spend.enforced) return spend
        if (price == null || output == 0L) throw SpendAllowanceReached("The answer cost is unknown.")
        val reserve = price.cost(input, output)
        fun available(limit: Long): Long {
            if (limit == 0L) return 0L
            // Zero means unlimited in saved settings, so never subtract down to zero.
            if (reserve >= limit) throw SpendAllowanceReached("The remaining budget is reserved for the answer.")
            return limit - reserve
        }
        return spend.copy(perTurnMicros = available(spend.perTurnMicros), perDayMicros = available(spend.perDayMicros))
    }
}
