package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Measured acceptance and call observations remain separate from inventory traversal and device tests. */
internal object GitHubIntegrationReport {
    fun stopReason(task: String, receipts: Map<String, JsonObject>, tools: List<AgentToolDefinition>, remainingToolCalls: Int? = null, checklist: JsonObject = GitHubTestChecklist.checkpoint(task, receipts, tools, remainingToolCalls)): JsonObject {
        val remaining = (checklist["stage_budget"] as? JsonObject)?.number("remaining_calls") ?: GitHubChecklistBudget.remaining(receipts, remainingToolCalls)
        val verificationReserve = (checklist["stage_budget"] as? JsonObject)?.number("verification_reserve") ?: 0
        val cleanupReserve = (checklist["stage_budget"] as? JsonObject)?.number("cleanup_reserve") ?: GitHubChecklistBudget.cleanupReserve(receipts)
        val capabilities = checklist.array("capabilities")
        val catalog = checklist.getValue("authorized_catalog") as JsonObject
        val fixtures = checklist.array("fixtures")
        val requirements = checklist.array("requirements")
        val integration = GitHubTestChecklist.integration(task)
        val catalogRequested = integration || requirements.any { GitHubAcceptanceDiagnostics.category(it.text("requirement")) == "AUTHORIZED_CATALOG" }
        val openFixtures = fixtures.filter { it["final_state_verified"] != JsonPrimitive(true) }
        val cleanupStoppedBeforeDispatch = openFixtures.isNotEmpty() && openFixtures.all { it["cleanup_dispatched"] == JsonPrimitive(false) }
        val pending = GitHubTestChecklist.pendingPages(receipts)
        // A retained, request-bound checklist already records the accepted scope.
        // Re-parsing "all tools" can turn a bounded conformance run into a full traversal.
        val recordedMode = (checklist["pagination_resume"] as? JsonObject)?.text("mode")
            ?.takeIf {
                checklist["schema"] == JsonPrimitive("github.test-checklist.v3") &&
                    checklist["request_digest"] == JsonPrimitive(GitHubEvidenceBook.digest(task))
            }
        val exhaustiveInventory = when (recordedMode) {
            "COMPLETE_INVENTORY_REQUESTED" -> true
            "BOUNDED_CONFORMANCE", "BOUNDED_SMOKE_SAMPLE" -> false
            else -> GitHubChecklistScope.exhaustive(task)
        }
        val unmet = capabilities.filter { it["required"] != JsonPrimitive(false) && it.text("status") !in setOf("PASSED", "RECOVERED", "OUT_OF_SCOPE", "NOT_REQUESTED") }
        val blockers = unmet.groupingBy { it.text("blocker_code").ifBlank { "BLOCKER_DETAIL_NOT_RECORDED" } }.eachCount()
        val graphSharingBlocked = unmet.any { it.text("configuration_blocker") == GatewayGraphSharing.BLOCKER_CODE }
        val graphInputs = unmet.count { it.text("id").startsWith("repository_graph:") && it.text("blocker_code") in GitHubSelfTestPrerequisites.graphInputBlockerCodes }
        val gatewayReads = unmet.count { it.text("repository_graph_observation") == "GATEWAY_REQUIRED" }
        val unindexedGraphInputs = unmet.count { it.text("repository_graph_observation") == "NOT_INDEXED" }
        val missingGraphInputs = graphInputs - unindexedGraphInputs - gatewayReads
        val otherRepositoryInputs = unmet.count { !it.text("id").startsWith("repository_graph:") && it.text("blocker_code") == "REPOSITORY_INPUT_REQUIRED" }
        val schedule = GitHubChecklistSchedule.current(checklist["execution_plan"] as? JsonObject, receipts)
            ?.takeIf { GitHubChecklistSchedule.budgetMatches(it, remaining, verificationReserve, GitHubChecklistBudget.cleanupReserve(receipts)) }
        val admissions = schedule?.array("candidates").orEmpty()
        val admitted = admissions.count { it.text("admission") == "READY" }
        val discoverySelected = admissions.any { it["discovery_selected"] == JsonPrimitive(true) }
        val admissionReasons = admissions.filter { it.text("admission") != "READY" }.groupingBy { it.text("admission") }.eachCount()
        val deadlineReached = (checklist["stage_budget"] as? JsonObject)?.text("stop_reason") == "ACCEPTED_TASK_DEADLINE_REACHED"
        val conformance = checklist["conformance_report"] as? JsonObject
        val revision = conformance?.get("revision_state") as? JsonObject
        val source = checklist["suite_source"] as? JsonObject
        val qualified = GitHubTestChecklist.conformanceComplete(checklist, GitHubEvidenceBook.digest(task))
        val reason = when {
            integration && revision?.get("state") == JsonPrimitive("INVALIDATED") -> "REVISION_CONTEXT_INVALIDATED" to revision.text("reason")
            integration && requirements.isNotEmpty() && requirements.all { it.text("acceptance_state") == "PASS" } && !qualified ->
                "CAPABILITY_CONFORMANCE_INCOMPLETE" to when {
                    revision != null && revision["qualification_eligible"] != JsonPrimitive(true) && revision.text("reason").isNotBlank() -> revision.text("reason")
                    conformance?.get("catalog_denominator_final") == JsonPrimitive(false) -> "The authorized operation inventory is provisional. Finish the version-bound catalog check before accepting coverage."
                    conformance?.array("per_operation_results")?.any { it["required"] == JsonPrimitive(true) && it.text("blocker_code") == "OPERATION_IDENTITY_REQUIRED" } == true ->
                        "A required operation lacks its exact tool contract or API version. Verify the operation identity at the selected revision before accepting coverage."
                    else -> "The authoritative matrix still contains unverified operation results, incomplete traversal or a provisional catalog denominator."
                }
            integration && requirements.isNotEmpty() && requirements.all { it.text("acceptance_state") == "PASS" } -> "ACCEPTANCE_COMPLETE" to "Every requested criterion and capability has qualifying evidence at the immutable suite revision."
            GitHubPendingApproval.snapshot(receipts).isNotEmpty() -> "WAITING_FOR_APPROVAL" to "The existing native Approve & Commit card must be resolved. Its exact patch, task identity and fixture are retained; another Continue does not approve the commit."
            deadlineReached -> "ACCEPTED_TASK_DEADLINE_REACHED" to "The accepted time window expired. Completed checks and the latest pagination receipt are saved."
            receipts.values.lastOrNull()?.get("error_code") == JsonPrimitive("COMBINED_BUDGET_EXHAUSTED") ->
                "COMBINED_BUDGET_EXHAUSTED" to "The shared Combined turn allowance blocked the next operation. Individual profile calls may remain. Completed checks and pending operations have been saved."
            remaining == 0 -> "TOOL_BUDGET_EXHAUSTED" to "The recorded authorized tool-call budget has no remaining calls. Resume requires a new authorized budget."
            cleanupStoppedBeforeDispatch -> "FIXTURE_CLEANUP_UNVERIFIED" to "GitHub cleanup stopped during preflight. The fixture still needs a guarded cleanup and a fresh absence check."
            openFixtures.isNotEmpty() -> "FIXTURE_CLEANUP_UNVERIFIED" to "An owned fixture has unverified final state or cleanup. Reconcile its retained mutation receipt before further writes."
            integration && source?.get("user_input_required") == JsonPrimitive(true) -> "PR_SELECTION_REQUIRED" to "Select one open pull request to test. The saved workspace was not substituted for the requested revision."
            admitted > 0 || discoverySelected -> "ADMISSIBLE_WORK_REMAINING" to "The retained plan has $admitted admitted candidate calls${if (discoverySelected) " and an exact schema-discovery call" else ""} within the current authorization and budget. Continue independent work before treating earlier operation failures as a stopping condition."
            remaining != null && verificationReserve > 0 && remaining <= verificationReserve + cleanupReserve -> "VERIFICATION_RESERVE_REACHED" to "The remaining $remaining calls include $verificationReserve reserved for actionable proof and $cleanupReserve for owned cleanup. Continue those retained obligations within the accepted ceiling."
            "SCHEMA_AND_OPERATION_BUDGET_REQUIRED" in admissionReasons -> "SCHEMA_OPERATION_BUDGET_REQUIRED" to "The remaining acquisition allowance cannot fund an action schema and its dependent operation together. Their exact recipes remain saved; reserved verification and cleanup calls have not been spent on unusable discovery."
            admissions.isNotEmpty() -> "CANDIDATE_ADMISSION_BLOCKED" to "${admissions.size} planned calls remain unexecuted with explicit admission reasons: ${admissionReasons.entries.joinToString { "${it.key} (${it.value})" }}. Their exact recipes and discovery receipts remain retained."
            catalogRequested && GitHubAuthorizedCatalog.required(tools, receipts) && catalog["complete"] != JsonPrimitive(true) -> "AUTHORIZED_CATALOG_INCOMPLETE" to "Authorized discovery is ${catalog.text("status").lowercase()}; ${catalog.text("blocker").ifBlank { "the retained version-bound continuation must complete before the denominator is final" }}."
            graphSharingBlocked -> "CAPABILITY_PREREQUISITES_MISSING" to "${GatewayGraphSharing.BLOCKER_CODE}: ${GatewayGraphSharing.GUIDANCE}"
            capabilities.any { it.text("status") in setOf("FAILED", "PREFLIGHT_REJECTED") } -> "RECORDED_OPERATION_BLOCKERS" to "Unresolved operation errors remain. The exact error codes, resources and receipt IDs identify the recovery prerequisites."
            pending.isNotEmpty() && exhaustiveInventory -> "INVENTORY_CONTINUATION_BLOCKED" to "Requested inventory traversal has ${pending.size} unfinished exact recipes; no executable authorized continuation was selected."
            unmet.isNotEmpty() -> "CAPABILITY_PREREQUISITES_MISSING" to buildString {
                append("Required capabilities remain unverified. ")
                if ("CONTINUATION_REQUIRED" in blockers) append("For unfinished checks, restore the exact saved continuation and recheck access before proceeding. ")
                if ("AUTHORIZATION_REQUIRED" in blockers) append("Check the selected account's access to the blocked operations. ")
                if ("APPROVAL_REQUIRED" in blockers) append("Review the existing approval request before continuing those operations. ")
                if ("FIXTURE_APPROVAL_STATE_UNKNOWN" in blockers) append("The effective fixture approval mode needs to be verified. ")
                if ("FIXTURE_APPROVAL_MODE_REQUIRED" in blockers) append("${blockers.getValue("FIXTURE_APPROVAL_MODE_REQUIRED")} require the explicit fixture approval policy; no fixture mutation was started under the current policy. ")
                if ("OWNED_FIXTURE_REQUIRED" in blockers) append("${blockers.getValue("OWNED_FIXTURE_REQUIRED")} require a separately authorized disposable resource and verified cleanup lifecycle. ")
                if ("WORKFLOW_RUN_OR_JOB_REQUIRED" in blockers) append("${blockers.getValue("WORKFLOW_RUN_OR_JOB_REQUIRED")} need an observed workflow resource or executed job at the selected revision. ")
                if (otherRepositoryInputs > 0) append("$otherRepositoryInputs need authorized repository, ref or source inputs from the retained prerequisite plan. ")
                if (unindexedGraphInputs > 0) append("$unindexedGraphInputs require a graph index at the already observed selected revision; graph status is NOT_INDEXED. ")
                if (gatewayReads > 0) {
                    val subject = if (gatewayReads == 1) "One graph check requires" else "$gatewayReads graph checks require"
                    append("$subject an authorized Gateway. The phone cannot run those checks. ")
                }
                if (missingGraphInputs > 0) {
                    val subject = if (missingGraphInputs == 1) "One check requires" else "$missingGraphInputs checks require"
                    append("$subject the graph connection, revision or operation inputs listed in the saved prerequisites. ")
                }
                append("The retained prerequisite plan identifies the exact missing inputs. Unused budget does not grant approval or establish missing execution.")
            }
            else -> "ACCEPTANCE_EVIDENCE_MISSING" to "API observations are retained, but one or more independent acceptance criteria lack qualifying execution or identity evidence."
        }
        return buildJsonObject {
            put("code", reason.first)
            val preparation = checklist["preparation"] as? JsonObject
            val readyReads = preparation?.takeIf {
                it.text("schema") == "github.integration-preparation.v1" && it.text("status") == "BOUNDED_READS_PREPARED" && it.array("ready_reads").isNotEmpty()
            }?.number("ready_read_count") ?: 0
            // Unavailable fixture or workflow inputs need not suspend unrelated
            // reads. Never override a newer schedule (including a rejected one).
            val readPlan = preparation?.takeIf {
                reason.first == "CAPABILITY_PREREQUISITES_MISSING" &&
                    !graphSharingBlocked &&
                    it.text("schema") == "github.integration-preparation.v1" &&
                    it.text("request_digest") == GitHubEvidenceBook.digest(task) &&
                    (it["budget"] as? JsonObject)?.get("acquisition_allowed") == JsonPrimitive(true)
            }
            val independentReads = if (readPlan != null && readyReads > 0 && checklist["execution_plan"] == null) {
                readPlan.array("ready_reads").count { read ->
                    val args = read["arguments"] as? JsonObject ?: return@count false
                    val name = read.text("tool")
                    val tool = tools.singleOrNull { it.name == name && it.modelVisible } ?: return@count false
                    read["plan_only"] == JsonPrimitive(true) &&
                        GitHubAuthorizationBoundary.isReplayableRead(name, args) &&
                        !GitHubAuthorizationBoundary.isBranchSelection(name, args) &&
                        !GitHubTransportRecovery.exhaustedRead(receipts.values, name, args) &&
                        ToolArgumentValidator.errors(args, tool.inputSchema).isEmpty() &&
                        unmet.any { row ->
                            val next = row["next_call"] as? JsonObject
                            row["required"] == JsonPrimitive(true) &&
                                row.text("status") == "UNTESTED" &&
                                row.text("applicability") == "READY_UNTESTED" &&
                                row.text("blocker_code") == "EXECUTION_NOT_EXERCISED" &&
                                row.text("fixture_state") == "NOT_APPLICABLE" &&
                                next?.text("tool") == name &&
                                next["arguments"] == args
                        }
                }
            } else {
                0
            }
            // An active index job suppresses competing graph calls. A new user
            // continuation can still observe the existing job once, on its own connection.
            val emptyPlan = schedule != null &&
                schedule["acquisition_allowed"] == JsonPrimitive(true) &&
                schedule["candidate_count"] == JsonPrimitive(0) &&
                schedule["admitted_candidate_count"] == JsonPrimitive(0) &&
                schedule["blocked_candidate_count"] == JsonPrimitive(0) &&
                schedule["candidates"] == JsonArray(emptyList()) &&
                "next_call" !in schedule
            val graphStatus = readPlan != null &&
                (checklist["execution_plan"] == null || emptyPlan) &&
                readPlan.text("status") in setOf("PREREQUISITES_REQUIRED", "BOUNDED_READS_PREPARED") &&
                unmet.any { it["required"] == JsonPrimitive(true) && it.text("id").startsWith("repository_graph:") && it.text("blocker_code") == "CONTINUATION_REQUIRED" } &&
                GitHubSelfTestGraph.statusForSavedIndex(tools, receipts.values.toList(), "continuation-preview")?.let {
                    GitHubAuthorizationBoundary.isReplayableRead(it.name, it.arguments) && !GitHubTransportRecovery.exhaustedRead(receipts.values, it.name, it.arguments)
                } == true
            val candidates = when {
                reason.first == "RECORDED_OPERATION_BLOCKERS" -> readyReads
                graphStatus -> independentReads + 1
                else -> independentReads
            }
            val actionable = (schedule == null || graphStatus) && candidates > 0 && remaining != null && remaining > verificationReserve + cleanupReserve
            if (actionable) put("independent_read_candidates", candidates)
            val detail = when {
                !actionable -> reason.second
                graphStatus -> "${reason.second} Continue to recheck the saved indexing job on its original connection. Do not launch another index."
                else -> "${reason.second} The retained preparation lists $candidates candidate reads. Resume from its issued read recipes after rechecking current permissions and remaining allowance."
            }
            put("detail", detail)
            if (reason.first == "REVISION_CONTEXT_INVALIDATED") {
                revision?.get("conflict_reason_codes")?.let { put("revision_conflict_reason_codes", it) }
                (revision?.get("conflicts") as? JsonArray)?.let { put("revision_conflict_count", it.size) }
            }
            if (reason.first == "AUTHORIZED_CATALOG_INCOMPLETE") {
                put("blocker", catalog["blocker"] ?: JsonPrimitive("CATALOG_INCOMPLETE"))
                put("affected_contracts", catalog["requested_contract_changes"] ?: JsonArray(emptyList()))
            }
            put(
                "recovery_action",
                when (reason.first) {
                    "REVISION_CONTEXT_INVALIDATED" -> "CLEANUP_THEN_START_NEW_REVISION_LOCKED_SUITE"
                    "PR_SELECTION_REQUIRED" -> "SELECT_PULL_REQUEST"
                    "CAPABILITY_CONFORMANCE_INCOMPLETE" -> "RESOLVE_AUTHORITATIVE_CONFORMANCE_GAPS"
                    "ADMISSIBLE_WORK_REMAINING" -> "EXECUTE_ADMITTED_INDEPENDENT_LANES"
                    "CANDIDATE_ADMISSION_BLOCKED" -> "RESTORE_CANDIDATE_TOOL_ADMISSION"
                    "AUTHORIZED_CATALOG_INCOMPLETE" -> if (catalog.text("blocker") == "CATALOG_CONTRACT_CHANGED") {
                        "RECONCILE_CATALOG_CONTRACTS"
                    } else if (catalog["continuation_call"] is JsonObject) {
                        "RESUME_ISSUED_CATALOG_CONTINUATION"
                    } else {
                        "RECONCILE_CATALOG_SNAPSHOT"
                    }
                    "ACCEPTED_TASK_DEADLINE_REACHED" -> "AUTHORIZE_NEW_TIME_WINDOW"
                    "COMBINED_BUDGET_EXHAUSTED" -> "REVIEW_SHARED_COMBINED_ALLOWANCE"
                    "WAITING_FOR_APPROVAL" -> "RESOLVE_BOUND_APPROVAL"
                    "FIXTURE_CLEANUP_UNVERIFIED" -> if (cleanupStoppedBeforeDispatch) "RECHECK_OWNED_FIXTURE_PREFLIGHT" else "RECONCILE_OWNED_FIXTURE"
                    "TOOL_BUDGET_EXHAUSTED", "VERIFICATION_RESERVE_REACHED" -> "REVIEW_REMAINING_SCOPE_AND_BUDGET"
                    "CAPABILITY_PREREQUISITES_MISSING" -> when {
                        graphSharingBlocked -> GatewayGraphSharing.REPAIR_ACTION
                        actionable -> "RESUME_UNVERIFIED_REQUIREMENTS"
                        else -> "RESOLVE_CAPABILITY_PREREQUISITE"
                    }
                    "RECORDED_OPERATION_BLOCKERS" -> if (actionable) "RESUME_UNVERIFIED_REQUIREMENTS" else "RESOLVE_CAPABILITY_PREREQUISITE"
                    "ACCEPTANCE_COMPLETE" -> "NONE"
                    else -> "RESUME_UNVERIFIED_REQUIREMENTS"
                }
            )
            remaining?.let { put("remaining_tool_calls", it) }
            put("budget_exhausted", remaining == 0)
            put("pending_continuations", pending.size)
            put("pending_local_fragments", pending.count { (it["arguments"] as? JsonObject)?.containsKey("view_cursor") == true })
            put("pending_remote_continuations", pending.count { (it["arguments"] as? JsonObject)?.containsKey("view_cursor") != true })
            put("exhaustive_inventory_required", exhaustiveInventory)
            put("required_capability_blocker_counts", buildJsonObject { blockers.forEach { (code, count) -> put(code, count) } })
            if (reason.first in setOf("RECORDED_OPERATION_BLOCKERS", "CAPABILITY_PREREQUISITES_MISSING")) {
                put(
                    "blocking_capabilities",
                    JsonArray(
                        unmet.take(12).map { row ->
                            JsonObject(row.filterKeys { it in setOf("id", "blocker_code", "receipt_ids", "next_action") })
                        }
                    )
                )
            }
            if (graphInputs > 0) put("graph_input_blocked_count", graphInputs)
            if (gatewayReads > 0) put("gateway_graph_required_count", gatewayReads)
            put("receipt_count", receipts.size)
            put(
                "admission_snapshot",
                buildJsonObject {
                    put("schema", "github.conformance-admission.v1")
                    put("receipt_set_digest", GitHubChecklistSchedule.receiptSetDigest(receipts))
                    put("receipt_set_digest_scheme", GitHubReceiptLedger.DIGEST_SCHEME)
                    put("remaining_tool_calls_known", remaining != null)
                    put("remaining_tool_calls", remaining?.let(::JsonPrimitive) ?: JsonNull)
                    put("cleanup_reserve", cleanupReserve)
                    put("verification_reserve", verificationReserve)
                    put("plan_current", schedule != null)
                    put("all_remaining_lanes_blocked", schedule?.let { JsonPrimitive(it["next_call"] == null && admitted == 0 && !discoverySelected) } ?: JsonNull)
                    schedule?.let { plan ->
                        listOf("acquisition_allowed", "selection_reason", "admitted_candidate_count", "blocked_candidate_count", "pending_ready_count", "pending_expired_count", "next_page_expiry_ms", "observed_authorized_reads", "observed_discovery_calls", "selection_budget").forEach { key -> plan[key]?.let { put(key, it) } }
                        plan["next_call"]?.let { put("selected_next_call", it) }
                    }
                    put("readiness_is_execution_proof", false)
                }
            )
            if (schedule != null) {
                put("candidate_admissions", JsonArray(admissions))
                put("admitted_candidate_count", admitted)
                put("blocked_candidate_count", admissions.size - admitted)
            }
        }
    }

    fun render(task: String, receipts: Map<String, JsonObject>, tools: List<AgentToolDefinition>, remainingToolCalls: Int? = null, stageBudget: JsonObject? = null, acceptedContract: JsonObject? = null, checkpoint: JsonObject = GitHubTestChecklist.checkpoint(task, receipts, tools, remainingToolCalls, stageBudget = stageBudget, acceptedContract = acceptedContract), concise: Boolean = false): String = buildString {
        val capabilities = checkpoint.array("capabilities")
        val criteria = checkpoint.array("requirements")
        val catalog = checkpoint["authorized_catalog"] as JsonObject
        val requiredCriteria = criteria.filter { it["required"] != JsonPrimitive(false) }
        val requiredCapabilities = capabilities.filter { it["required"] == JsonPrimitive(true) }
        val statuses = terminalStatuses(checkpoint, task)
        val detailsConsistent = conformanceDetailsConsistent(checkpoint, task, statuses)
        fun status(row: JsonObject) = statuses[row.text("id")] ?: row.text("status")
        val passedCapabilities = requiredCapabilities.filter { status(it) in setOf("PASSED", "RECOVERED") }
        val accepted = requiredCriteria.count { it.text("acceptance_state") == "PASS" }
        val conformance = checkpoint["conformance_report"] as? JsonObject
        val complete = requiredCriteria.isNotEmpty() &&
            accepted == requiredCriteria.size &&
            GitHubTestChecklist.conformanceComplete(checkpoint, GitHubEvidenceBook.digest(task))
        val activeNames = tools.filter { it.modelVisible && (it.name.substringBefore("__").startsWith("github_") || it.name.isGatewayRepositoryTool()) }.map { it.name }.toSet()
        val activeFamilies = activeNames.map { it.githubOperationFamily() }.toSet()
        val observations = receipts.values.filter { it["trusted"] == JsonPrimitive(true) && it["verification_eligible"] != JsonPrimitive(false) }
        val exercisedNames = observations.filter { GitHubEvidenceOrigin.of(it) == "LIVE" }.map { it.text("tool") }.toSet().intersect(activeNames)
        val exercisedFamilies = exercisedNames.map { it.githubOperationFamily() }.toSet()
        val outcomes = capabilities.filter { it.text("id").substringBefore(':') in activeFamilies }.groupBy { it.text("id").substringBefore(':') }.mapValues { (_, rows) ->
            when {
                rows.all { status(it) in setOf("OUT_OF_SCOPE", "NOT_REQUESTED", "SKIPPED_UNSAFE") } -> "OUT_OF_SCOPE"
                rows.any { status(it) in setOf("FAILED", "CLEANUP_FAILED") } -> "FAILED"
                rows.all { status(it) in setOf("PASSED", "RECOVERED", "OUT_OF_SCOPE", "NOT_REQUESTED", "SKIPPED_UNSAFE") } -> "PASSED"
                rows.any { status(it) in setOf("PASSED", "RECOVERED") } -> "PARTIAL"
                else -> "BLOCKED"
            }
        }
        val budget = checkpoint["stage_budget"] as JsonObject
        val stop = stopReason(task, receipts, tools, budget.number("remaining_calls"), checkpoint)
        appendIndexStatus(checkpoint)
        if (concise && !complete) {
            appendCompact(checkpoint, receipts, stop, statuses, detailsConsistent)
            return@buildString
        }
        if (detailsConsistent) appendStatusSummary(checkpoint) else appendUnqualifiedDetails()
        append(GitHubAcceptanceReportDiagnostics.qualificationNote(checkpoint))
        append("**Task outcome: ${outcomeLabel(taskOutcome(stop))}.** $accepted/${requiredCriteria.size} required task criteria verified. ")
        append("${passedCapabilities.size}/${requiredCapabilities.size} required API capabilities verified; ${capabilities.size - requiredCapabilities.size} capability rows are excluded from that denominator. Task criteria and API capabilities are independent counts.\n\n")
        if (checkpoint["coverage_scope"] == JsonPrimitive("REPRESENTATIVE_SAMPLE_WITH_FULL_CATALOG_INVENTORY")) {
            append("**Accepted scope: representative read-only sample.** This result applies to the operations selected before execution. The full authorized catalog remains visible, and unselected capabilities are not claimed as tested or fully conformant.\n\n")
        }
        if (detailsConsistent) {
            appendConformance(checkpoint)
            appendHealthDimensions(checkpoint, receipts)
        }
        appendObservedCheckFailures(receipts)
        appendOwnerSteps(checkpoint, receipts, statuses)
        appendPreflightPlan(checkpoint)
        val qualification = GitHubQualificationSummary.snapshot(task, JsonArray(capabilities))
        append("**Qualification scope: ${qualification.text("scope_label")}.** ")
        append("${passedCapabilities.size} required capabilities qualify under the authoritative result above; ${requiredCapabilities.size - passedCapabilities.size} remain unqualified, and ${qualification.text("excluded")} are excluded. ")
        append("Remaining capabilities retain their exact prerequisites below. Scope does not grant additional permissions or prove current device execution.\n\n")
        if (detailsConsistent) {
            val capabilityStates = GitHubQualificationSummary.capabilityStates(
                JsonArray(capabilities.map { row -> JsonObject(row + mapOf("status" to JsonPrimitive(status(row)), "acceptance_state" to JsonPrimitive(if (status(row) in setOf("PASSED", "RECOVERED")) "PASS" else "UNVERIFIED"))) })
            )
            append("Capability observations: ${capabilityStates.text("catalog_rows_available")} catalog rows available; ${capabilityStates.text("attempted")} attempted. ")
            append("Terminal states: ${capabilityStates.text("verified")} verified, ${capabilityStates.text("policy_skipped")} excluded by scope or policy, ${capabilityStates.text("prerequisite_blocked")} blocked by prerequisites, ${capabilityStates.text("execution_failed")} failed, and ${capabilityStates.text("not_verified")} not yet verified. Attempts overlap these terminal states; an available schema or a prerequisite blocker is not an independently confirmed bug.\n\n")
        }
        if (!complete) {
            val failed = requiredCapabilities.filter { status(it) in setOf("FAILED", "CLEANUP_FAILED") }
            if (failed.isNotEmpty()) append("**Failed operations** · ").append(failed.joinToString(", ") { safe(it.text("id")) }).append(".\n\n")
            append("**${stop.text("code")}**: ${safe(stop.text("detail"))}\n\n")
        }
        if (!complete) append("**Next action** · ${safe(nextAction(checkpoint, stop))}\n\n")
        append("### Verification details\n\n")
        append("Of the passed required capabilities, ${passedCapabilities.count { it["live_verified"] == JsonPrimitive(true) }} have live response evidence and ${passedCapabilities.count { it["live_verified"] != JsonPrimitive(true) }} qualify only the recorded response scope. Cached or local acceptance does not establish live transport or application/device execution.\n\n")
        append("${exercisedFamilies.size}/${activeFamilies.size} known authorized GitHub operation families have live observations. ")
        append("${exercisedNames.size}/${activeNames.size} known authorized GitHub tools have live observations; these counts retain exact tool names. ")
        append(if (catalog["denominator_final"] == JsonPrimitive(true)) "The authorized catalog is complete.\n\n" else "The all-tools denominator remains provisional until authorized catalog discovery is exhausted.\n\n")
        append("Discovery: ${catalog.text("discovery_calls_succeeded")}/${catalog.text("discovery_calls_observed")} retained calls succeeded; ${catalog.text("inventory_pages_verified")} version-bound pages verified. ")
        append("${catalog.text("observed_tool_count")} authorized tool names observed, including ${catalog.text("observed_github_tool_count")} GitHub tools. Inventory discovery does not establish tool execution or operation verification.\n\n")
        append("### Tool family outcomes\n\n| Outcome | Families | Meaning |\n| --- | ---: | --- |\n")
        linkedMapOf(
            "PASSED" to "Every requested action in this operation family has a qualifying response; execution scope is recorded per capability.",
            "FAILED" to "A dispatched operation has an unresolved failure.",
            "PARTIAL" to "Some requested actions passed; other actions remain unverified.",
            "BLOCKED" to "No qualifying coverage yet; prerequisites, authorization or preflight validation prevent acceptance.",
            "OUT_OF_SCOPE" to "Every action is excluded by the selected repository or explicit read-only scope."
        ).forEach { (state, meaning) -> append("| $state | ${outcomes.values.count { it == state }} | $meaning |\n") }
        val dispatched = observations.count { it["dispatched"] == JsonPrimitive(true) }
        val requests = observations.mapNotNull { it["execution"] as? JsonObject }
        val reads = requests.mapNotNull { it.number("read_requests") }.takeIf { it.isNotEmpty() }?.sum()?.toString() ?: "unknown"
        val writes = requests.mapNotNull { it.number("mutation_requests") }.takeIf { it.isNotEmpty() }?.sum()?.toString() ?: "unknown"
        append("\nRecorded tool receipts: ${observations.size}; dispatched tool calls: $dispatched; recorded HTTP reads: $reads; mutation requests: $writes. Missing transport counters are unknown, not measured zero. Repeated pages increase calls, not the number of operation families exercised.\n")
        val kinds = observations.groupingBy(GitHubExecutionLedger::observationKind).eachCount()
        append("\n| Recorded outcome | Count |\n| --- | ---: |\n")
        GitHubExecutionLedger.ObservationKind.entries.forEach { kind -> append("| ${kind.name} | ${kinds.getOrDefault(kind, 0)} |\n") }
        append("\nThese categories separate remote responses, completed mutations, saved/cache results, suppressed duplicates and pending approval. A successful local tool response is not proof that a remote write occurred.\n")
        append("\n### Independent acceptance criteria\n\n| Criterion | Result | Evidence / remaining prerequisite |\n| --- | --- | --- |\n")
        criteria.forEach { row -> append("| ${safe(row.text("requirement"))} | ${row.text("acceptance_state")} | ${safe(row.text("acceptance"))} ${ids(row["evidence_receipt_ids"] as? JsonArray)} |\n") }
        val actionSummaries = criteria.mapNotNull(GitHubIssueRemediation::actionSummary)
        if (actionSummaries.isNotEmpty()) {
            append("\n### Issue actions and outstanding work\n\n")
            actionSummaries.forEach { append("- ${safe(it)}\n") }
        }
        val repairVerification = criteria.mapNotNull { it["repair_verification"] as? JsonObject }
        if (repairVerification.isNotEmpty()) {
            append("\n### Repair verification by installed version\n\n| Issue | Independently observed stages |\n| --- | --- |\n")
            repairVerification.forEach { row -> append("| #${row.text("issue_number")} | ${safe(GitHubRepairVerificationLedger.summary(row))} |\n") }
        }
        if (GitHubChecklistScope.supportedFixturePlan(task)) {
            append("\nThis run uses the supported fixture test matrix. Operations outside the preset remain untested.\n")
        } else if (requiredCapabilities.any { it.text("blocker_code") == "OWNED_FIXTURE_REQUIRED" }) {
            append("\nUse the Test GitHub integration workflow preset to run the supported fixture matrix. Broader coverage requires additional authorized disposable resources and verified cleanup.\n")
        }
        appendPrerequisites(checkpoint)
        append("\n### Issues and exact observations\n\n")
        val operations = GitHubTaskCoverage.rows(receipts)
        if (operations.isNotEmpty()) {
            append("| Observed operation | Exact resource | Successful / failed observations | Receipts |\n| --- | --- | --- | --- |\n")
            operations.sortedByDescending { it.number("failed_observations") ?: 0 }.take(12).forEach { row ->
                val resource = listOf("job_id", "run_id", "workflow_id", "pull_number", "issue_number", "artifact_id", "branch", "commit_sha").mapNotNull { key -> row.text(key).takeIf { it.isNotBlank() && it != "null" }?.let { "$key=$it" } }.joinToString(", ")
                append("| ${safe(row.text("tool"))} / ${safe(row.text("action"))} | ${safe(resource.ifBlank { "not recorded" })} | ${row.text("successful_observations")} / ${row.text("failed_observations")} | ${ids(row["receipt_ids"] as? JsonArray)} |\n")
            }
            if (operations.size > 12) append("\nShowing 12 of ${operations.size} observed operation groups, with failures first; ${operations.size - 12} additional groups remain in the retained evidence.\n")
            append("\nFile reads establish source inspection. Existing CI observations do not establish a newly executed app or device test.\n\n")
        }
        val terminalRows = conformance?.array("per_operation_results").orEmpty().associateBy { it.text("operation") }
        val problems = capabilities.filter { status(it) !in setOf("PASSED", "RECOVERED", "OUT_OF_SCOPE", "NOT_REQUESTED", "SKIPPED_UNSAFE") }
        if (problems.isEmpty()) {
            append("No unresolved capability errors are recorded. Independent acceptance and inventory coverage still apply.\n")
        } else {
            append("| Capability | Outcome | Receipt / prerequisite |\n| --- | --- | --- |\n")
            problems.take(12).forEach { row -> append("| ${safe(row.text("id"))} | ${status(row)} | ${ids(row["receipt_ids"] as? JsonArray)} ${safe(terminalRows[row.text("id")]?.text("prerequisite") ?: row.text("next_action"))} |\n") }
            if (problems.size > 12) append("\nShowing 12 of ${problems.size} unresolved capability rows; all ${problems.size} are included in the prerequisite groups above and the retained checklist.\n")
        }
        val failed = observations.filter { it["success"] != JsonPrimitive(true) }
        failed.takeLast(8).forEach { receipt ->
            val args = receipt["arguments"] as? JsonObject
            val resource = listOf("job_id", "run_id", "workflow_id", "pull_number", "issue_number", "branch", "path").mapNotNull { key -> args?.text(key)?.takeIf(String::isNotBlank)?.let { "$key=$it" } }.joinToString(", ")
            append("\n- ${safe(receipt.text("receipt_id"))}: ${safe(receipt.text("tool"))} ${safe(args?.text("action").orEmpty())}; ${safe(resource.ifBlank { "resource not recorded" })}; ${safe(receipt.text("error_code"))}.\n")
        }
        if (failed.size > 8) append("\nShowing the latest 8 of ${failed.size} unsuccessful receipts; ${failed.size - 8} earlier receipts remain in the retained evidence.\n")
        append("\n### Fixture cleanup\n\n")
        val fixtures = checkpoint.array("fixtures")
        if (fixtures.isEmpty()) append("No owned disposable fixture lifecycle is verified. Write capabilities keep their explicit prerequisites.\n")
        fixtures.forEach { fixture -> append("- ${safe(fixture.text("branch"))}: ownership ${fixture.text("ownership_verified")}; cleanup ${safe(fixture.text("cleanup_status"))}; creation ${safe(fixture.text("creation_receipt"))}; cleanup receipt ${safe(fixture.text("cleanup_receipt").ifBlank { "missing" })}.\n") }
        append("\nCleanup removes the disposable resource only when verified; retained API receipts and remote audit history remain evidence of the test.\n")
        append("\n### Build, source and evidence classes\n\n")
        val binding = checkpoint["runtime_binding"] as JsonObject
        val runtime = binding["runtime_identity"] as JsonObject
        append("| Identity | Observed value |\n| --- | --- |\n")
        append("| Running app | ${safe(runtime.text("application_id"))} ${safe(runtime.text("version_name"))} (${safe(runtime.text("version_code"))}), ${safe(runtime.text("build_type"))} |\n")
        append("| App source commit | ${safe(runtime.text("app_source_sha"))} |\n")
        append("| Target repository revision | ${safe(binding.text("repository_revision").ifBlank { "unverified for this running build" })} |\n")
        append("| Current device execution | NOT_TESTED; process/build metadata is not a device execution test |\n")
        val device = runtime["device_environment"] as? JsonObject
        device?.let { append("| Runtime device metadata | ${safe(it.text("manufacturer"))} ${safe(it.text("model"))}, device=${safe(it.text("device"))}, SDK=${it.text("sdk_int")} |\n") }
        append("\n${safe(binding.text("reason"))}\n\n| Evidence class | Receipts | Scope |\n| --- | ---: | --- |\n")
        val classes = checkpoint["evidence_classes"] as JsonObject
        for (name in listOf("LIVE_ACCOUNT", "CACHED_OR_LOCAL", "MOCKED", "HISTORICAL_CI_OBSERVATION", "APP_GATEWAY", "PHONE_REPOSITORY_MAP", "CURRENT_DEVICE_EXECUTION")) {
            // A checkpoint of an earlier version has no separate count for the phone map.
            val value = classes[name] as? JsonObject ?: continue
            append("| $name | ${value.text("count")} | ${if (name == "HISTORICAL_CI_OBSERVATION") "Observed remote CI; does not establish a newly executed app/device test" else value.text("status").ifBlank { "${ids(value["receipt_ids"] as? JsonArray)}" }} |\n")
        }
        append("\n### Repository inventory and stop reason\n\n")
        checkpoint.array("inventory_coverage").forEach { row ->
            append("- ${safe(row.text("tool"))}/${safe(row.text("operation"))}: ${safe(GitHubTestChecklist.inventorySummary(row))}.")
            if (row["fits_remaining_call_budget"] == JsonPrimitive(false) || (row.number("minimum_remaining_page_calls") ?: 0) > GitHubTestChecklist.UNREQUESTED_INVENTORY_PAGES) {
                append(" At least ${row.text("minimum_remaining_page_calls")} more page calls are needed for this inventory alone. Preserve the unfinished scope across allowances. Paging stops after a sample when the rest cannot fit; name a branch, commit or date range to collect it completely.")
            }
            append("\n")
        }
        if (complete) append("\n**${stop.text("code")}**: ${safe(stop.text("detail"))}\n")
        if ((stop.number("pending_continuations") ?: 0) > 0) {
            append("\nRetained continuation recipes: ${stop.text("pending_continuations")}. Further reads retain the task's scope, authorization and remaining budget.\n")
            append("${stop.text("pending_local_fragments")} local response fragments and ${stop.text("pending_remote_continuations")} remote continuation recipes remain. ")
            append(if (stop["exhaustive_inventory_required"] == JsonPrimitive(true)) "The request requires complete inventory traversal.\n" else "A retained remote inventory page alone is not a missing tool execution; resource prerequisites and fixture approval remain separate requirements.\n")
            appendPendingReads(checkpoint)
        }
        append("\n${budgetSummary(budget, receipts)} ${budget.text("limit_rule")} Elapsed run time is not inferred from tool counts. The checkpoint preserves unmet criteria, exact continuation recipes, fixture state and receipt IDs for resumption.\n")
        append("\n**Overall integration health: Not measured.** API response acceptance, traversal completeness, new CI execution and current-device tests are independent.\n")
    }

    /** A prepared read is a reason to offer an explicit replan, never a dispatch grant. */
    fun resumableReads(stop: JsonObject): Boolean {
        if (stop.text("code") != "CAPABILITY_PREREQUISITES_MISSING" ||
            stop.text("recovery_action") != "RESUME_UNVERIFIED_REQUIREMENTS" ||
            stop["budget_exhausted"] != JsonPrimitive(false)
        ) {
            return false
        }
        val admission = stop["admission_snapshot"] as? JsonObject ?: return false
        fun count(row: JsonObject, key: String) = (row[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it >= 0 }
        val remaining = count(admission, "remaining_tool_calls") ?: return false
        val cleanup = count(admission, "cleanup_reserve") ?: return false
        val verification = count(admission, "verification_reserve") ?: return false
        return admission["schema"] == JsonPrimitive("github.conformance-admission.v1") &&
            (
                admission["plan_current"] == JsonPrimitive(false) ||
                    (
                        admission["plan_current"] == JsonPrimitive(true) &&
                            admission["acquisition_allowed"] == JsonPrimitive(true) &&
                            admission["admitted_candidate_count"] == JsonPrimitive(0) &&
                            admission["blocked_candidate_count"] == JsonPrimitive(0) &&
                            "selected_next_call" !in admission
                        )
                ) &&
            admission["remaining_tool_calls_known"] == JsonPrimitive(true) &&
            stop["remaining_tool_calls"] == JsonPrimitive(remaining) &&
            remaining.toLong() > cleanup.toLong() + verification &&
            (count(stop, "independent_read_candidates") ?: 0) > 0
    }

    /** The displayed outcome follows the same stop decision as the persisted testing verdict. */
    fun taskOutcome(stop: JsonObject): String = when (stop.text("code")) {
        "ACCEPTANCE_COMPLETE" -> "COMPLETED"
        "WAITING_FOR_APPROVAL" -> "WAITING_FOR_APPROVAL"
        "CANDIDATE_ADMISSION_BLOCKED", "AUTHORIZED_CATALOG_INCOMPLETE", "INVENTORY_CONTINUATION_BLOCKED",
        "FIXTURE_CLEANUP_UNVERIFIED", "RECORDED_OPERATION_BLOCKERS", "CAPABILITY_CONFORMANCE_INCOMPLETE" -> "BLOCKED"
        "CAPABILITY_PREREQUISITES_MISSING" -> if (resumableReads(stop)) "PARTIAL" else "BLOCKED"
        "REVISION_CONTEXT_INVALIDATED" -> "INCONCLUSIVE"
        else -> "PARTIAL"
    }

    fun preferCompact(task: String): Boolean = !Regex("(?i)\\b(?:detailed|full|complete|all)\\s+(?:report|results|receipts|coverage)\\b").containsMatchIn(task)

    private fun outcomeLabel(outcome: String): String = when (outcome) {
        "COMPLETED" -> "acceptance verified"
        "WAITING_FOR_APPROVAL" -> "waiting for approval; partial coverage retained"
        "BLOCKED" -> "blocked; partial coverage retained"
        "INCONCLUSIVE" -> "inconclusive; suite revision invalidated"
        else -> "partial verification"
    }

    private fun nextAction(checkpoint: JsonObject, stop: JsonObject): String = when (stop.text("recovery_action")) {
        "CLEANUP_THEN_START_NEW_REVISION_LOCKED_SUITE" -> "Reconcile and clean existing owned fixtures. Start a new suite after resolving the branch to one exact SHA; the invalidated run cannot acquire further coverage."
        "RESOLVE_AUTHORITATIVE_CONFORMANCE_GAPS" -> "Use the authoritative per-operation results to acquire the named identity, pagination, permission or cleanup evidence. Missing historical metadata requires a new revision-locked run."
        "AUTHORIZE_NEW_TIME_WINDOW" -> buildString {
            append("Send “${GitHubExecutionLimits.RENEWAL_EXAMPLE}” to authorize more time.")
            val read = (checkpoint["pagination_resume"] as? JsonObject)?.get("next_call") as? JsonObject
            read?.let {
                val args = it["arguments"] as? JsonObject
                append(" Saved read after renewal: ${it.text("tool")}")
                args?.text("action")?.takeIf(String::isNotBlank)?.let { action -> append(" / $action") }
                args?.number("page")?.let { page -> append(", page $page") }
                append(".")
            }
        }
        "RESOLVE_BOUND_APPROVAL" -> "Review the existing approval card for this task."
        GatewayGraphSharing.REPAIR_ACTION -> GatewayGraphSharing.GUIDANCE
        "RESTORE_CANDIDATE_TOOL_ADMISSION" -> buildString {
            val candidates = stop.array("candidate_admissions").filter { it.text("admission") != "READY" }
            val selected = candidates.take(3).joinToString("; ") {
                val action = (it["arguments"] as? JsonObject)?.text("action").orEmpty()
                it.text("tool").take(120) + action.takeIf(String::isNotBlank)?.let { value -> " / ${value.take(80)}" }.orEmpty() + " (${it.text("admission").take(100)})"
            }
            append(if (candidates.any { "SCHEMA_BUDGET" in it.text("admission") || "CONTEXT_BUDGET" in it.text("admission") }) "Restore context capacity for the saved operations' required tool schemas" else "Restore executable tools for the saved operations")
            if (selected.isNotBlank()) append(": $selected")
            if (candidates.size > 3) append("; ${candidates.size - 3} more retained")
            append(". Recheck tool admission before resuming; successful discovery alone has not made these operations executable.")
        }
        "RECONCILE_CATALOG_CONTRACTS", "RESUME_ISSUED_CATALOG_CONTINUATION", "RECONCILE_CATALOG_SNAPSHOT" ->
            "Refresh authorized tool discovery from the retained catalog checkpoint. Verify its current schemas before resuming the pending operations."
        "REVIEW_REMAINING_SCOPE_AND_BUDGET", "REVIEW_SHARED_COMBINED_ALLOWANCE" ->
            "Review the remaining scope and authorize any additional allowance before acquisition; retain the verification and cleanup reserve."
        "RECHECK_OWNED_FIXTURE_PREFLIGHT", "RECONCILE_OWNED_FIXTURE" ->
            "Reconcile the saved owned fixture and its exact cleanup prerequisites before further writes."
        "EXECUTE_ADMITTED_INDEPENDENT_LANES" ->
            "Continue the saved admitted operation under the current authorization and remaining budget. Revalidate its schema before dispatch."
        else -> {
            val required = checkpoint.array("capabilities").filter { it["required"] == JsonPrimitive(true) }.mapTo(mutableSetOf()) { it.text("id") }
            val groups = (checkpoint["preparation"] as? JsonObject)?.array("blockers").orEmpty()
            val blocked = groups.firstOrNull { group -> group.text("code") != "EXECUTION_NOT_EXERCISED" && group.strings("capability_ids").any(required::contains) }
            if (stop.text("recovery_action") == "RESUME_UNVERIFIED_REQUIREMENTS" && (stop.number("independent_read_candidates") ?: 0) > 0) {
                "Recheck access and resume the prepared reads. The blocked operations still need their listed prerequisites."
            } else if (stop.text("recovery_action") == "RESOLVE_CAPABILITY_PREREQUISITE" && (stop.number("gateway_graph_required_count") ?: 0) > 0) {
                "Run the remaining Gateway-only graph checks through an authorized Gateway on the same repository and revision. Completed phone checks are saved."
            } else {
                blocked?.strings("explanations")?.firstOrNull()
                    ?: "Revalidate the saved pending operation's authorization, executable tool schema and required inputs, then resume from the first unverified criterion."
            }
        }
    }

    private fun StringBuilder.appendIndexStatus(checkpoint: JsonObject) {
        val graph = checkpoint["graph_qualification"] as? JsonObject ?: return
        if (graph.text("map_source") != "gateway") return
        val state = graph.text("index_state")
        val action = when (state) {
            "QUEUED", "RUNNING" -> "Continue to check this saved job without starting another index."
            "PAUSED", "INTERRUPTED" -> "Resume the saved index on the Gateway, then continue the checks."
            "FAILED", "CANCELLED" -> "Review the saved indexing job on the Gateway before retrying."
            "COMPLETED" -> if (graph["graph_complete"] == JsonPrimitive(true)) "Full graph coverage was confirmed." else "Full graph coverage remains unverified."
            else -> return
        }
        val processed = graph.number("completed_files")
        val total = graph.number("total_files")
        val files = if (processed != null && total != null && processed in 0..total) " ($processed/$total files)" else ""
        append("**Gateway repository index** · " + state.lowercase() + "$files. $action This job processes files independently of AI generation.\n\n")
    }

    private const val MAX_LISTED_CHECKS = 10
    private val terminalStates = listOf("PASSED", "FAILED", "BLOCKED_PREREQUISITE", "NOT_AUTHORIZED", "SKIPPED_UNSAFE", "INCONCLUSIVE", "PARTIAL", "CLEANUP_FAILED")

    private fun StringBuilder.appendCompact(
        checkpoint: JsonObject,
        receipts: Map<String, JsonObject>,
        stop: JsonObject,
        statuses: Map<String, String>,
        detailsConsistent: Boolean
    ) {
        val capabilities = checkpoint.array("capabilities")
        val required = capabilities.filter { it["required"] == JsonPrimitive(true) }
        val criteria = checkpoint.array("requirements").filter { it["required"] != JsonPrimitive(false) }
        val passed = required.count { (statuses[it.text("id")] ?: it.text("status")) in setOf("PASSED", "RECOVERED") }
        val observations = receipts.values.filter { it["trusted"] == JsonPrimitive(true) && it["verification_eligible"] != JsonPrimitive(false) }
        val budget = checkpoint["stage_budget"] as JsonObject
        val catalog = checkpoint["authorized_catalog"] as JsonObject
        if (detailsConsistent) appendStatusSummary(checkpoint) else appendUnqualifiedDetails()
        append(GitHubAcceptanceReportDiagnostics.qualificationNote(checkpoint))
        append("**Task outcome: ${outcomeLabel(taskOutcome(stop))}.** ${criteria.count { it.text("acceptance_state") == "PASS" }}/${criteria.size} required task criteria verified. ")
        append("$passed/${required.size} required API capabilities verified; ${capabilities.size - required.size} capability rows are excluded from that denominator.\n\n")
        if (detailsConsistent) appendConformance(checkpoint)
        appendObservedCheckFailures(receipts)
        appendOwnerSteps(checkpoint, receipts, statuses)
        append("**${stop.text("code")}**: ${safe(stop.text("detail").take(1000))}\n\n")
        append("**Next action** · ${safe(nextAction(checkpoint, stop))}\n\n")
        append("### Verification details\n\n")
        val counts = required.groupingBy { row ->
            val terminal = statuses[row.text("id")]
            when {
                terminal != null -> terminal
                row.text("acceptance_state") == "PASS" -> "Passed"
                row.text("status") in setOf("FAILED", "PREFLIGHT_REJECTED") -> "Failed or rejected"
                row.text("status") in setOf("BLOCKED", "CONDITIONAL", "WAITING_FOR_APPROVAL") -> "Prerequisites or approval pending"
                else -> "Untested"
            }
        }.eachCount()
        append("| Required capability outcome | Count |\n| --- | ---: |\n")
        val states = if (statuses.isNotEmpty()) terminalStates else listOf("Passed", "Prerequisites or approval pending", "Untested", "Failed or rejected")
        states.forEach { append("| $it | ${counts.getOrDefault(it, 0)} |\n") }
        val requests = observations.mapNotNull { it["execution"] as? JsonObject }
        fun requestCount(key: String) = requests.mapNotNull { it.number(key) }.takeIf { it.isNotEmpty() }?.sum()?.toString() ?: "unknown"
        append("\nRecorded tool receipts: ${observations.size}; dispatched tool calls: ${observations.count { it["dispatched"] == JsonPrimitive(true) }}; recorded HTTP reads: ${requestCount("read_requests")}; mutation requests: ${requestCount("mutation_requests")}.\n")
        append("Discovery: ${catalog.text("discovery_calls_succeeded")}/${catalog.text("discovery_calls_observed")} retained calls succeeded; ${catalog.text("inventory_pages_verified")} version-bound pages verified. ")
        append(if (catalog["denominator_final"] == JsonPrimitive(true)) "The authorized catalog is complete.\n" else "The all-tools denominator remains provisional.\n")
        append("API responses, local schema discovery, inventory traversal and device execution have separate coverage. Unknown transport counts remain unknown. File reads establish source inspection.\n")
        val operations = GitHubTaskCoverage.rows(receipts).sortedByDescending { it.number("failed_observations") ?: 0 }
        if (operations.isNotEmpty()) {
            append("\n| Observed operation | Successful / failed | Recorded errors |\n| --- | ---: | --- |\n")
            operations.take(4).forEach { row ->
                append("| ${safe(row.text("tool"))} / ${safe(row.text("action"))} | ${row.text("successful_observations")} / ${row.text("failed_observations")} | ${safe(row.strings("error_codes").take(3).joinToString(", ").ifBlank { "None recorded" })} |\n")
            }
            if (operations.size > 4) append("\n${operations.size - 4} additional operation groups remain in the saved evidence.\n")
        }
        val groups = (checkpoint["preparation"] as? JsonObject)?.array("blockers").orEmpty()
        if (groups.isNotEmpty()) {
            append("\n### Remaining prerequisites\n\n| Prerequisite | Capabilities | Examples |\n| --- | ---: | --- |\n")
            groups.take(12).forEach { group ->
                val names = group.strings("capability_ids")
                append("| ${safe(group.text("code"))} | ${names.size} | ${safe(names.take(2).joinToString(", "))}${if (names.size > 2) " (+${names.size - 2} retained)" else ""} |\n")
            }
            if (groups.size > 12) append("\n${groups.size - 12} additional prerequisite groups remain in the saved checklist.\n")
        }
        append("\n### Repository inventory and stop reason\n\n")
        val inventories = checkpoint.array("inventory_coverage")
        inventories.take(4).forEach { row -> append("- ${safe(row.text("tool"))}/${safe(row.text("operation"))}: ${safe(GitHubTestChecklist.inventorySummary(row))}.\n") }
        if (inventories.size > 4) append("- ${inventories.size - 4} additional inventory observations remain saved.\n")
        append("${stop.text("pending_remote_continuations")} remote continuation recipes and ${stop.text("pending_local_fragments")} local response fragments remain.\n")
        if (stop["exhaustive_inventory_required"] == JsonPrimitive(false) && (stop.number("pending_remote_continuations") ?: 0) > 0) {
            append("This run samples pagination. A saved page can fall outside the sample. Only the required checks above count toward verification.\n")
        }
        appendPendingReads(checkpoint)
        append("${budgetSummary(budget, receipts)}\n")
        val binding = checkpoint["runtime_binding"] as? JsonObject
        val runtime = binding?.get("runtime_identity") as? JsonObject
        append("\nApp source: ${safe(runtime?.text("app_source_sha").orEmpty().ifBlank { "not recorded" })}. ")
        append("Observed repository revision: ${safe(binding?.text("repository_revision").orEmpty().ifBlank { "not verified" })}.\n")
        append("Fixture approval and verified cleanup remain required where applicable. Existing reads do not authorize writes.\n\n")
        append("The complete ${capabilities.size}-capability matrix, ${criteria.size} required task criteria, exact prerequisites and receipt IDs remain in the saved checklist and diagnostics. Request a detailed report to display them.\n\n")
        append("**Overall integration health: Not measured.** API coverage does not establish newly executed CI, current-device tests or Gateway execution.\n")
    }

    private fun terminalStatuses(checkpoint: JsonObject, task: String): Map<String, String> {
        if (!GitHubTestChecklist.integration(task) && !checkpoint.containsKey("conformance_report")) return emptyMap()
        val report = checkpoint["conformance_report"] as? JsonObject
        val matrix = report?.array("per_operation_results").orEmpty().groupBy { it.text("operation") }
        val excluded = checkpoint.array("capabilities").filter { it["required"] == JsonPrimitive(false) }.associate { row ->
            val id = row.text("id")
            val proof = matrix[id]?.singleOrNull()?.takeIf {
                it["required"] == JsonPrimitive(false) && it["terminal"] == JsonPrimitive(true)
            }
            id to (proof?.text("status")?.takeIf { it in setOf("OUT_OF_SCOPE", "SKIPPED_UNSAFE") } ?: "OUT_OF_SCOPE")
        }
        return excluded + GitHubTestChecklist.qualifiedConformanceStatuses(checkpoint, GitHubEvidenceBook.digest(task))
    }

    /** Do not present stale aggregate tables beside a corrected receipt-qualified denominator. */
    private fun conformanceDetailsConsistent(checkpoint: JsonObject, task: String, statuses: Map<String, String>): Boolean {
        if (!GitHubTestChecklist.integration(task) && !checkpoint.containsKey("conformance_report")) return true
        val report = checkpoint["conformance_report"] as? JsonObject ?: return false
        val ledger = checkpoint["acceptance_ledger"] as? JsonObject ?: return false
        val digest = JsonPrimitive(GitHubEvidenceBook.digest(task))
        if (checkpoint["request_digest"] != digest ||
            ledger["request_digest"] != digest ||
            report["schema"] != JsonPrimitive("github.capability-conformance-report.v1")
        ) {
            return false
        }
        val raw = report["per_operation_results"] as? JsonArray ?: return false
        val rows = raw.filterIsInstance<JsonObject>()
        if (rows.size != raw.size ||
            rows.size != statuses.size ||
            rows.map { it.text("operation") }.distinct().size != rows.size ||
            rows.any { statuses[it.text("operation")] != it.text("status") || it["terminal"] != JsonPrimitive(true) }
        ) {
            return false
        }
        val summary = report["verification_summary"] as? JsonObject ?: return false
        val required = checkpoint.array("capabilities").filter { it["required"] == JsonPrimitive(true) }.mapTo(mutableSetOf()) { it.text("id") }
        val denominatorFinal = report["catalog_denominator_final"] == JsonPrimitive(true)
        val counts = report["requested_counts"] as? JsonObject ?: return false
        val actual = rows.filter { it["required"] == JsonPrimitive(true) }.groupingBy { it.text("status") }.eachCount()
        return rows.all { it["required"] == JsonPrimitive(it.text("operation") in required) } &&
            summary == GitHubConformanceSummary.verificationSummary(rows, denominatorFinal) &&
            summary["verified"] == JsonPrimitive(statuses.values.count { it == "PASSED" }) &&
            report["mode_counts"] == JsonArray(GitHubConformanceSummary.modeCounts(rows, denominatorFinal)) &&
            terminalStates.all { counts[it] == JsonPrimitive(actual[it] ?: 0) }
    }

    private fun StringBuilder.appendUnqualifiedDetails() {
        append("Conformance details are missing or inconsistent with the receipt-qualified operation results. Cached aggregate claims are not used.\n\n")
    }

    private fun StringBuilder.appendStatusSummary(checkpoint: JsonObject) {
        val report = checkpoint["conformance_report"] as? JsonObject ?: return
        val summary = report["status_summary"] as? JsonObject ?: return
        append("### Integration status\n\n| Area | Observed result |\n| --- | --- |\n")
        listOf(
            "Read-only integration" to "read_only_integration",
            "Pagination" to "pagination",
            "Writes" to "writes",
            "CI execution" to "ci_execution",
            "Repository authorization" to "repository_authorization",
            "Fixture-dependent tests" to "fixture_dependent_tests"
        ).forEach { (label, key) -> append("| $label | ${summaryLabel(summary.text(key))} |\n") }
        append("\n### Coverage by test mode\n\n| Test mode | Passed / requested | Executed | Excluded | Status |\n| --- | ---: | ---: | ---: | --- |\n")
        report.array("mode_counts").forEach { group ->
            append("| ${summaryLabel(group.text("group"))} | ${group.text("passed_count")} / ${group.text("requested_count")} | ${group.text("executed_count")} | ${group.text("excluded_count")} | ${summaryLabel(group.text("status"))} |\n")
        }
        append("\nEach capability belongs to one mode. Executed capabilities, passed capabilities, tool calls and HTTP requests are separate counts. ")
        append(if (report["catalog_denominator_final"] == JsonPrimitive(true)) "The capability inventory is complete.\n\n" else "The capability denominator is provisional until discovery completes.\n\n")
    }

    private fun budgetSummary(budget: JsonObject, receipts: Map<String, JsonObject>): String {
        val unlimited = budget.number("effective_call_limit") == Int.MAX_VALUE
        val limit = if (unlimited) "none" else budget.text("effective_call_limit").ifBlank { "not recorded" }
        // Without a limit the run counts down from nothing. Each saved receipt is one call.
        val used = listOf("used_calls", "observed_used_calls").firstNotNullOfOrNull { budget.text(it).takeIf(String::isNotBlank) }
            ?: receipts.size.takeIf { it > 0 }?.let { "$it saved receipts" }
            ?: "not recorded"
        val remaining = budget.text("remaining_calls").ifBlank { if (unlimited) "not limited" else "not recorded" }
        return "Effective tool-call limit: $limit (${budget.text("limit_source")}). Calls used: $used. Budget remaining: $remaining; verification reserve: ${budget.text("verification_reserve")}."
    }

    /** The state of the repository, apart from the result of the tool test. */
    private fun StringBuilder.appendObservedCheckFailures(receipts: Map<String, JsonObject>) {
        val failures = GitHubObservedCheckFailures.from(receipts.values)
        if (failures.isEmpty()) return
        append("### Failing checks in the repository\n\n")
        append("The reads also saw ${failures.size} ${if (failures.size == 1) "check that has" else "checks that have"} not passed. They describe the repository and do not change the result of the tool test.\n\n")
        append("| Check | Result | Commit | Reported by the step |\n| --- | --- | --- | --- |\n")
        failures.take(MAX_LISTED_CHECKS).forEach { failure ->
            append("| ${safe(failure.name.take(200))} | ${safe(failure.conclusion)} | ${safe(failure.headSha.take(12))} | ${safe(failure.output.take(400)).ifBlank { "Not read" }} |\n")
        }
        if (failures.size > MAX_LISTED_CHECKS) append("\n${failures.size - MAX_LISTED_CHECKS} more are in the saved receipts.\n")
        append("\n")
    }

    private fun StringBuilder.appendOwnerSteps(checkpoint: JsonObject, receipts: Map<String, JsonObject>, statuses: Map<String, String>) {
        val failed = checkpoint.array("capabilities").any { row ->
            row["required"] == JsonPrimitive(true) && (statuses[row.text("id")] ?: row.text("status")) in setOf("FAILED", "CLEANUP_FAILED")
        }
        val steps = GitHubOwnerSteps.from(checkpoint, receipts.values, failed)
        if (steps.isEmpty()) return
        append("### Steps only you can take\n\n")
        steps.forEach { append("- **${it.title}.** ${safe(it.detail)}\n") }
        append("\n")
    }

    private fun mapLabel(receipts: Map<String, JsonObject>): String? {
        val maps = receipts.values.filter { it.text("tool").githubOperationFamily() == "repository_graph" && it["success"] == JsonPrimitive(true) }
        return "Repository map on this phone".takeIf { maps.isNotEmpty() && maps.all(GitHubSelfTestGraph::answeredByPhone) }
    }

    private fun StringBuilder.appendHealthDimensions(checkpoint: JsonObject, receipts: Map<String, JsonObject>) {
        val report = checkpoint["conformance_report"] as? JsonObject ?: return
        val dimensions = report.array("health_dimensions")
        if (dimensions.isEmpty()) return
        append("### Health by capability domain\n\n| Domain | Status | Executed / requested capabilities |\n| --- | --- | ---: |\n")
        dimensions.forEach { row ->
            val coverage = if (row["executed_count"] != null) "${row.text("executed_count")} / ${row.text("requested_count")}" else "Not a capability denominator"
            val label = mapLabel(receipts).takeIf { row.text("dimension") == "GATEWAY_SOURCE_MAP" } ?: summaryLabel(row.text("dimension"))
            append("| $label | ${summaryLabel(row.text("status"))} | $coverage |\n")
        }
        append("\nDomains can include the same capability; their counts must not be added. Existing CI inspection does not establish CI execution.\n\n")
        append("### Operation results\n\n| Result | Count | Examples |\n| --- | ---: | --- |\n")
        val rows = report.array("per_operation_results")
        listOf(
            "Executed and passed" to setOf("PASSED"),
            "Executed and failed" to setOf("FAILED"),
            "Not run: missing prerequisites" to setOf("BLOCKED_PREREQUISITE"),
            "Explicitly not authorized" to setOf("NOT_AUTHORIZED"),
            "Intentionally excluded" to setOf("SKIPPED_UNSAFE", "OUT_OF_SCOPE"),
            "Incomplete or inconclusive" to setOf("PARTIAL", "INCONCLUSIVE", "CLEANUP_FAILED")
        ).forEach { (label, states) ->
            val selected = rows.filter { it.text("status") in states }
            val examples = selected.take(3).joinToString(", ") { safe(it.text("operation")) }.ifBlank { "None" }
            append("| $label | ${selected.size} | $examples${if (selected.size > 3) " (+${selected.size - 3} retained)" else ""} |\n")
        }
        append("\nFAILED means an executed operation returned an unexpected result. BLOCKED means a prerequisite prevented execution. NOT_AUTHORIZED requires an explicit denial; a missing approval or permission recheck remains blocked. PARTIAL retains incomplete traversal, and INCONCLUSIVE retains insufficient evidence.\n\n")
    }

    private fun summaryLabel(value: String): String = when (value) {
        "READ_ACCESS_OBSERVED" -> "Read access observed"
        "DENIAL_OBSERVED" -> "Explicit denial observed; inspect the affected operation"
        "REVALIDATION_REQUIRED" -> "Authorization requires revalidation; denial not established"
        "NO_ATTEMPT_OBSERVED" -> "No attempt observed"
        "NOT_ATTEMPTED" -> "Not attempted"
        "NOT_MEASURED" -> "Not measured"
        "NOT_AUTHORIZED" -> "Explicitly not authorized"
        "READ_ONLY" -> "Read-only"
        "FIXTURE" -> "Disposable fixtures"
        "MUTATION" -> "Mutation tests"
        "PROTECTED_RESOURCE" -> "Protected resources"
        else -> safe(value.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() })
    }

    private fun StringBuilder.appendPreflightPlan(checkpoint: JsonObject) {
        val preparation = checkpoint["preparation"] as? JsonObject ?: return
        val dependencyPlan = preparation["dependency_plan"] as? JsonObject
        if (dependencyPlan != null) {
            append("### Preflight readiness\n\n| Readiness | Capabilities |\n| --- | ---: |\n")
            dependencyPlan.array("nodes").groupingBy { it.text("readiness") }.eachCount().forEach { (state, count) ->
                append("| ${summaryLabel(state)} | $count |\n")
            }
            append("\nOnly ready recipes are eligible for dispatch under current permissions and the saved task budget. Identifier reads precede the operations that depend on them.\n\n")
        }
        val plan = preparation["fixture_approval_plan"] as? JsonObject ?: return
        append("### Disposable fixture approval plan\n\n| Detail | Exact planned scope |\n| --- | --- |\n")
        for ((label, key) in listOf("Plan" to "plan_id", "Repository" to "repository", "Source branch" to "source_branch", "Source revision" to "source_revision", "Target branch" to "target_branch", "Disposable" to "disposable", "Approval state" to "approval_state")) {
            append("| $label | ${safe(plan.text(key))} |\n")
        }
        append("| Changed files | ${safe(plan.strings("changed_files").joinToString(", ").ifBlank { "No file changes planned" })} |\n")
        append("| Expected side effects | ${safe(plan.strings("expected_side_effects").joinToString("; "))} |\n")
        append("| Cleanup | ${safe(plan.text("expected_cleanup"))} |\n")
        append("| Protected resources | ${safe(plan.text("branch_protection"))} |\n")
        append("\n| Planned operation | Purpose |\n| --- | --- |\n")
        plan.array("operations").forEach { operation ->
            val args = operation["arguments"] as? JsonObject
            append("| ${safe(operation.text("tool"))} / ${safe(operation.text("action").ifBlank { args?.text("action").orEmpty() })} | ${summaryLabel(operation.text("phase"))} |\n")
        }
        append("\nThe saved plan retains exact file content and operation identities. Selecting a mode or continuing the task does not grant approval; an applicable existing task-bound approval remains in force.\n\n")
    }

    private fun StringBuilder.appendConformance(checkpoint: JsonObject) {
        val report = checkpoint["conformance_report"] as? JsonObject ?: return
        val revision = report["revision_state"] as? JsonObject
        val counts = report["requested_counts"] as? JsonObject ?: return
        val context = report["execution_context"] as? JsonObject
        (report["verification_summary"] as? JsonObject)?.let { verification ->
            append("**Verified:** ${verification.text("verified")} · **Failed:** ${verification.text("failed")} · **Not verified:** ${verification.text("not_verified")} of ${verification.text("requested")} requested capabilities. ${verification.text("excluded")} excluded.\n\n")
            append("Configuration blocks, incomplete traversal, inconclusive evidence and unexecuted operations remain not verified. Cleanup obligations are reported separately.\n\n")
        }
        val provisional = checkpoint.array("capabilities").count { it["required"] == JsonPrimitive(true) && it.text("acceptance_state") == "PASS" }
        if (provisional != counts.number("PASSED")) {
            append("The checklist recorded $provisional preliminary passes. Only ${counts.text("PASSED")} satisfy the final evidence checks for the requested scope.\n\n")
        }
        GitHubInapplicableChecks.summary(checkpoint.array("capabilities")).forEach { append(it).append("\n\n") }
        if (counts.number("FAILED") == 0 && (counts.number("PASSED") ?: 0) < (report.number("requested_count") ?: 0)) {
            append("No capability has a final failure verdict. Individual attempts may still have failed. Unfinished checks remain unverified.\n\n")
        }
        append("**Authoritative suite result** · ${counts.text("PASSED")} passed, ${counts.text("FAILED")} failed, ${counts.text("BLOCKED_PREREQUISITE")} blocked, ${counts.text("NOT_AUTHORIZED")} explicitly denied, ${report.text("excluded_count").ifBlank { counts.text("SKIPPED_UNSAFE") }} excluded, ${counts.text("INCONCLUSIVE")} inconclusive, ${counts.text("PARTIAL")} partial, ${counts.text("CLEANUP_FAILED")} cleanup failed. These terminal operation results determine suite qualification; response observations alone do not.\n\n")
        append("Repository `${safe(report.text("tested_repository").takeUnless { it == "null" }.orEmpty().ifBlank { "not observed" })}`, branch `${safe(context?.text("branch").orEmpty().ifBlank { "not observed" })}`, exact SHA `${safe(report.text("exact_revision").takeUnless { it == "null" }.orEmpty().ifBlank { "not observed" })}`. ")
        append("Suite ${safe(report.text("suite_version"))}; revision ${safe(revision?.text("state").orEmpty())}; cleanup ${safe(report.text("cleanup_status"))}; source changes ${safe(report.text("source_changes_made"))}.\n\n")
        append("Observation interval (UTC epoch milliseconds): ${safe(report.text("started_at_ms").ifBlank { "unknown" })}–${safe(report.text("ended_at_ms").ifBlank { "unknown" })}. ")
        append(if (report["catalog_denominator_final"] == JsonPrimitive(true)) "The requested capability denominator is final. " else "The requested capability denominator is provisional until catalog traversal completes. ")
        append(if (report["all_requested_capabilities_tested"] == JsonPrimitive(true)) "Every requested capability has execution evidence and a terminal test result.\n\n" else "Some requested capabilities remain untested or unqualified; the report does not claim all capabilities were tested.\n\n")
        if (revision?.get("qualification_eligible") != JsonPrimitive(true)) append("${safe(revision?.text("reason").orEmpty())}\n\n")
        append("Report `${safe(report.text("report_id"))}` retains every operation's category, prerequisites, sanitized request, expected response, resource, cleanup action, terminal status and linked receipt IDs.\n\n")
    }

    private fun StringBuilder.appendPendingReads(checkpoint: JsonObject) {
        val pending = checkpoint.array("pending_pages")
        pending.take(4).forEach { recipe ->
            val args = recipe["arguments"] as? JsonObject
            append("- Pending read: ${safe(recipe.text("tool"))}")
            args?.text("action")?.takeIf(String::isNotBlank)?.let { append(" / ${safe(it)}") }
            args?.number("page")?.let { append(", page $it") }
            if (args?.containsKey("view_cursor") == true) append(" (saved response fragment)")
            append(".\n")
        }
        if (pending.size > 4) append("- ${pending.size - 4} additional exact read recipes remain in the saved checklist.\n")
    }

    private fun StringBuilder.appendPrerequisites(checkpoint: JsonObject) {
        val preparation = checkpoint["preparation"] as? JsonObject ?: return
        val proposal = (preparation["fixture_approval_proposal"] as? JsonObject)?.get("arguments") as? JsonObject
        if (proposal != null) {
            append("\nFixture awaiting approval: `${safe(proposal.text("branch"))}` from `${safe(proposal.text("expected_head_sha"))}`. Creation and cleanup remain unverified.\n")
        }
        val blockers = preparation.array("blockers")
        if (blockers.isEmpty()) return
        val capabilities = checkpoint.array("capabilities").associateBy { it.text("id") }
        val count = blockers.sumOf { (it["capability_ids"] as? JsonArray).orEmpty().size }
        val pendingIds = blockers.flatMap { it.strings("capability_ids") }.toSet()
        val requiredCount = pendingIds.count { capabilities[it]?.get("required") != JsonPrimitive(false) }
        val conditionalCount = pendingIds.size - requiredCount
        append("\n### Before Continue: remaining prerequisites\n\n")
        append("All $count unresolved capability rows are listed in ${blockers.size} prerequisite groups below: $requiredCount required and $conditionalCount conditional outside the required scope. ")
        append("Only required capabilities count toward acceptance. Conditional lifecycle or interaction checks remain untested until their own prerequisites apply. ")
        append("Continue revalidates prepared steps under the current authorization; resolve each affected operation's listed inputs or approvals to make that operation admissible.\n\n")
        val budget = checkpoint["stage_budget"] as? JsonObject
        val remaining = budget?.number("remaining_calls")
        append(
            when {
                remaining == 0 -> "The accepted tool-call budget is exhausted. A new authorized allowance and the remaining prerequisites are required before further acquisition.\n\n"
                remaining != null && budget["acquisition_allowed"] == JsonPrimitive(false) -> "$remaining tool calls remain, with acquisition stopped to preserve verification and cleanup. Keep that reserve while resolving the prerequisites.\n\n"
                remaining != null -> "$remaining tool calls remain under the accepted budget. Continuing blocked capabilities also requires the inputs and approvals below.\n\n"
                budget?.number("effective_call_limit") == Int.MAX_VALUE -> "No tool-call limit is set for this run. Current authorization and verification/cleanup reserves still apply.\n\n"
                else -> "The remaining tool-call allowance is not recorded. Current authorization and verification/cleanup reserves still apply.\n\n"
            }
        )
        append("| Prerequisite | Every affected capability and current outcome | Required inputs and next step |\n| --- | --- | --- |\n")
        blockers.forEach { blocker ->
            val affected = blocker.strings("capability_ids").joinToString("; ") { id -> "$id (${capabilities[id]?.text("status").orEmpty().ifBlank { "not recorded" }})" }
            val actions = (blocker.strings("required_inputs") + blocker.strings("explanations")).distinct().joinToString("; ")
            append("| ${safe(blocker.text("code"))} | ${safe(affected)} | ${safe(actions.ifBlank { blocker.text("next_action") })} |\n")
        }
        append("\nFixture approval remains limited to the task-owned fixture and its verified cleanup lifecycle. Continue preserves the existing approval decision and accepted budget.\n")
    }

    private fun ids(value: JsonArray?): String {
        val receipts = value.orEmpty()
        val preview = receipts.take(3).joinToString(", ") { safe((it as? JsonPrimitive)?.contentOrNull.orEmpty()) }.ifBlank { "No qualifying receipt." }
        return preview + if (receipts.size > 3) " (+${receipts.size - 3} more retained)" else ""
    }
    private fun JsonObject.array(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    private fun JsonObject.strings(key: String) = (get(key) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.intOrNull
    private fun safe(value: String) = value.replace(Regex("[\\p{Cntrl}<>`*\\[\\]]"), " ").replace("|", "\\|")
}
