package dev.chungjungsoo.gptmobile.data.accounting

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.network.ProviderReportedCharge
import dev.chungjungsoo.gptmobile.data.network.ProviderReportedChargeEvidence
import dev.chungjungsoo.gptmobile.data.network.ProviderReportedChargeLedger
import dev.chungjungsoo.gptmobile.data.network.providerObservationHash
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

class ReportedSpendSummaryTest {
    private val json = Json { encodeDefaults = true }

    private fun invocation(id: String, amount: String, physical: String = id, generation: String = id): ModelInvocation {
        val ledger = ProviderReportedChargeLedger()
        ledger.accept(ProviderReportedCharge(amount, providerObservationHash(physical), providerObservationHash(generation), "Provider A", "vendor/model", true), true)
        val evidence = ledger.evidence(listOf(physical))
        val retained = buildJsonObject {
            put("invocation_id", id)
            put("provider_reported_cost_confirmed", evidence.completeTotal != null)
            put("provider_reported_charges", json.encodeToJsonElement(ProviderReportedChargeEvidence.serializer(), evidence))
        }
        return ModelInvocation(id, "run", "turn", "OPENROUTER", "~vendor/latest", "primary", 20, 10, status = "COMPLETED", costMicros = 9000, usageEvidenceJson = retained.toString())
    }

    @Test fun partialAndZeroAreDifferentFromAnEstimateInEveryEffort() {
        IntelligenceEffort.entries.forEach { effort ->
            val paid = invocation("paid-${effort.name}", "0.000000012")
            val zero = invocation("zero-${effort.name}", "0")
            val missing = paid.copy(id = "missing", usageEvidenceJson = null, status = "FAILED")
            val ignored = listOf(paid.copy(status = "RUNNING"), paid.copy(status = "NOT_DISPATCHED"), paid.copy(provider = "LLAMA"))
            assertEquals(ReportedSpendSummary(3, 2, "0.000000012"), reportedSpendSummary(listOf(paid, zero, missing) + ignored))
            assertEquals(ReportedSpendSummary(1, 1, "0"), reportedSpendSummary(listOf(zero)))
            assertEquals(ReportedSpendSummary(1, 0, null), reportedSpendSummary(listOf(missing)))
        }
    }

    @Test fun rejectCrossInvocationReplaysMismatchedTotalsAndMalformedReceipts() {
        val first = invocation("first", "0.1")
        val replay = invocation("second", "0.1", generation = "first")
        val duplicatedAttempt = invocation("third", "0.1", physical = "first")
        val wrongTotal = first.copy(usageEvidenceJson = first.usageEvidenceJson!!.replace("\"completeTotal\":\"0.1\"", "\"completeTotal\":\"2\""))
        assertEquals(ReportedSpendSummary(3, 0, null), reportedSpendSummary(listOf(first, replay, duplicatedAttempt)))
        assertEquals(ReportedSpendSummary(3, 0, null), reportedSpendSummary(listOf(wrongTotal, first.copy(id = "foreign"), first.copy(usageEvidenceJson = "{"))))
    }
}
