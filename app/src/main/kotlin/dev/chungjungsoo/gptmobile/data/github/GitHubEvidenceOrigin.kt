package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** Transport provenance is independent of response validation and task acceptance. */
internal object GitHubEvidenceOrigin {
    fun classify(dispatched: Boolean, shared: Boolean, execution: JsonObject?): String {
        fun count(key: String) = (execution?.get(key) as? JsonPrimitive)?.longOrNull ?: 0L
        return when {
            shared -> "CACHED"
            count("read_requests") > 0 || count("mutation_requests") > 0 -> "LIVE"
            count("cached_read_observations") > 0 -> "CACHED"
            execution?.get("phase") == JsonPrimitive("LOCAL_OR_REPLAYED") -> "LOCAL"
            dispatched -> "LIVE"
            else -> "NOT_TESTED"
        }
    }

    /** Requiring reconciliation on an undispatched duplicate is a fence on an earlier
     * effect. Do not count the precheck itself as a new unknown mutation. */
    fun unsettled(receipt: JsonObject, source: JsonObject?): Boolean {
        val execution = receipt["execution"] as? JsonObject
        fun signal(key: String) = (execution?.get(key) as? JsonPrimitive)?.contentOrNull?.uppercase()
        val refused = receipt["success"] == JsonPrimitive(false) &&
            receipt["dispatched"] == JsonPrimitive(false) &&
            execution?.get("failed_stage") == JsonPrimitive("tool_precheck")
        // A graph read can finish while an earlier index attempt stays unproven. The
        // execution ledger keeps that obligation; it is not this read's outcome.
        val priorIndexOnly = execution?.get("schema") == JsonPrimitive("gptmobile.repository-graph.v1") &&
            execution["index_outcome_unknown"] == JsonPrimitive(true) &&
            execution["current_index_outcome_unknown"] != JsonPrimitive(true)
        return ((execution?.get("unknown_mutations") as? JsonPrimitive)?.longOrNull ?: 0) > 0 ||
            signal("phase") in setOf("UNKNOWN_OUTCOME", "OUTCOME_UNKNOWN", "RECONCILIATION_REQUIRED") ||
            signal("outcome") in setOf("UNKNOWN", "UNKNOWN_OUTCOME") ||
            !refused &&
            !priorIndexOnly &&
            listOf(receipt, execution, source).any { it?.get("requires_reconciliation") == JsonPrimitive(true) }
    }

    fun of(receipt: JsonObject): String = (receipt["evidence_origin"] as? JsonPrimitive)?.contentOrNull
        ?.takeIf { it in setOf("LIVE", "CACHED", "LOCAL", "MOCKED", "NOT_TESTED") }
        ?: classify(receipt["dispatched"] == JsonPrimitive(true), receipt["shared_result"] == JsonPrimitive(true), receipt["execution"] as? JsonObject)
}
