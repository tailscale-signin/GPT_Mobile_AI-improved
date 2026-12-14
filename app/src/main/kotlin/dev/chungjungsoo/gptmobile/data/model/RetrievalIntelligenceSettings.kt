package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.Serializable

@Serializable
enum class RetrievalProfileMode { GATEWAY, ACTIVE_CHAT, DEVICE_LOCAL, SAVED_PROFILE }

/** A missing saved identity stays selected until the user chooses a replacement. */
@Serializable
data class RetrievalProfileSelection(
    val mode: RetrievalProfileMode = RetrievalProfileMode.GATEWAY,
    val profileUid: String? = null
)

@Serializable
enum class RetrievalStrategy { FAST, ADAPTIVE, DEEP }

/** Plugin preferences narrow the caller's authority; they never grant tool or cloud access. */
@Serializable
data class RetrievalIntelligenceSettings(
    val enabled: Boolean = true,
    val defaultProfile: RetrievalProfileSelection = RetrievalProfileSelection(),
    val fallbackProfile: RetrievalProfileSelection? = null,
    val strategy: RetrievalStrategy = RetrievalStrategy.ADAPTIVE,
    val acquisitionWorkers: Int = 8,
    val inferenceSlots: Int = 2,
    val maxPages: Int = 100,
    val cloudBudgetMicros: Long = 500_000L,
    val caching: Boolean = true,
    val verification: Boolean = true
) {
    fun normalized() = copy(
        acquisitionWorkers = acquisitionWorkers.coerceIn(1, 32),
        inferenceSlots = inferenceSlots.coerceIn(1, 8),
        maxPages = maxPages.coerceIn(1, 200),
        cloudBudgetMicros = cloudBudgetMicros.coerceIn(0, MAX_CLOUD_BUDGET_MICROS)
    )

    fun cloudBudgetUsd(): String {
        val micros = cloudBudgetMicros.coerceIn(0, MAX_CLOUD_BUDGET_MICROS)
        val fraction = (micros % 1_000_000L).toString().padStart(6, '0').trimEnd('0').padEnd(2, '0')
        return "${micros / 1_000_000L}.$fraction"
    }

    companion object {
        const val MAX_CLOUD_BUDGET_MICROS = 100_000_000L
        private val dollars = Regex("(?:[0-9]+(?:\\.[0-9]{0,6})?|\\.[0-9]{1,6})")

        /** Decimal money is parsed exactly; invalid or excessive input never becomes a default budget. */
        fun parseCloudBudgetUsd(value: String): Long? {
            val text = value.trim()
            if (text.length !in 1..20 || !dollars.matches(text)) return null
            val whole = text.substringBefore('.').ifEmpty { "0" }.toLongOrNull() ?: return null
            if (whole > MAX_CLOUD_BUDGET_MICROS / 1_000_000L) return null
            val fraction = text.substringAfter('.', "").padEnd(6, '0').toLongOrNull() ?: return null
            return (whole * 1_000_000L + fraction).takeIf { it <= MAX_CLOUD_BUDGET_MICROS }
        }
    }
}
