package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** One traceable report projects existing receipts; no count manufactures an unobserved execution. */
internal object GitHubCapabilityConformance {
    private val terminalStates = listOf("PASSED", "FAILED", "BLOCKED_PREREQUISITE", "NOT_AUTHORIZED", "OUT_OF_SCOPE", "SKIPPED_UNSAFE", "INCONCLUSIVE", "PARTIAL", "CLEANUP_FAILED")
    private val secretKeys = Regex("(?i).*(?:token|secret|password|credential|authorization|cookie|private_key|access_key|body|content|patch|comment|message|prompt).*")
    private val tokenValue = Regex("(?i)(?:bearer\\s+\\S+|github_pat_[A-Za-z0-9_]+|gh[pousr]_[A-Za-z0-9_]+)")
    private val safeArguments = setOf("action", "owner", "repo", "repository", "branch", "ref", "commit_sha", "head_sha", "base_sha", "expected_head_sha", "expected_blob_sha", "pull_number", "issue_number", "workflow_id", "run_id", "job_id", "artifact_id", "release_id", "tag", "tag_name", "page", "per_page", "verify_live", "state", "limit", "depth", "include_patches", "fixture_plan", "fixture_resources")

    fun snapshot(task: String, capabilities: JsonArray, receipts: Map<String, JsonObject>, fixtures: JsonArray, catalog: JsonObject, continuations: JsonArray = JsonArray(emptyList())): JsonObject {
        val revision = GitHubIntegrationRunContext.snapshot(receipts, task)
        val exhaustive = GitHubChecklistScope.exhaustive(task)
        val context = revision["context"] as? JsonObject
        val observations = receipts.values.filter { it["trusted"] == JsonPrimitive(true) }
        val byId = observations.associateBy { it.text("receipt_id") }
        val fixtureRows = fixtures.filterIsInstance<JsonObject>()
        val source = observations.firstOrNull { it.text("receipt_id") == context?.text("source_receipt_id") }
        val isolation = GitHubFixtureRepositoryPolicy.snapshot(source)
        val rows = capabilities.filterIsInstance<JsonObject>().map { row ->
            val id = row.text("id")
            val family = id.substringBefore(':')
            val action = id.substringAfter(':', "")
            val read = row.text("fixture_state") == "NOT_APPLICABLE"
            val required = row["required"] == JsonPrimitive(true)
            val pending = continuations.filterIsInstance<JsonObject>().filter { continuation ->
                val arguments = continuation["arguments"] as? JsonObject
                continuation.text("tool").githubOperationFamily() == family &&
                    (arguments?.text("action").isNullOrBlank() || arguments?.text("action") == action)
            }
            val boundedCollection = GitHubChecklistScope.boundedConformance(task) && GitHubPaginationConformance.collection(family, buildJsonObject { put("action", action) })
            val boundedGraph = family == "repository_graph" &&
                read &&
                context != null &&
                GitHubChecklistScope.boundedConformance(task) &&
                pending.isEmpty() &&
                row.text("status") in setOf("PASSED", "RECOVERED") &&
                row.text("blocker_code").isBlank() &&
                row.text("qualification_scope") == RepositorySourcePriority.BOUNDED_SAMPLE &&
                row.array("successful_receipt_ids").lastOrNull()?.let { (it as? JsonPrimitive)?.contentOrNull?.let(byId::get) }
                    ?.let { GitHubConformanceSummary.operationObserved(it) && GitHubSelfTestGraph.completedSampleOperation(action, it, context, observations) } == true
            val boundedObservation = read &&
                GitHubChecklistScope.boundedConformance(task) &&
                pending.isEmpty() &&
                row.text("status") in setOf("PASSED", "RECOVERED") &&
                row.text("blocker_code").isBlank() &&
                row.array("successful_receipt_ids").lastOrNull()?.let { (it as? JsonPrimitive)?.contentOrNull?.let(byId::get) }
                    ?.let { GitHubBoundedObservation.completed("$family:$action", it) } == true
            val boundedWindow = GitHubChecklistScope.boundedConformance(task) &&
                pending.isNotEmpty() &&
                pending.all { GitHubBoundedObservation.windowAdvanced(it, observations) }
            val explicitlyIncomplete = !boundedCollection && !boundedGraph && !boundedObservation && !boundedWindow && (row.text("blocker_code") == "CONTINUATION_REQUIRED" || row.text("inventory_status") == "PARTIAL")
            // A bounded read sample may finish its operation proof while retaining
            // optional remote pages. Local fragments and explicitly partial work
            // remain required; sampling never certifies complete inventory coverage.
            val requiredPending = pending.filter { continuation ->
                val arguments = continuation["arguments"] as? JsonObject
                exhaustive ||
                    !read ||
                    explicitlyIncomplete ||
                    arguments == null ||
                    arguments.containsKey("view_cursor") ||
                    GitHubChecklistScope.boundedConformance(task) &&
                    GitHubPaginationConformance.required(task, continuation, observations)
            }
            val exhaustedPending = pending.filter { continuation ->
                val args = continuation["arguments"] as? JsonObject
                args != null && GitHubTransportRecovery.exhaustedRead(observations, continuation.text("tool"), args)
            }
            val exhaustedRequired = requiredPending.count { it in exhaustedPending }
            val allRequiredPendingExhausted = requiredPending.isNotEmpty() && exhaustedRequired == requiredPending.size
            val evidence = row.array("receipt_ids").mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let(byId::get) }
            val succeeded = row.array("successful_receipt_ids").mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let(byId::get) }
                .filter { it["success"] == JsonPrimitive(true) && it["verification_eligible"] != JsonPrimitive(false) && GitHubConformanceSummary.operationObserved(it) }
            val executed = evidence.any(GitHubConformanceSummary::operationObserved)
            val successEvidenceMissing = row.text("status") in setOf("PASSED", "RECOVERED") && succeeded.isEmpty()
            val associatedFixtures = fixtureRows.filter { fixture ->
                val ids = listOfNotNull(fixture["creation_receipt"], fixture["cleanup_receipt"]) + fixture.array("mutation_receipts") + fixture.array("cleanup_attempt_receipts")
                evidence.any { it["receipt_id"] in ids }
            }
            val cleanupFailed = !read && associatedFixtures.any { it["final_state_verified"] != JsonPrimitive(true) }
            val cleanupMissing = !read && succeeded.isNotEmpty() && associatedFixtures.isEmpty()
            val operationIdentityMissing = succeeded.any { receipt ->
                !receipt.text("tool_schema_sha256").matches(Regex("[a-f0-9]{64}")) ||
                    !receipt.text("api_version").matches(Regex("\\d{4}-\\d{2}-\\d{2}")) ||
                    receipt.text("schema") == "github.evidence.v1" &&
                    (receipt["execution_context"] as? JsonObject)?.get("context_sha256") != context?.get("context_sha256")
            }
            val readiness = row["readiness"] as? JsonObject
            val authorizationState = GitHubConformanceSummary.authorizationState(readiness, evidence)
            val denied = authorizationState == "DENIED"
            val authorizationUnverified = authorizationState in setOf("REVALIDATION_REQUIRED", "UNVERIFIED")
            val configurationBlocked = row["configuration_blocker"] == JsonPrimitive(GatewayGraphSharing.BLOCKER_CODE)
            val fixtureBlocked = !read && evidence.isEmpty() && isolation["allow_create"] != JsonPrimitive(true)
            val fixtureIsolationRejected = evidence.lastOrNull()?.text("error_code") == "ISOLATED_FIXTURE_REPOSITORY_REQUIRED"
            val status = when {
                !required -> if (GitHubIntegrationTestMode.selected(task) != null) "OUT_OF_SCOPE" else "SKIPPED_UNSAFE"
                revision["state"] == JsonPrimitive("INVALIDATED") -> "INCONCLUSIVE"
                denied -> "NOT_AUTHORIZED"
                authorizationUnverified -> "BLOCKED_PREREQUISITE"
                cleanupFailed -> "CLEANUP_FAILED"
                cleanupMissing -> "INCONCLUSIVE"
                configurationBlocked -> "BLOCKED_PREREQUISITE"
                successEvidenceMissing -> "INCONCLUSIVE"
                fixtureBlocked || fixtureIsolationRejected -> "BLOCKED_PREREQUISITE"
                requiredPending.isNotEmpty() || explicitlyIncomplete -> "PARTIAL"
                row.text("status") in setOf("FAILED", "PREFLIGHT_REJECTED") -> if (executed && row.text("status") != "PREFLIGHT_REJECTED") "FAILED" else "BLOCKED_PREREQUISITE"
                row.text("status") in setOf("PASSED", "RECOVERED") && revision["qualification_eligible"] == JsonPrimitive(true) && !operationIdentityMissing -> "PASSED"
                row.text("status") in setOf("PASSED", "RECOVERED", "CACHED", "MOCKED") || evidence.isNotEmpty() && revision["qualification_eligible"] != JsonPrimitive(true) -> "INCONCLUSIVE"
                else -> "BLOCKED_PREREQUISITE"
            }
            val prerequisite = when {
                !required -> row.text("next_action").ifBlank { "This action is outside the accepted scope or has no authorized disposable fixture lifecycle." }
                revision["state"] == JsonPrimitive("INVALIDATED") -> revision.text("reason")
                authorizationUnverified -> "Revalidate the same connection and operation before dispatch. No explicit authorization denial has been established."
                cleanupFailed -> "Reconcile the exact owned resources and verify their final cleanup state before accepting mutation coverage."
                cleanupMissing -> "A successful mutation response has no matching owned-resource creation and verified cleanup lifecycle."
                configurationBlocked -> GatewayGraphSharing.GUIDANCE
                successEvidenceMissing -> "The claimed successful operation has no retained qualifying receipt."
                fixtureIsolationRejected -> "The fresh mutation preflight did not verify a dedicated private fixture repository. Restore the fixture marker and access, then recheck the same repository before any new mutation."
                fixtureBlocked -> isolation.text("reason")
                denied -> "Restore authorization for this exact repository operation, then rerun its permission preflight."
                allRequiredPendingExhausted -> "${requiredPending.size} required retained continuation recipes have exhausted their physical retry allowance. Preserve incomplete coverage and retry debt; an explicit authorized recovery session is required before another attempt."
                requiredPending.isNotEmpty() -> "${requiredPending.size} retained continuation recipes still require execution for this operation; $exhaustedRequired have exhausted their physical retry allowance. An observed page is not a completed traversal."
                status == "INCONCLUSIVE" && revision["qualification_eligible"] != JsonPrimitive(true) -> revision.text("reason")
                status == "INCONCLUSIVE" && operationIdentityMissing -> "The operation receipt is missing its exact tool-contract version or declared API version."
                status == "PASSED" && boundedGraph -> "The named source sample completed. Full repository indexing remains separate."
                status == "PASSED" && pending.isNotEmpty() -> "The requested bounded operation sample passed; ${pending.size} remote continuation recipes remain retained. Inventory traversal is not complete."
                status == "PASSED" -> "Satisfied by the linked qualifying receipts."
                else -> row.text("blocker").ifBlank { row.text("next_action") }.ifBlank { "A qualifying execution receipt for this exact operation is missing." }
            }
            val categories = buildList {
                add(if (read) "READ_ONLY" else "WRITE")
                if (family in setOf("github_ci", "github_watch_checks")) add("WORKFLOW_CI")
                if (action in setOf("merge", "delete_branch", "delete_fixture_branch", "delete", "cancel", "close", "delete_release", "delete_tag")) add("DESTRUCTIVE")
                if (!read) {
                    add("FIXTURE_DEPENDENT")
                    add("CLEANUP_DEPENDENT")
                }
            }
            val requests = evidence.map { redactArguments(it["arguments"] as? JsonObject ?: JsonObject(emptyMap())) }.distinct()
            buildJsonObject {
                put("operation", id)
                put("required", required)
                put("categories", JsonArray(categories.map(::JsonPrimitive)))
                put("test_lane", row["test_lane"] ?: JsonPrimitive(if (read) "READ_ONLY" else "MUTATION"))
                put("status", status)
                put("display_status", if (status == "BLOCKED_PREREQUISITE") "BLOCKED" else status)
                put("execution_observed", executed)
                put("authorization_state", authorizationState)
                put(
                    "blocker_code",
                    when {
                        status == "PARTIAL" && allRequiredPendingExhausted -> JsonPrimitive("RETRY_ALLOWANCE_EXHAUSTED")
                        row.text("blocker_code").isNotBlank() -> row.getValue("blocker_code")
                        status == "PARTIAL" && requiredPending.isNotEmpty() -> JsonPrimitive("CONTINUATION_REQUIRED")
                        status != "INCONCLUSIVE" || revision["state"] == JsonPrimitive("INVALIDATED") || cleanupMissing -> JsonNull
                        successEvidenceMissing -> JsonPrimitive("EXECUTION_NOT_EXERCISED")
                        revision["state"] == JsonPrimitive("INCOMPLETE") -> {
                            val missing = (revision["missing_prerequisites"] as? JsonArray).orEmpty()
                            if (JsonPrimitive("LIVE_REPOSITORY_STATUS_AT_EXACT_SHA") in missing) JsonPrimitive("REPOSITORY_INPUT_REQUIRED") else JsonPrimitive("OPERATION_IDENTITY_REQUIRED")
                        }
                        operationIdentityMissing -> JsonPrimitive("OPERATION_IDENTITY_REQUIRED")
                        else -> JsonNull
                    }
                )
                if (required && configurationBlocked) {
                    put("configuration_blocker", GatewayGraphSharing.BLOCKER_CODE)
                    put("configuration_repair_action", GatewayGraphSharing.REPAIR_ACTION)
                }
                put("exclusion_reason", if (!required) row["exclusion_reason"] ?: row["next_action"] ?: JsonPrimitive("OUTSIDE_ACCEPTED_SCOPE") else JsonNull)
                put("terminal", true)
                put("legacy_response_status", row["status"] ?: JsonNull)
                put("prerequisite", prerequisite)
                put("required_inputs", row["required_inputs"] ?: JsonArray(emptyList()))
                put("request", JsonArray(requests.takeLast(4)))
                put("request_count", requests.size)
                put("omitted_request_preview_count", (requests.size - 4).coerceAtLeast(0))
                put(
                    "next_request",
                    (row["next_call"] as? JsonObject)?.takeUnless { next ->
                        val args = next["arguments"] as? JsonObject
                        args != null && GitHubTransportRecovery.exhaustedRead(observations, next.text("tool"), args)
                    }?.let { next ->
                        buildJsonObject {
                            put("tool", next["tool"] ?: JsonNull)
                            put("arguments", redactArguments(next["arguments"] as? JsonObject ?: JsonObject(emptyMap())))
                        }
                    } ?: JsonNull
                )
                put("expected_response", if (read) "Schema-valid response for the exact operation and immutable target; required pagination completes." else "Reconciled owned-resource mutation at the intended target, followed by verified cleanup. A transport acknowledgement alone is insufficient.")
                put(
                    "created_resource",
                    JsonArray(
                        associatedFixtures.map { fixture ->
                            JsonObject(fixture.filterKeys { it in setOf("branch", "creation_receipt", "ownership_verified", "fixture_plan") })
                        }
                    )
                )
                put("cleanup_action", if (read) "NOT_APPLICABLE" else "Reconcile original mutation identity; clean only verified owned resources and confirm final remote state.")
                put(
                    "cleanup_result",
                    if (read) {
                        "NOT_APPLICABLE"
                    } else if (associatedFixtures.isEmpty()) {
                        "NOT_OBSERVED"
                    } else if (cleanupFailed) {
                        "CLEANUP_FAILED"
                    } else {
                        "VERIFIED"
                    }
                )
                put("evidence_receipt_ids", row["receipt_ids"] ?: JsonArray(emptyList()))
                put("qualifying_receipt_ids", if (status == "PASSED") JsonArray(succeeded.mapNotNull { it["receipt_id"] }) else JsonArray(emptyList()))
                put("request_receipts", JsonArray(evidence.takeLast(4).map(::requestReceipt)))
                put("omitted_request_receipt_preview_count", (evidence.size - 4).coerceAtLeast(0))
                put("full_request_evidence", "Open the immutable originals by evidence_receipt_ids; bounded previews do not omit any operation or change its result.")
                put("pending_continuation_count", pending.size)
                put("required_pending_continuation_count", requiredPending.size)
                put("retry_exhausted_pending_continuation_count", exhaustedPending.size)
                put("retry_exhausted_required_continuation_count", exhaustedRequired)
                if (boundedCollection) put("pagination_conformance", GitHubPaginationConformance.snapshot(family, action, observations))
                if (boundedGraph) put("qualification_scope", RepositorySourcePriority.BOUNDED_SAMPLE)
                put("optional_pending_continuation_count", pending.size - requiredPending.size)
                put("inventory_status", if (pending.isNotEmpty() || explicitlyIncomplete) JsonPrimitive("PARTIAL") else row["inventory_status"] ?: JsonNull)
                put(
                    "next_transition",
                    when (status) {
                        "PASSED" -> "TERMINAL"
                        "SKIPPED_UNSAFE", "OUT_OF_SCOPE" -> "NEW_AUTHORIZED_SCOPE_REQUIRED"
                        "CLEANUP_FAILED" -> "RECONCILE_OWNED_CLEANUP"
                        "NOT_AUTHORIZED" -> "RECHECK_EXACT_AUTHORIZATION"
                        "PARTIAL" -> if (allRequiredPendingExhausted) "EXPLICIT_RECOVERY_SESSION_REQUIRED" else "RESUME_RETAINED_CONTINUATION"
                        "FAILED" -> "REVIEW_FAILURE_AND_RECONCILE_BEFORE_RETRY"
                        "INCONCLUSIVE" -> if (revision["state"] == JsonPrimitive("INVALIDATED")) "NEW_REVISION_LOCKED_RUN_REQUIRED" else "ACQUIRE_MISSING_IDENTITY_EVIDENCE"
                        else -> if (configurationBlocked) GatewayGraphSharing.REPAIR_ACTION else "SATISFY_NAMED_PREREQUISITE"
                    }
                )
            }
        }
        val required = rows.filter { it["required"] == JsonPrimitive(true) }
        val times = observations.mapNotNull { (it["observed_at_ms"] as? JsonPrimitive)?.longOrNull }.filter { it > 0 }
        val finalDenominator = catalog["denominator_final"] == JsonPrimitive(true)
        val sourceMutations = observations.filter { receipt ->
            val action = (receipt["arguments"] as? JsonObject)?.text("action").orEmpty()
            receipt["remote_mutation"] == JsonPrimitive(true) &&
                when (receipt.text("tool").githubOperationFamily()) {
                    "github_commit" -> action in setOf("commit", "commit_staged_patch", "")
                    "github_write", "github_stage_patch" -> true
                    else -> false
                }
        }
        val unknownMutation = sourceMutations.any { ((it["execution"] as? JsonObject)?.get("unknown_mutations") as? JsonPrimitive)?.longOrNull?.let { n -> n > 0 } == true }
        val changes = sourceMutations.filter { receipt ->
            ((receipt["execution"] as? JsonObject)?.get("accepted_mutations") as? JsonPrimitive)?.longOrNull?.let { it > 0 } == true
        }
        val summary = GitHubConformanceSummary.snapshot(rows, observations, fixtureRows, finalDenominator)
        return buildJsonObject {
            put("schema", "github.capability-conformance-report.v1")
            put("suite_version", GitHubIntegrationRunContext.SUITE_VERSION)
            put(
                "pagination_mode",
                if (exhaustive) {
                    "COMPLETE_INVENTORY_REQUESTED"
                } else if (GitHubChecklistScope.boundedConformance(task)) {
                    "BOUNDED_CONFORMANCE"
                } else {
                    "BOUNDED_SMOKE_SAMPLE"
                }
            )
            put("report_id", "conformance_" + GitHubEvidenceBook.digest(task + ":" + revision + ":" + catalog + ":" + JsonArray(rows)).take(24))
            put("execution_context", context ?: JsonNull)
            put("revision_state", revision)
            put("started_at_ms", context?.get("started_at_ms") ?: JsonNull)
            put("ended_at_ms", times.maxOrNull()?.let(::JsonPrimitive) ?: JsonNull)
            put("time_scope", "FIRST_STATUS_AND_LAST_RETAINED_OPERATION_OBSERVATION")
            put("tested_repository", context?.get("repository") ?: JsonNull)
            put("exact_revision", context?.get("commit_sha") ?: JsonNull)
            put("requested_count", required.size)
            put("excluded_count", rows.size - required.size)
            put("counts", buildJsonObject { terminalStates.forEach { state -> put(state, rows.count { it.text("status") == state }) } })
            put("counts_scope", "ALL_MATRIX_OPERATIONS_INCLUDING_EXPLICIT_EXCLUSIONS")
            put("requested_counts", buildJsonObject { terminalStates.forEach { state -> put(state, required.count { it.text("status") == state }) } })
            put("per_operation_results", JsonArray(rows))
            put("status_summary", summary.getValue("status_summary"))
            put("verification_summary", summary.getValue("verification_summary"))
            put("mode_counts", summary.getValue("mode_counts"))
            put("health_dimensions", summary.getValue("health_dimensions"))
            put("denominator_rule", summary.getValue("denominator_rule"))
            put("catalog_denominator_final", finalDenominator)
            put("all_requested_capabilities_have_terminal_result", finalDenominator && required.isNotEmpty() && required.all { it["terminal"] == JsonPrimitive(true) })
            put("all_requested_capabilities_tested", finalDenominator && required.isNotEmpty() && required.all { it.text("status") in setOf("PASSED", "FAILED") && it["execution_observed"] == JsonPrimitive(true) })
            put("completion_verified", finalDenominator && revision["qualification_eligible"] == JsonPrimitive(true) && required.isNotEmpty() && required.all { it.text("status") == "PASSED" })
            put("untested_capabilities", JsonArray(rows.filter { it["execution_observed"] != JsonPrimitive(true) }.mapNotNull { it["operation"] }))
            put(
                "cleanup_status",
                if (fixtureRows.any { it["final_state_verified"] != JsonPrimitive(true) }) {
                    "CLEANUP_FAILED"
                } else if (fixtureRows.isEmpty()) {
                    "NO_OWNED_RESOURCES_OBSERVED"
                } else {
                    "VERIFIED"
                }
            )
            put("fixture_repository_preflight", isolation)
            put(
                "source_changes_made",
                if (changes.isNotEmpty()) {
                    "YES"
                } else if (unknownMutation) {
                    "POSSIBLY_APPLIED"
                } else {
                    "NOT_OBSERVED"
                }
            )
            put("source_change_scope", "COMMIT_OR_FILE_MUTATION; branch, comment and label creation are separate resource changes")
            put("source_change_receipt_ids", JsonArray(changes.mapNotNull { it["receipt_id"] }))
            put("scope", "RECORDED_GITHUB_CAPABILITY_EXECUTION; application and device qualification remain separate")
        }
    }

    internal fun redactArguments(arguments: JsonObject): JsonObject = JsonObject(
        arguments.mapValues { (key, value) ->
            if (secretKeys.matches(key) || key !in safeArguments || value.toString().length > 256 || tokenValue.containsMatchIn(value.toString())) JsonPrimitive("[REDACTED]") else value
        }
    )

    private fun requestReceipt(receipt: JsonObject): JsonObject = buildJsonObject {
        put("receipt_id", receipt["receipt_id"] ?: JsonNull)
        put("operation", receipt["tool"] ?: JsonNull)
        put("target_sha", (receipt["execution_context"] as? JsonObject)?.get("commit_sha") ?: receipt["source_head_sha"] ?: JsonNull)
        put("response_status", if (receipt["success"] == JsonPrimitive(true)) "RESPONSE_ACCEPTED" else "RESPONSE_REJECTED_OR_UNOBSERVED")
        put("observed_at_ms", receipt["observed_at_ms"] ?: JsonNull)
        put("retry_count", receipt["previous_attempt_count"] ?: JsonPrimitive(0))
        val execution = receipt["execution"] as? JsonObject
        val api = (execution?.get("api_observations") as? JsonArray).orEmpty()
        put("api_observations", JsonArray(api.takeLast(8)))
        put("omitted_api_observation_preview_count", (api.size - 8).coerceAtLeast(0))
        put("omitted_api_observations", execution?.get("omitted_api_observations") ?: JsonNull)
        put("elapsed_ms", execution?.get("elapsed_ms") ?: JsonNull)
        put("error_code", receipt["error_code"] ?: JsonNull)
        put("result_sha256", receipt["source_result_sha256"] ?: receipt["result_sha256"] ?: JsonNull)
    }

    private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.array(key: String): List<JsonElement> = (get(key) as? JsonArray).orEmpty()
}
