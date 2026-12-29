package dev.chungjungsoo.gptmobile.data.accounting

import dev.chungjungsoo.gptmobile.data.network.ProviderReportedChargeEvidence
import dev.chungjungsoo.gptmobile.data.network.providerChargeDecimal
import dev.chungjungsoo.gptmobile.data.network.validationProblem
import java.math.BigDecimal
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal data class ReportedSpendSummary(val eligible: Int, val confirmed: Int, val amountUsd: String?)

/** Never combine budget estimates with response money. Duplicated identities disqualify both owners. */
internal fun reportedSpendSummary(rows: List<ModelInvocation>): ReportedSpendSummary {
    var eligible = 0
    val seen = hashSetOf<String>()
    val repeated = hashSetOf<String>()
    val totals = mutableListOf<Pair<List<String>, BigDecimal>>()
    for (row in rows) {
        if (row.provider != "OPENROUTER" || row.status == "RUNNING" || row.status == "NOT_DISPATCHED") continue
        eligible++
        val evidence = row.finalCharges() ?: continue
        val ids = evidence.receipts.flatMap { listOf("p:" + it.physicalAttemptIdHash, "g:" + it.generationIdHash) }
        ids.forEach { if (!seen.add(it)) repeated.add(it) }
        totals.add(ids to requireNotNull(evidence.completeTotal).toBigDecimal())
    }
    val unique = totals.filter { (ids, _) -> ids.none(repeated::contains) }
    val total = unique.takeIf { it.isNotEmpty() }?.sumOf { it.second }?.stripTrailingZeros()?.toPlainString()
    return ReportedSpendSummary(eligible, unique.size, total)
}

private fun ModelInvocation.finalCharges(): ProviderReportedChargeEvidence? {
    val raw = usageEvidenceJson?.takeIf { it.length <= 512 * 1024 } ?: return null
    val evidence = try {
        val root = Json.parseToJsonElement(raw) as? JsonObject ?: return null
        if (root["invocation_id"] != JsonPrimitive(id) || root["provider_reported_cost_confirmed"] != JsonPrimitive(true)) return null
        val charges = root["provider_reported_charges"] as? JsonObject ?: return null
        if (charges["currency"] != JsonPrimitive("USD") || charges["policy"] != JsonPrimitive("invocation-provider-reported-charges-v1")) return null
        Json.decodeFromJsonElement(ProviderReportedChargeEvidence.serializer(), charges)
    } catch (_: IllegalArgumentException) {
        return null
    }
    val receipts = evidence.receipts
    if (evidence.status != "COMPLETE" ||
        evidence.captureTruncated ||
        evidence.exclusions.isNotEmpty() ||
        receipts.size !in 1..64 ||
        receipts.size != evidence.expectedPhysicalRequests ||
        receipts.size != evidence.finalReportedRequests
    ) {
        return null
    }
    if (receipts.any { !it.finalObservation || it.validationProblem(it.physicalAttemptIdHash.orEmpty()) != null }) return null
    val sum = receipts.sumOf { requireNotNull(it.amount).toBigDecimal() }.stripTrailingZeros().toPlainString()
    return evidence.takeIf { sum == providerChargeDecimal(it.completeTotal) && sum == providerChargeDecimal(it.observedSubtotal) }
}
