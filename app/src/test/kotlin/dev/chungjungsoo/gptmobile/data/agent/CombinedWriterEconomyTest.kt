package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.accounting.ModelPrice
import dev.chungjungsoo.gptmobile.data.accounting.SpendBudgetSettings
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import org.junit.Assert.assertEquals
import org.junit.Test

class CombinedWriterEconomyTest {
    private val now = 3_000_000_000L
    private val expensive = PlatformV2(uid = "a", name = "A", compatibleType = ClientType.CUSTOM, apiUrl = "https://a.example/v1", model = "m", maxTokens = 16384)
    private val cheap = expensive.copy(uid = "b", name = "B", apiUrl = "https://b.example/v1")
    private val ranked = listOf(expensive, cheap)
    private val requested = CombinedRequestedPolicy(participantUids = listOf("a", "b"), requestedModels = mapOf("a" to "m", "b" to "m"), userPrompt = "Explain the result in 200 words")
    private val observed = CombinedWriterObservations.Observation("OBSERVED_NO_REASONING", 0, now - 1, completeAnswers = 3, deliveryUpdatedAt = now - 1)
    private val prices = SpendBudgetSettings(prices = mapOf("a" to ModelPrice("m", 3_000_000, 5_000_000, "Configured official rate", now), "b" to ModelPrice("m", 1_000_000, 2_000_000, "Configured official rate", now)))

    @Test fun equalObservedDeliveryMayUseTheLowerCurrentEstimatedCost() {
        assertEquals(listOf(cheap, expensive), CombinedWriterEconomy.order(ranked, requested, prices, 1000, now) { observed })
        assertEquals(ranked, CombinedWriterEconomy.order(ranked, requested.copy(preferredOwnerUid = "a"), prices, 1000, now) { observed })
    }

    @Test fun costCannotCrossDifferentDeliveryEvidenceOrAnUnknownPrice() {
        assertEquals(ranked, CombinedWriterEconomy.order(ranked, requested, prices, 1000, now) { if (it.uid == "a") observed else observed.copy(incompleteAnswers = 1) })
        assertEquals(ranked, CombinedWriterEconomy.order(ranked, requested, prices, 1000, now) { if (it.uid == "a") observed else observed.copy(completeAnswers = 1) })
        assertEquals(ranked, CombinedWriterEconomy.order(ranked, requested, prices.copy(prices = prices.prices - "a"), 1000, now) { observed })
        assertEquals(ranked, CombinedWriterEconomy.order(ranked, requested, prices, 1000, now) { if (it.uid == "a") null else observed })
    }

    @Test fun missingStaleFutureAndUnsuccessfulEvidenceNeverMeansPoorOrFree() {
        for (observation in listOf(observed.copy(completeAnswers = 0), observed.copy(updatedAt = now - 86_400_000L), observed.copy(updatedAt = now + 1), observed.copy(emptyAttempts = -1), observed.copy(deliveryUpdatedAt = null), observed.copy(updatedAt = now, deliveryUpdatedAt = now - 86_400_000L), observed.copy(deliveryUpdatedAt = now + 1))) {
            assertEquals(ranked, CombinedWriterEconomy.order(ranked, requested, prices, 1000, now) { if (it.uid == "a") observation else observed })
        }
        val valid = prices.prices.getValue("b")
        for (price in listOf(valid.copy(checkedAt = now - 30L * 86_400_000L - 1), valid.copy(checkedAt = now + 1), valid.copy(model = "other"), valid.copy(source = ""), valid.copy(inputMicrosPerMillion = -1))) {
            assertEquals(ranked, CombinedWriterEconomy.order(ranked, requested, prices.copy(prices = prices.prices + ("b" to price)), 1000, now) { observed })
        }
    }

    @Test fun inputAndUsefulOutputAreBothPricedWithoutChangingTheProfilesOrLimits() {
        val reversedInput = prices.copy(prices = prices.prices + ("b" to prices.prices.getValue("b").copy(inputMicrosPerMillion = 100_000_000)))
        assertEquals(ranked, CombinedWriterEconomy.order(ranked, requested, reversedInput, 1000, now) { observed })
        assertEquals(listOf(cheap, expensive), CombinedWriterEconomy.order(ranked, requested, reversedInput, 0, now) { observed })
        assertEquals(16384, expensive.maxTokens)
        assertEquals(listOf(expensive), CombinedWriterEconomy.order(ranked + expensive.copy(uid = "outside"), requested.copy(participantUids = listOf("a")), prices, 1000, now) { observed })
        assertEquals(listOf(expensive), CombinedWriterEconomy.order(listOf(expensive, cheap.copy(enabled = false)), requested, prices, 1000, now) { observed })
    }

    @Test fun tiesAndInvalidEstimatesPreserveTheExistingOrder() {
        val tied = prices.copy(prices = prices.prices + ("b" to prices.prices.getValue("a")))
        assertEquals(ranked, CombinedWriterEconomy.order(ranked, requested, tied, 1000, now) { observed })
        assertEquals(ranked, CombinedWriterEconomy.order(ranked, requested, prices, -1, now) { observed })
        assertEquals(ranked, CombinedWriterEconomy.order(ranked, requested, prices.copy(currency = "invalid"), 1000, now) { observed })
    }
}
