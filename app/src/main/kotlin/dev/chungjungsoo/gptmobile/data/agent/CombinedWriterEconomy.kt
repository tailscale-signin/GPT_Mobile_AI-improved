package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.accounting.SpendBudgetSettings
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2

/** Cost breaks observed delivery ties; it never supplies evidence of factual answer quality. */
internal object CombinedWriterEconomy {
    private data class Delivery(val penalty: Long, val completeAnswers: Int)
    private data class Quote(val delivery: Delivery, val estimatedMicros: Long)

    fun order(
        ranked: List<PlatformV2>,
        requested: CombinedRequestedPolicy,
        spendBudget: SpendBudgetSettings,
        inputTokens: Int
    ): List<PlatformV2> = order(ranked, requested, spendBudget, inputTokens, System.currentTimeMillis()) { CombinedWriterObservations.get(CombinedWriterObservations.key(it)) }

    internal fun order(
        ranked: List<PlatformV2>,
        requested: CombinedRequestedPolicy,
        spendBudget: SpendBudgetSettings,
        inputTokens: Int,
        nowMillis: Long,
        observations: (PlatformV2) -> CombinedWriterObservations.Observation?
    ): List<PlatformV2> {
        val accepted = ranked.filter { it.enabled && it.uid in requested.participantUids }.distinctBy { it.uid }
        if (inputTokens < 0 || nowMillis < 0 || runCatching { java.util.Currency.getInstance(spendBudget.currency) }.isFailure) return accepted
        val quotes = accepted.map { profile ->
            if (profile.uid == requested.preferredOwnerUid || requested.requestedModels[profile.uid]?.let { it != profile.model } == true) return@map null
            val observation = observations(profile)?.takeIf {
                val deliveryAt = it.deliveryUpdatedAt
                it.updatedAt >= 0 &&
                    nowMillis >= it.updatedAt &&
                    nowMillis - it.updatedAt < 86_400_000L &&
                    deliveryAt != null &&
                    deliveryAt >= 0 &&
                    nowMillis >= deliveryAt &&
                    nowMillis - deliveryAt < 86_400_000L &&
                    it.completeAnswers > 0 &&
                    listOf(it.reasoningOnlyAttempts, it.malformedAttempts, it.emptyAttempts, it.queueDelays, it.incompleteAnswers).all { count -> count >= 0 }
            } ?: return@map null
            val price = spendBudget.prices[profile.uid]?.takeIf {
                it.model == profile.model &&
                    it.source.isNotBlank() &&
                    it.checkedAt >= 0 &&
                    nowMillis >= it.checkedAt &&
                    nowMillis - it.checkedAt <= 30L * 86_400_000L &&
                    it.inputMicrosPerMillion >= 0 &&
                    it.outputMicrosPerMillion >= 0
            } ?: return@map null
            val cost = runCatching {
                // This is a reservation estimate for a useful output packet, not a bill or
                // permission to alter output limits. Wire admission remains independent.
                price.cost(inputTokens, CombinedWriterPolicy.preferredOutput(requested.userPrompt, profile, requested.appendContinuations))
            }.getOrNull() ?: return@map null
            val penalty = observation.reasoningOnlyAttempts.toLong() * 4 + observation.malformedAttempts.toLong() * 5 +
                observation.emptyAttempts.toLong() * 3 + observation.queueDelays.toLong() * 5 + observation.incompleteAnswers.toLong() * 3 +
                if (observation.disableRequested == true && observation.reasoningObserved == true) 2 else 0
            Quote(Delivery(penalty, observation.completeAnswers), cost)
        }
        val result = accepted.toMutableList()
        var start = 0
        while (start < accepted.size) {
            val quote = quotes[start]
            if (quote == null) {
                start++
                continue
            }
            var end = start + 1
            // Unknown prices or observations are barriers. Never move a cheaper route
            // across a better ranked delivery class or the user's explicit primary.
            while (end < accepted.size && quotes[end]?.delivery == quote.delivery) end++
            val indices = (start until end).sortedBy { requireNotNull(quotes[it]).estimatedMicros }
            indices.forEachIndexed { offset, original -> result[start + offset] = accepted[original] }
            start = end
        }
        return result
    }
}
