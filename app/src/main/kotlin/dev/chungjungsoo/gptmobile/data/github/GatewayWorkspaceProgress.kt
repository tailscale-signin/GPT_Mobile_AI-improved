package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** Presentation has no authority to complete a criterion or approve an operation. */
internal data class GatewayCriterionProgress(val id: String, val status: String, val verified: Boolean, val checks: List<String>, val receipts: List<String>, val receiptCount: Int)
internal data class GatewayAcceptanceProgress(val observation: String, val total: Int, val verified: Int, val omitted: Int, val rows: List<GatewayCriterionProgress>)
internal data class GatewayTaskNode(val id: String, val status: String, val ready: Boolean, val depth: Int, val requirements: List<String>, val dependencies: List<String>, val children: List<String>)
internal data class GatewayTaskGraph(val current: Boolean, val complete: Boolean, val total: Int, val nodes: List<GatewayTaskNode>)
internal data class GatewayCiProgress(val observation: String, val verdict: String, val observedCount: Int?, val omitted: Int?, val policy: String, val checks: List<JsonObject>, val failures: List<JsonObject>, val message: String?)

internal object GatewayWorkspaceProgress {
    private val verified = setOf("BEHAVIOR_VERIFIED", "REMOTE_ACTION_VERIFIED", "DEVICE_QUALIFIED", "RELEASE_PUBLISHED")
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull
    private fun JsonObject.flag(key: String) = (get(key) as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.booleanOrNull
    private fun JsonObject.objects(key: String): List<JsonObject>? {
        val values = get(key) as? JsonArray ?: return null
        return values.filterIsInstance<JsonObject>().takeIf { it.size == values.size }
    }
    private fun JsonObject.strings(key: String): List<String>? {
        val values = get(key) as? JsonArray ?: return null
        return values.mapNotNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull }.takeIf { it.size == values.size }
    }

    fun acceptance(raw: JsonObject, head: String): GatewayAcceptanceProgress? {
        if (raw.text("schema") != "gateway.workspace-acceptance.v1" || raw.text("source_sha") != head || raw.flag("publication_authority") != false) return null
        val total = raw.number("total")?.takeIf { it in 0..256 } ?: return null
        val values = raw.objects("requirements")?.takeIf { it.size <= total } ?: return null
        val omitted = raw.number("omitted")?.takeIf { it == total - values.size } ?: return null
        if (raw.number("shown") != values.size) return null
        val observation = raw.text("observation")?.takeIf { it in setOf("RETAINED_EXACT_SOURCE", "STALE", "EVIDENCE_UNAVAILABLE", "NOT_OBSERVED") } ?: return null
        val counts = raw["counts"] as? JsonObject ?: return null
        val totals = counts.mapValues { (_, value) -> (value as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull?.takeIf { it in 0..total } ?: return null }
        if (totals.values.sum() != total) return null
        val verifiedTotal = raw.number("verified")?.takeIf { it in 0..total && it == totals.filterKeys { status -> status in verified }.values.sum() } ?: return null
        if (observation != "RETAINED_EXACT_SOURCE" && verifiedTotal != 0) return null
        val rows = values.map { row ->
            val id = row.text("id")?.takeIf { it.isNotBlank() && it.length <= 128 } ?: return null
            if (row.text("source_sha") != head) return null
            val status = row.text("status") ?: return null
            val proof = row.strings("receipt_ids")?.takeIf { it.size <= 32 } ?: return null
            val checks = row.strings("checks")?.takeIf { it.size <= 32 } ?: return null
            val count = row.number("receipt_count")?.takeIf { it >= proof.size } ?: return null
            val positive = observation == "RETAINED_EXACT_SOURCE" && status in verified && proof.isNotEmpty()
            if (row.flag("verified") != positive) return null
            GatewayCriterionProgress(id, status, positive, checks, proof, count)
        }
        val shownVerified = rows.count { it.verified }
        if (rows.map { it.id }.distinct().size != rows.size || raw.number("shown_verified") != shownVerified || shownVerified > verifiedTotal || verifiedTotal > shownVerified + omitted) return null
        if (rows.groupingBy { it.status }.eachCount().any { (status, count) -> count > (totals[status] ?: 0) }) return null
        return GatewayAcceptanceProgress(observation, total, verifiedTotal, omitted, rows)
    }

    fun graph(raw: JsonObject, head: String): GatewayTaskGraph? {
        val values = raw.objects("items")?.takeIf { it.size <= 80 } ?: return null
        val total = raw.number("total")?.takeIf { it in values.size..80 } ?: return null
        val current = raw.text("state") == "CURRENT" && raw.text("head_sha") == head
        val identities = values.map { it.text("id")?.takeIf { id -> id.matches(Regex("[A-Za-z0-9_-]{1,128}")) } ?: return null }
        if (identities.distinct().size != identities.size) return null
        val byId = identities.zip(values).toMap()
        val dependencies = byId.mapValues { (_, row) -> row.strings("depends_on")?.takeIf { it.size <= 79 && it.distinct().size == it.size } ?: return null }
        val depths = mutableMapOf<String, Int>()
        val pending = identities.toMutableSet()
        while (pending.isNotEmpty()) {
            val ready = pending.filter { id -> dependencies.getValue(id).none { it in pending } }
            if (ready.isEmpty()) return null
            ready.forEach { id -> depths[id] = dependencies.getValue(id).mapNotNull(depths::get).maxOrNull()?.plus(1) ?: 0 }
            pending.removeAll(ready.toSet())
        }
        val complete = total == values.size && (raw.number("omitted_items") ?: 0) == 0 && dependencies.values.flatten().all { it in byId }
        val nodes = identities.map { id ->
            val row = byId.getValue(id)
            val required = row.strings("requirement_ids")?.takeIf { it.size in 1..32 } ?: return null
            val parents = dependencies.getValue(id)
            val observed = parents.all { byId[it]?.text("state") == "EVIDENCE_OBSERVED" }
            GatewayTaskNode(
                id,
                if (current) row.text("state") ?: "UNKNOWN" else "STALE",
                current && row.flag("ready") == true && row.text("state") == "PENDING" && observed,
                depths.getValue(id),
                required,
                parents,
                identities.filter { id in dependencies.getValue(it) }
            )
        }
        return GatewayTaskGraph(current, complete, total, nodes)
    }

    fun ci(raw: JsonObject, head: String): GatewayCiProgress? {
        if (raw.text("schema") != "gateway.workspace-ci.v1" || raw.text("source_sha") != head || raw.flag("publication_authority") != false) return null
        val observation = raw.text("observation")?.takeIf { it in setOf("RETAINED_EXACT_SOURCE", "STALE", "NOT_OBSERVED") } ?: return null
        val checks = raw.objects("checks")?.takeIf { it.size <= 128 } ?: return null
        val failures = raw.objects("failures")?.takeIf { it.size <= 5 && it.all { row -> row.text("source_sha") == head } } ?: return null
        val inventory = raw["inventory"] as? JsonObject
        val observed = raw.number("observed_count")?.takeIf { it >= checks.size }
        val omitted = raw.number("omitted_checks")?.takeIf { observed != null && it == observed - checks.size }
        val policy = raw.text("required_policy") ?: "UNOBSERVED"
        val complete = inventory?.text("status") == "COMPLETE" &&
            inventory.text("head_sha") == head &&
            observed != null &&
            observed > 0 &&
            inventory.number("expected_count") == observed &&
            inventory.number("observed_count") == observed
        val verdict = raw.text("verdict")?.takeIf { it in setOf("PASSED", "FAILED", "PENDING", "BLOCKED", "UNKNOWN") } ?: "UNKNOWN"
        val previewPassed = checks.isNotEmpty() && checks.all { it.text("status") == "SUCCESS" }
        val displayed = if (observation != "RETAINED_EXACT_SOURCE" || verdict == "PASSED" && (!complete || !previewPassed || policy !in setOf("SATISFIED", "NO_REQUIRED_CHECKS"))) "UNKNOWN" else verdict
        return GatewayCiProgress(observation, displayed, observed, omitted, policy, checks, failures, raw.text("message"))
    }
}
