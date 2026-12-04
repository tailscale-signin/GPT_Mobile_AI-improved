package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Counts retained operations per accepted binding. A partial capture cannot establish absence. */
internal object GitHubInteractionMeasurement {
    private fun JsonObject?.text(field: String) = (this?.get(field) as? JsonPrimitive)?.contentOrNull
    private fun JsonObject?.time(field: String) = (this?.get(field) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
    private val receiptId = Regex("ev_[a-f0-9]{24}")

    fun description(tasks: List<GitHubWorkMeasurement>): String? {
        val measured = tasks.mapNotNull { task -> task.interaction?.let { task to it } }
        if (measured.isEmpty()) return null
        val expired = measured.count { (_, row) -> row["accepted_window_expired"] == JsonPrimitive(true) }
        val eligible = measured.filter { (_, row) -> row["eligibility"] == JsonPrimitive("ACCEPTED_TASK") }
        val complete = eligible.filter { (_, row) -> row["retention"] == JsonPrimitive("COMPLETE") }
        val calls = complete.sumOf { (_, row) -> row.time("dispatched_calls") ?: 0L }
        val duplicates = complete.sumOf { (_, row) -> row.time("duplicate_reads") ?: 0L }
        val reads = complete.sumOf { (_, row) -> row.time("normalized_reads") ?: 0L }
        val first = complete.mapNotNull { (_, row) -> row.time("time_to_first_observed_verification_ms") }.sorted()
        val incidents = tasks.mapNotNull { it.terminalIncidentAvailable }
        return buildString {
            append("Verified delivery on ${eligible.count { (task, _) -> task.completed }} of ${eligible.size} eligible measured tasks. $expired expired windows.")
            if (measured.size < tasks.size) append(" ${tasks.size - measured.size} tasks have no interaction measurement.")
            if (reads > 0) append(" $duplicates repeated reads across $reads normalized read calls.")
            if (calls > 0) {
                val criteria = complete.sumOf { (_, row) -> (row["verified_criterion_ids"] as? JsonArray)?.size ?: 0 }
                append(" ${String.format(java.util.Locale.ROOT, "%.1f", 10.0 * criteria / calls)} distinct criteria first verified per ten calls across ${complete.size} tasks with complete receipts.")
            }
            if (first.isNotEmpty()) {
                val middle = first.size / 2
                val median = if (first.size % 2 == 1) first[middle] else first[middle - 1] + (first[middle] - first[middle - 1]) / 2
                append(" Median time to first observed verification was ${median / 1000}s across ${first.size} tasks.")
            }
            if (incidents.isNotEmpty()) append(" ${incidents.count { it }} of ${incidents.size} latest terminal failures have a usable causal record.")
        }
    }

    fun project(verdict: JsonObject, receipts: Map<String, JsonObject>, contract: JsonObject?, previous: JsonObject?, now: Long): JsonObject {
        val measured = GitHubWorkMeasurement.from(verdict)
        val binding = contract.text("binding")
        val own = receipts.values.filter { binding != null && it.text("binding") == binding && it["trusted"] == JsonPrimitive(true) }
        val calls = own.filter { it["dispatched"] == JsonPrimitive(true) && it["shared_result"] != JsonPrimitive(true) }.distinctBy { it.text("call_id") ?: it.text("receipt_id") }
        val reads = calls.mapNotNull { row ->
            val args = row["arguments"] as? JsonObject ?: return@mapNotNull null
            val name = row.text("tool") ?: return@mapNotNull null
            if (!GitHubAuthorizationBoundary.isReplayableRead(name, args)) return@mapNotNull null
            val key = row.text("action_identity_sha256") ?: GitHubActionIdentity.digest(row) ?: return@mapNotNull null
            key to row.text("source_head_sha")
        }
        val prior = previous?.takeIf { binding != null && it.text("binding") == binding }
        val priorIds = (prior?.get("verified_criterion_ids") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet()
        val ledger = verdict["acceptance_ledger"] as? JsonObject
        val ids = (ledger?.get("requirements") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().filter { row ->
            row["required"] == JsonPrimitive(true) &&
                row.text("state") == "PASS" &&
                (row["receipt_ids"] as? JsonArray).orEmpty().any { id ->
                    val value = (id as? JsonPrimitive)?.contentOrNull
                    value != null && receiptId.matches(value) && receipts[value]?.get("trusted") == JsonPrimitive(true)
                }
        }.mapNotNull { it.text("id") }.toSet()
        val ever = priorIds + ids
        val firstObserved = prior.time("first_verified_at_ms") ?: now.takeIf { ids.isNotEmpty() }
        val started = contract.time("accepted_at_ms")
        val expired = (verdict["stop_reason"] as? JsonObject).text("code") == "ACCEPTED_TASK_DEADLINE_REACHED"
        return buildJsonObject {
            put("schema", "github.interaction-measurement.v1")
            binding?.let { put("binding", it) }
            put("task_completed", measured.completed)
            put("accepted_window_expired", expired)
            put("eligibility", if (expired) "EXPIRED_WINDOW" else "ACCEPTED_TASK")
            put("retention", if (verdict["evidence_retention_complete"] == JsonPrimitive(true)) "COMPLETE" else "PARTIAL_OR_UNKNOWN")
            put("dispatched_calls", calls.size)
            put("normalized_reads", reads.size)
            put("duplicate_reads", reads.size - reads.distinct().size)
            put("verified_criterion_ids", JsonArray(ever.sorted().map(::JsonPrimitive)))
            put("verified_criteria_current", ids.size)
            if (calls.isNotEmpty()) put("distinct_criteria_verified_per_ten_calls", ever.size * 10.0 / calls.size)
            firstObserved?.let { first ->
                put("first_verified_at_ms", first)
                if (started != null && first >= started) put("time_to_first_observed_verification_ms", first - started)
            }
        }
    }
}
