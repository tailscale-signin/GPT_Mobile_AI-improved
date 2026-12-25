package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Readiness, executed coverage and domain health are independent projections of the same receipts. */
internal object GitHubConformanceSummary {
    private val deniedCodes = setOf(
        "PERMISSION_DENIED", "PERMISSION_REVOKED", "APPROVAL_REJECTED", "AUTHENTICATION_FAILED", "ACCESS_FORBIDDEN",
        "GITHUB_ENDPOINT_PERMISSION_REQUIRED", "GITHUB_SSO_REQUIRED", "GITHUB_BRANCH_RULES_BLOCKED", "GITHUB_FORBIDDEN_UNKNOWN"
    )
    private val lanes = listOf("READ_ONLY", "FIXTURE", "MUTATION", "PROTECTED_RESOURCE")

    fun executionObserved(receipt: JsonObject): Boolean {
        val execution = receipt["execution"] as? JsonObject
        if (execution?.text("phase") in setOf("PRECHECK_REJECTED", "PREFLIGHT_REJECTED", "LOCAL_OR_REPLAYED") ||
            receipt["dispatched"] == JsonPrimitive(false) ||
            GitHubEvidenceOrigin.of(receipt) != "LIVE"
        ) {
            return false
        }
        return receipt["dispatched"] == JsonPrimitive(true) ||
            (execution?.number("read_requests") ?: 0) > 0 ||
            (execution?.number("mutation_requests") ?: 0) > 0
    }

    /**
     * An operation that needs no live request runs in its phone handler. Its completed handler
     * outcome is the execution. A shared result, a refusal or a write never qualifies here.
     */
    fun operationObserved(receipt: JsonObject): Boolean {
        if (executionObserved(receipt)) return true
        val arguments = receipt["arguments"] as? JsonObject ?: return false
        val execution = receipt["execution"] as? JsonObject ?: return false
        return receipt["success"] == JsonPrimitive(true) &&
            receipt["shared_result"] != JsonPrimitive(true) &&
            !GitHubTestChecklist.requiresLiveTransport(receipt.text("tool"), arguments.text("action")) &&
            (
                dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(receipt.text("tool"), arguments) ||
                    dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isLocalGraphIndexing(receipt.text("tool"), arguments)
                ) &&
            // The phone map reports its own schema. Its Gateway route always has a live request.
            (
                execution.text("schema") == "github.dispatch.v1" &&
                    execution.text("phase") == "LOCAL_OR_REPLAYED" ||
                    execution.text("schema") == "gptmobile.repository-graph.v1" &&
                    execution.text("phase") == "COMPLETED" &&
                    execution.text("map_source") == "phone"
                ) &&
            execution["parent_result_successful"] == JsonPrimitive(true) &&
            (execution["operation_outcome"] as? JsonObject)?.text("handler") == "COMPLETED" &&
            listOf("mutation_requests", "accepted_mutations", "unknown_mutations").all { (execution.number(it) ?: 0L) == 0L }
    }

    fun authorizationState(readiness: JsonObject?, evidence: List<JsonObject>): String {
        val declared = readiness?.text("authorization_state").orEmpty()
        val last = evidence.lastOrNull()
        val code = last?.text("error_code").orEmpty()
        val execution = last?.get("execution") as? JsonObject
        val unauthorizedResponse = execution?.number("http_status") == 401L ||
            execution?.objects("api_observations").orEmpty().any { it.number("http_status") == 401L }
        return when {
            declared in setOf("DENIED", "NOT_AUTHORIZED") || code in deniedCodes || unauthorizedResponse -> "DENIED"
            declared == "REVALIDATION_REQUIRED" || code in setOf("DISPATCH_POLICY_CHANGED", "GITHUB_AUTHORIZATION_UNVERIFIED", "AUTHORIZATION_CHANGED", "SAVED_VIEW_AUTHORIZATION_CHANGED") -> "REVALIDATION_REQUIRED"
            code in setOf("AUTH_REQUIRED", "AUTH_FAILED", "AUTH_FAILURE") -> "UNVERIFIED"
            declared.isNotBlank() -> declared
            else -> "NOT_OBSERVED"
        }
    }

    /** A simple partition of requested capabilities; exclusions and cleanup retain independent evidence. */
    fun verificationSummary(rows: List<JsonObject>, denominatorFinal: Boolean): JsonObject {
        val requested = rows.filter { it["required"] == JsonPrimitive(true) }
        val verified = requested.count { it.text("status") == "PASSED" && it["execution_observed"] == JsonPrimitive(true) }
        val failed = requested.count { it.text("status") == "FAILED" && it["execution_observed"] == JsonPrimitive(true) }
        return buildJsonObject {
            put("verified", verified)
            put("failed", failed)
            put("not_verified", requested.size - verified - failed)
            put("requested", requested.size)
            put("excluded", rows.size - requested.size)
            put("denominator_final", denominatorFinal)
            put("cleanup_unverified_count", requested.count { it.text("status") == "CLEANUP_FAILED" })
            put("configuration_blocked_count", requested.count { it.text("configuration_blocker") == GatewayGraphSharing.BLOCKER_CODE })
        }
    }

    fun modeCounts(rows: List<JsonObject>, denominatorFinal: Boolean) =
        lanes.map { name -> group(name, rows.filter { lane(it) == name }, denominatorFinal) }

    fun snapshot(rows: List<JsonObject>, observations: List<JsonObject>, fixtures: List<JsonObject>, denominatorFinal: Boolean): JsonObject {
        val modes = modeCounts(rows, denominatorFinal)
        val readRows = rows.filter { "READ_ONLY" in it.strings("categories") }
        val pagination = rows.filter {
            it.text("inventory_status").isNotBlank() || (it.number("pending_continuation_count") ?: 0) > 0
        }
        fun family(row: JsonObject) = row.text("operation").substringBefore(':')
        fun action(row: JsonObject) = row.text("operation").substringAfter(':', "")
        val dimensions = linkedMapOf(
            "REPOSITORY_READS" to readRows.filter { family(it) in setOf("github_context", "github_read") },
            "PAGINATION" to pagination,
            "SEARCH" to readRows.filter { family(it) in setOf("github_search", "github_code_search") || action(it).endsWith("search") },
            "ISSUES_AND_PULL_REQUESTS" to rows.filter { family(it) in setOf("github_issue", "github_pr") },
            "BRANCH_AND_COMMIT_OPERATIONS" to rows.filter { family(it) in setOf("github_commit", "github_write", "github_stage_patch") || family(it) == "github_context" && action(it) in setOf("branches", "commits", "commit", "changes", "branch_dependencies") },
            "RELEASES_AND_TAGS" to rows.filter { family(it) == "github_release" },
            "CI_INSPECTION" to readRows.filter { family(it) in setOf("github_ci", "github_watch_checks") || family(it) == "github_context" && action(it) == "checks" },
            "CI_EXECUTION" to rows.filter { family(it) == "github_ci" && action(it) in setOf("dispatch", "rerun", "rerun_all", "rerun_failed_jobs") },
            "SAFE_MUTATIONS" to rows.filter { lane(it) in setOf("FIXTURE", "MUTATION") },
            "GATEWAY_SOURCE_MAP" to rows.filter { family(it) in setOf("repository_graph", "repository_workspace", "repository_context") }
        )
        val liveReads = observations.filter {
            executionObserved(it) &&
                it["success"] == JsonPrimitive(true) &&
                it["remote_mutation"] != JsonPrimitive(true) &&
                ((it["execution"] as? JsonObject)?.number("mutation_requests") ?: 0) == 0L
        }
        val denied = rows.filter { it.text("authorization_state") == "DENIED" }
        val revalidation = rows.filter { it.text("authorization_state") in setOf("REVALIDATION_REQUIRED", "UNVERIFIED") }
        val auth = buildJsonObject {
            put("dimension", "AUTHENTICATION_AUTHORIZATION")
            put(
                "status",
                when {
                    denied.isNotEmpty() -> "DENIAL_OBSERVED"
                    revalidation.isNotEmpty() -> "REVALIDATION_REQUIRED"
                    liveReads.isNotEmpty() -> "READ_ACCESS_OBSERVED"
                    else -> "NOT_MEASURED"
                }
            )
            put("denial_count", denied.size)
            put("scope", "Observed operation authorization only; successful reads do not establish write permissions.")
            put("evidence_receipt_ids", JsonArray((denied.flatMap { it.strings("evidence_receipt_ids") } + liveReads.map { it.text("receipt_id") }).filter(String::isNotBlank).distinct().map(::JsonPrimitive)))
        }
        val cleanup = buildJsonObject {
            put("dimension", "CLEANUP")
            put(
                "status",
                when {
                    fixtures.isEmpty() -> "NOT_MEASURED"
                    fixtures.all { it["final_state_verified"] == JsonPrimitive(true) } -> "PASSED"
                    else -> "INCONCLUSIVE"
                }
            )
            put("owned_resources", fixtures.size)
            put("verified_resources", fixtures.count { it["final_state_verified"] == JsonPrimitive(true) })
            put("scope", "Only recorded owned resources; missing cleanup verification cannot establish remote deletion.")
        }
        val health = listOf(auth) + dimensions.map { (name, selected) ->
            val result = group(name, selected, denominatorFinal)
            val partialInventory = name == "PAGINATION" && selected.any { it.text("inventory_status") == "PARTIAL" }
            JsonObject(result + mapOf("dimension" to JsonPrimitive(name), "status" to JsonPrimitive(if (partialInventory) "PARTIAL" else result.text("status"))))
        } + cleanup
        val writes = observations.filter { (it["execution"] as? JsonObject)?.number("mutation_requests")?.let { count -> count > 0 } == true || it["remote_mutation"] == JsonPrimitive(true) }
        val completeCounters = observations.isNotEmpty() && observations.all { (it["execution"] as? JsonObject)?.number("mutation_requests") != null }
        val readSummary = modes.first()
        val ci = health.first { it.text("dimension") == "CI_EXECUTION" }
        val statusSummary = buildJsonObject {
            put("read_only_integration", readSummary["status"] ?: JsonNull)
            put("pagination", health.first { it.text("dimension") == "PAGINATION" }["status"] ?: JsonNull)
            put(
                "writes",
                if (writes.isNotEmpty()) {
                    "ATTEMPTED"
                } else if (completeCounters) {
                    "NOT_ATTEMPTED"
                } else {
                    "NO_ATTEMPT_OBSERVED"
                }
            )
            put("ci_execution", if ((ci.number("executed_count") ?: 0) > 0) ci["status"] ?: JsonNull else JsonPrimitive("NO_ATTEMPT_OBSERVED"))
            put("repository_authorization", auth["status"] ?: JsonNull)
            put("fixture_dependent_tests", modes.first { it.text("group") == "FIXTURE" }["status"] ?: JsonNull)
            put("overall_health", "NOT_MEASURED")
            put("overall_scope", "Domain observations are independent. No end-to-end, current-device or Gateway execution claim is inferred from API coverage.")
        }
        return buildJsonObject {
            put("schema", "github.conformance-summary.v1")
            put("status_summary", statusSummary)
            put("verification_summary", verificationSummary(rows, denominatorFinal))
            put("mode_counts", JsonArray(modes))
            put("health_dimensions", JsonArray(health))
            put("denominator_rule", "Each operation belongs to exactly one test lane. Requested, executed, passed and excluded counts are distinct; calls and HTTP requests do not enlarge capability counts.")
        }
    }

    private fun lane(row: JsonObject): String = row.text("test_lane").takeIf { it in lanes }
        ?: if ("READ_ONLY" in row.strings("categories")) "READ_ONLY" else "MUTATION"

    private fun group(name: String, rows: List<JsonObject>, denominatorFinal: Boolean): JsonObject {
        val requested = rows.filter { it["required"] == JsonPrimitive(true) }
        val executed = requested.count { it["execution_observed"] == JsonPrimitive(true) }
        val passed = requested.count { it.text("status") == "PASSED" }
        val states = requested.map { it.text("status") }
        return buildJsonObject {
            put("group", name)
            put("catalog_count", rows.size)
            put("requested_count", requested.size)
            put("executed_count", executed)
            put("passed_count", passed)
            put("excluded_count", rows.size - requested.size)
            put("denominator_final", denominatorFinal)
            put(
                "status",
                when {
                    rows.isEmpty() -> "NOT_MEASURED"
                    requested.isEmpty() -> "EXCLUDED"
                    states.any { it in setOf("FAILED", "CLEANUP_FAILED") } -> "FAILED"
                    "NOT_AUTHORIZED" in states -> "NOT_AUTHORIZED"
                    "PARTIAL" in states -> "PARTIAL"
                    passed == requested.size -> if (denominatorFinal) "PASSED" else "PARTIAL"
                    passed > 0 -> "PARTIAL"
                    "INCONCLUSIVE" in states || executed > 0 -> "INCONCLUSIVE"
                    else -> "BLOCKED"
                }
            )
            put("operation_ids", JsonArray(rows.map { JsonPrimitive(it.text("operation")) }))
        }
    }

    private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.number(key: String): Long? = (get(key) as? JsonPrimitive)?.longOrNull
    private fun JsonObject.objects(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    private fun JsonObject.strings(key: String) = (get(key) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
}
