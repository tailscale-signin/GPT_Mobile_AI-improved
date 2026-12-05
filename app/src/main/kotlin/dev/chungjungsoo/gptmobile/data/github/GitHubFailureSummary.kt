package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Deterministic task observations survive claim extraction and replay compaction. */
internal object GitHubFailureSummary {
    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.content?.takeUnless { it == "null" || it.isBlank() }

    private val endpointClasses = setOf(
        "BRANCH_PROTECTION", "RULES", "ACTIONS", "RELEASES", "PULL_REQUESTS",
        "ISSUES", "GIT_REFS", "COMMITS", "CONTENTS", "BRANCHES", "REPOSITORY", "OTHER"
    )

    /** Only receipt-backed transport facts; a previous HTTP response is not a response to an unanswered call. */
    private fun transportEvidence(receipts: List<JsonObject>): String {
        val facts = linkedSetOf<String>()
        for (receipt in receipts) {
            if (receipt["trusted"] != JsonPrimitive(true)) {
                if (receipt["dispatched"] == JsonPrimitive(false)) facts.add("Not dispatched")
                continue
            }
            val execution = receipt["execution"] as? JsonObject
            if (execution == null) {
                if (receipt["dispatched"] == JsonPrimitive(false)) facts.add("Not dispatched")
                continue
            }
            val failed = (execution["failed_requests"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            val unanswered = (execution["unanswered_requests"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            for (request in failed) {
                val status = (request["http_status"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 400..599 } ?: continue
                val route = request.text("endpoint_class")?.takeIf { it in endpointClasses }
                facts.add(if (route == null) "HTTP $status" else "HTTP $status ($route)")
            }
            for (request in unanswered) {
                val route = request.text("endpoint_class")?.takeIf { it in endpointClasses }
                val state = when (request.text("state")) {
                    "UNKNOWN_OUTCOME" -> "Write outcome unknown"
                    "NO_RESPONSE_OBSERVED" -> "No HTTP response"
                    else -> continue
                }
                facts.add(if (route == null) state else "$state ($route)")
            }
            val pending = (execution["unobserved_read_requests"] as? JsonPrimitive)?.intOrNull ?: 0
            if (pending > 0 && unanswered.isEmpty()) facts.add("No HTTP response")
            if (failed.isEmpty() && unanswered.isEmpty() && pending <= 0) {
                (execution["http_status"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 400..599 }?.let { facts.add("HTTP $it") }
                if (receipt["dispatched"] == JsonPrimitive(false)) facts.add("Not dispatched")
            }
        }
        return facts.take(8).joinToString("; ").ifBlank { "Transport not established" } +
            if (facts.size > 8) "; additional observations retained" else ""
    }

    fun render(receipts: Map<String, JsonObject>): String {
        val failures = receipts.entries.filter { (_, receipt) ->
            receipt["success"] == JsonPrimitive(false) &&
                (receipt["trusted"] == JsonPrimitive(true) || receipt["dispatched"] == JsonPrimitive(false))
        }.distinctBy { (key, receipt) ->
            receipt.text("call_id")?.let { "call:$it" } ?: receipt.text("receipt_id")?.let { "receipt:$it" } ?: "entry:$key"
        }.groupBy { (_, receipt) -> receipt.text("error_code") ?: "UNCLASSIFIED" }
        if (failures.isEmpty()) return ""
        return buildString {
            append("\n\n## Recorded operation failures\n\nThese are observed failures during this task; they do not establish the cause of an earlier interruption. Recovery actions below are recommendations.\n\n| Failure | Observations | Transport evidence | Recommended action |\n| --- | ---: | --- | --- |\n")
            failures.toSortedMap().forEach { (code, observations) ->
                val action = when (code) {
                    "GRAPH_SOURCE_SHARING_REQUIRED" -> {
                        val preflight = observations.count { (_, receipt) -> receipt["dispatched"] == JsonPrimitive(false) }
                        val stage = if (preflight > 0) {
                            "Repository inspection precheck: $preflight rejected graph operation(s) were not dispatched; no graph source was read by those operations. "
                        } else {
                            "Repository graph sharing authorization is required. "
                        }
                        stage + "This is a configuration blocker, not evidence of a repository or CI defect. Preserve the selected destination and its privacy restrictions. Continue separately authorized GitHub metadata, source, PR and CI reads where permitted; graph-only analysis remains unverified. Enable sharing only through the explicit configuration recovery action."
                    }
                    in dev.chungjungsoo.gptmobile.data.agent.ToolFailureMetadata.authorityInvalidationCodes -> GitHubVerificationRecovery.advice(observations.map { it.value })
                    "SAVED_VIEW_UNAVAILABLE" -> "Reopen the immutable source using its retained source-recovery call."
                    "SAVED_VIEW_WRONG_OPERATION", "SAVED_VIEW_CURSOR_ALTERED" -> "Use the exact issued correction call and originating tool."
                    "INVALID_ARGUMENTS" -> "Discover exact paths and validate executable arguments; omit recovery envelopes."
                    "DUPLICATE_ACTION" -> "Inspect the pending approval or saved mutation receipt. Reconcile unknown outcomes; do not repeat the write or change its message to bypass deduplication."
                    "WORKING_BRANCH_REQUIRED" -> "Select an authorized working branch, resolve its head and restage against its observed content."
                    "GITHUB_NOT_FOUND_OR_HIDDEN", "GITHUB_NOT_FOUND_OR_INACCESSIBLE" -> if (observations.all { it.value.text("tool")?.githubOperationFamily() == "github_release" }) {
                        "Check the release inventory for this repository and use its recorded release ID. A tag alone does not establish that a release is accessible."
                    } else {
                        "Check the resource identifier and account access against the recorded request before retrying."
                    }
                    in GitHubFailurePolicy.codes, "REPOSITORY_GRAPH_UNAVAILABLE", "GATEWAY_CAPABILITY_UNAVAILABLE", "GITHUB_REF_UNAVAILABLE", "GITHUB_CIRCUIT_OPEN", "CIRCUIT_BREAKER_OPEN", "RECONCILIATION_REQUIRED", "UNKNOWN_OUTCOME" -> GitHubFailurePolicy.recoveryHint(code)
                    "GITHUB_TRANSIENT_NETWORK" -> "Check DNS and connectivity on the selected execution host. After connectivity returns, resume the same authorized read from its checkpoint; reconcile an unknown write before retrying it."
                    "BUDGET_EXHAUSTED" -> "Resume unfinished work with a fresh bounded allowance; preserve completed receipts."
                    in dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope.unknownOutcomeCodes -> "Reconcile the exact saved remote operation before another mutation. A lost response is not permission to repeat the write."
                    else -> "Inspect the retained error receipt and correct its cause before retrying."
                }
                append("| ").append(code.replace(Regex("[^A-Za-z0-9_]"), "").take(80)).append(" | ").append(observations.size).append(" | ").append(transportEvidence(observations.map { it.value })).append(" | ").append(action).append(" |\n")
            }
        }
    }
}
