package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Presentation and refresh selection only; original verification/acceptance decisions remain unchanged. */
internal object GitHubReportFreshness {
    private val sourceHashPattern = Regex("[a-f0-9]{64}")

    fun retainedHistorical(current: JsonObject, historical: JsonObject, now: Long): JsonObject? {
        if (current["status"] != JsonPrimitive("STALE") ||
            current["reason"] != JsonPrimitive("MUTABLE_EVIDENCE_EXPIRED_OR_REVISION_CHANGED") ||
            historical["status"] != JsonPrimitive("HISTORICAL") ||
            historical["reason"] != JsonPrimitive("HISTORICAL_OBSERVATION") ||
            "observed" !in historical ||
            listOf("receipt_id", "pointer", "resource_type", "field_type", "observed_at_ms").any { current[it] != historical[it] }
        ) {
            return null
        }
        val time = (historical["observed_at_ms"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: return null
        if (time <= 0 || time > now) return null
        return JsonObject(historical + mapOf("presentation_scope" to JsonPrimitive("TIME_QUALIFIED_OBSERVATION"), "current_state_verified" to JsonPrimitive(false)))
    }

    /**
     * A matching live refresh changes which extraction batches can be reused.
     * Keep both receipts. The extractor must cite the new observation itself,
     * even when the value changed. This never substitutes a claim or grants a read.
     */
    fun refreshedCitations(receipts: Map<String, JsonObject>, epoch: Long, now: Long): Set<String> {
        val live = mutableMapOf<JsonObject, Long>()
        val scope = setOf(
            "binding",
            "repository",
            "tool",
            "branch",
            "workspace_branch",
            "repository_role",
            GitHubPolicyReadRecovery.AUTHORITY,
            GitHubIntegrationRunContext.AUTHORIZATION_IDENTITY
        )
        fun eligible(row: JsonObject) = row["trusted"] == JsonPrimitive(true) &&
            row["success"] == JsonPrimitive(true) &&
            row["verification_eligible"] == JsonPrimitive(true) &&
            row["immutable"] == JsonPrimitive(false) &&
            row["remote_mutation"] == JsonPrimitive(false)
        fun key(row: JsonObject): JsonObject? {
            if (!eligible(row)) return null
            for (field in listOf("binding", "repository", "tool", "branch")) {
                val value = row[field] as? JsonPrimitive ?: return null
                if (!value.isString || value.content.isBlank()) return null
            }
            val args = row["arguments"] as? JsonObject ?: return null
            if ("view_cursor" in args || args["verify_live"] !in setOf(null, JsonPrimitive(true), JsonPrimitive(false))) return null
            return JsonObject(row.filterKeys { it in scope } + ("arguments" to JsonObject(args - "verify_live")))
        }
        for (fresh in receipts.values) {
            if ((fresh["call_id"] as? JsonPrimitive)?.content?.startsWith("freshness-") != true ||
                (fresh["arguments"] as? JsonObject)?.get("verify_live") != JsonPrimitive(true) ||
                fresh["epoch"] != JsonPrimitive(epoch) ||
                fresh["evidence_origin"] != JsonPrimitive("LIVE") ||
                fresh["dispatched"] != JsonPrimitive(true) ||
                fresh["shared_result"] != JsonPrimitive(false) ||
                !GitHubCollectionWindow.current(fresh, now)
            ) {
                continue
            }
            val id = key(fresh) ?: continue
            val timestamp = GitHubCollectionWindow.observed(fresh) ?: continue
            live[id] = maxOf(live[id] ?: 0L, timestamp)
        }
        if (live.isEmpty()) return emptySet()
        val direct = receipts.filterValues { old ->
            if (old["epoch"] == JsonPrimitive(epoch) && GitHubCollectionWindow.current(old, now)) return@filterValues false
            val timestamp = GitHubCollectionWindow.observed(old) ?: return@filterValues false
            val refreshed = key(old)?.let(live::get) ?: return@filterValues false
            timestamp < refreshed
        }.keys
        if (direct.isEmpty()) return emptySet()
        // Only original reads can supersede saved pages. Never follow a page-to-page link.
        return buildSet {
            addAll(direct)
            for ((id, row) in receipts) {
                val sourceId = (row["source_observation_receipt_id"] as? JsonPrimitive)?.takeIf { it.isString } ?: continue
                if (sourceId.content !in direct || row["receipt_id"] != JsonPrimitive(id) || !eligible(row)) continue
                val source = receipts.getValue(sourceId.content)
                if (source["receipt_id"] != sourceId || scope.any { row[it] != source[it] }) continue
                if (savedPageOf(row, source)) add(id)
            }
        }
    }

    /** Recheck the executor's saved-view binding, including legacy views without a source call ID. */
    private fun savedPageOf(row: JsonObject, source: JsonObject): Boolean {
        if (row["shared_result"] != JsonPrimitive(true) ||
            row["dispatched"] != JsonPrimitive(false) ||
            source["shared_result"] != JsonPrimitive(false) ||
            "source_observation_receipt_id" in source ||
            row["observed_at_ms"] != source["observed_at_ms"] ||
            row["epoch"] != source["epoch"]
        ) {
            return false
        }
        val cursor = (row["arguments"] as? JsonObject)?.get("view_cursor") as? JsonPrimitive ?: return false
        if (!cursor.isString || cursor.content.substringBefore(':').isBlank()) return false
        val execution = row["execution"] as? JsonObject ?: return false
        val hash = execution["saved_view_source_sha256"] as? JsonPrimitive ?: return false
        val page = (row["view"] ?: row["result"]) as? JsonObject ?: return false
        if (!hash.isString ||
            !sourceHashPattern.matches(hash.content) ||
            page["schema"] != JsonPrimitive("github.operation.v1") ||
            page["source_sha256"] != hash
        ) {
            return false
        }
        val original = source["execution"] as? JsonObject
        if (hash != source["source_result_sha256"] && hash != original?.get("saved_view_source_sha256")) return false
        val callId = execution["saved_view_source_call_id"] ?: return original?.get("saved_view_id") == JsonPrimitive(cursor.content.substringBefore(':'))
        return callId is JsonPrimitive && callId.isString && callId.content.isNotBlank() && callId == source["call_id"]
    }

    /** Missing or malformed maps retain the conservative refresh-all behavior. */
    fun requiredRefresh(checked: List<JsonObject>, required: List<String>, mapping: JsonObject?): JsonObject? {
        if (required.isEmpty() || mapping == null) return null
        val indexes = linkedSetOf<Int>()
        for (id in required) {
            val rows = mapping[id] as? JsonArray ?: return null
            // An empty mapping does not establish which observations support a
            // required criterion. Keep the conservative refresh-all fallback.
            if (rows.isEmpty()) return null
            for (entry in rows) {
                val index = (entry as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return null
                if (index !in checked.indices) return null
                indexes += index
            }
        }
        val ids = linkedSetOf<String>()
        fun include(claim: JsonObject, depth: Int): Boolean {
            if (depth > 8) return false
            if (claim["status"] == JsonPrimitive("STALE")) {
                val id = (claim["receipt_id"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content ?: return false
                ids += id
            }
            val sources = claim["sources"] ?: return true
            if (sources !is JsonArray) return false
            return sources.all { source -> (source as? JsonObject)?.let { include(it, depth + 1) } == true }
        }
        if (indexes.any { !include(checked[it], 0) }) return null
        return buildJsonObject {
            put("refresh_scope", "COMPLETE_REQUIRED_CLAIM_MAPPING")
            put("refresh_required_receipt_ids", JsonArray(ids.map(::JsonPrimitive)))
        }
    }
}
