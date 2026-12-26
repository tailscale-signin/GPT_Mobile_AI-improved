package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Receipt-derived dependency plan, persisted inside the existing task checkpoint. */
internal object GitHubIntegrationPreflight {
    fun approvalPlan(task: String, receipts: Map<String, JsonObject>, tools: List<AgentToolDefinition>, approval: JsonObject?): JsonObject? {
        if (GitHubChecklistScope.readOnly(task) || GitHubIntegrationRunContext.invalidated(receipts, task)) return null
        val created = GitHubSelfTestFixtures.checkpoint(receipts).filterIsInstance<JsonObject>().firstNotNullOfOrNull { fixture ->
            receipts.values.firstOrNull { receipt ->
                receipt["receipt_id"] == fixture["creation_receipt"] &&
                    receipt["trusted"] == JsonPrimitive(true) &&
                    receipt["success"] == JsonPrimitive(true) &&
                    receipt["verification_eligible"] != JsonPrimitive(false) &&
                    (receipt["arguments"] as? JsonObject)?.text("action") == "branch"
            }
        }
        val proposal = created?.let { receipt ->
            (receipt["arguments"] as? JsonObject)?.let { ProviderEvent.ToolCall("retained-fixture-plan", receipt.text("tool"), it) }
        } ?: GitHubSelfTestFixtures.next(task, tools, receipts, allowCreate = true)?.takeIf { it.arguments["action"] == JsonPrimitive("branch") } ?: return null
        val source = receipts.values.firstOrNull {
            it["trusted"] == JsonPrimitive(true) &&
                it["verification_eligible"] != JsonPrimitive(false) &&
                it["success"] == JsonPrimitive(true) &&
                (created == null || it["binding"] == created["binding"] && it["repository"] == created["repository"]) &&
                it.text("tool").githubOperationFamily() == "github_context" &&
                (it["arguments"] as? JsonObject)?.text("action") == "status"
        } ?: return null
        return fixtureApprovalPlan(task, source, proposal, approval)
    }

    fun fixtureCreationApproved(task: String, receipts: Map<String, JsonObject>, tools: List<AgentToolDefinition>, approval: JsonObject?): Boolean {
        if ((approval?.get("exact_fixture_consent") as? JsonObject)?.get("state") == JsonPrimitive("DECLINED")) return false
        return approval?.get("state") == JsonPrimitive("READY") &&
            GitHubIntegrationTestMode.automaticFixturePolicyAllowed(task) ||
            approvalPlan(task, receipts, tools, approval)?.let { GitHubFixtureApproval.approved(it, approval) } == true
    }

    fun snapshot(task: String, capabilities: JsonArray, revision: JsonObject, acquisitionAllowed: Boolean, fixtureCall: ProviderEvent.ToolCall?, receipts: Map<String, JsonObject> = emptyMap()): JsonObject {
        val context = revision["context"] as? JsonObject
        val nodes = capabilities.filterIsInstance<JsonObject>().map { row ->
            val id = row.text("id")
            val family = id.substringBefore(':')
            val action = id.substringAfter(':', "")
            val read = row.text("fixture_state") == "NOT_APPLICABLE"
            val lane = row.text("test_lane").ifBlank { GitHubIntegrationTestMode.lane(family, action, read).name }
            val ready = row["next_call"] as? JsonObject
            val owned = fixtureCall?.takeIf { it.name.githubOperationFamily() == family && it.arguments.text("action") == action }
            val blocker = row.text("blocker_code")
            val authorization = (row["readiness"] as? JsonObject)?.text("authorization_state").orEmpty()
            val status = when {
                row["required"] == JsonPrimitive(false) -> "EXCLUDED"
                owned != null && owned.arguments.text("action") != "branch" -> "READY_NOW"
                revision["state"] == JsonPrimitive("INVALIDATED") -> "REQUIRES_NEW_REVISION"
                row.text("status") in setOf("PASSED", "RECOVERED") -> "ALREADY_OBSERVED"
                !acquisitionAllowed -> "PAUSED_BY_ACCEPTED_BUDGET"
                authorization in setOf("DENIED", "NOT_AUTHORIZED", "REVALIDATION_REQUIRED", "UNVERIFIED", "NOT_ADVERTISED") -> "REQUIRES_PERMISSION"
                row["configuration_blocker"] == JsonPrimitive(GatewayGraphSharing.BLOCKER_CODE) -> "REQUIRES_CONFIGURATION"
                context == null && (family != "github_context" || action != "status") -> "REQUIRES_REPOSITORY_CONTEXT"
                "APPROVAL" in blocker || blocker == "USER_DECISION_REQUIRED" -> "REQUIRES_APPROVAL"
                ready != null || owned != null -> "READY_NOW"
                !read -> "REQUIRES_DISPOSABLE_FIXTURE"
                blocker == "CONTINUATION_REQUIRED" -> "REQUIRES_CONTINUATION"
                row.text("status") in setOf("FAILED", "PREFLIGHT_REJECTED") -> "REQUIRES_RECOVERY"
                else -> "REQUIRES_READ_IDENTIFIER"
            }
            val dependencies = dependencies(family, action, read).filter { it != id }
            buildJsonObject {
                put("capability", id)
                put("test_lane", lane)
                put("readiness", status)
                put("required", row["required"] ?: JsonPrimitive(false))
                put("depends_on", JsonArray(dependencies.map(::JsonPrimitive)))
                put("required_input", row["required_inputs"] ?: JsonArray(inputs(blocker).map(::JsonPrimitive)))
                if (read) put("resolved_inputs", GitHubReadDependencyEvidence.resolve(ready, receipts))
                put("observation_receipt_ids", row["receipt_ids"] ?: JsonArray(emptyList()))
                put("successful_observation_receipt_ids", row["successful_receipt_ids"] ?: JsonArray(emptyList()))
                put(
                    "required_fixture",
                    if (read) {
                        "NOT_REQUIRED"
                    } else if (GitHubSelfTestFixtures.supports(family, action)) {
                        "TASK_OWNED_CONTENT_FIXTURE"
                    } else {
                        "EXACT_RESOURCE_WITH_SUPPORTED_LIFECYCLE"
                    }
                )
                put("required_permission", "EXACT_TOOL_REPOSITORY_OPERATION")
                put("permission_state", authorization.ifBlank { "UNKNOWN" })
                put(
                    "required_approval",
                    if (read) {
                        "NOT_REQUIRED"
                    } else if (lane == "PROTECTED_RESOURCE") {
                        "SEPARATE_EXACT_PROTECTED_RESOURCE_APPROVAL"
                    } else {
                        "TASK_BOUND_EXACT_OPERATION_OR_SUPPORTED_FIXTURE_POLICY"
                    }
                )
                put("cleanup_requirement", if (read) "NOT_REQUIRED" else "VERIFY_OWNED_RESOURCE_FINAL_STATE")
                put("blocker_code", row["blocker_code"] ?: JsonNull)
                if (status == "REQUIRES_CONFIGURATION") {
                    put("configuration_blocker", GatewayGraphSharing.BLOCKER_CODE)
                    put("configuration_repair_action", GatewayGraphSharing.REPAIR_ACTION)
                }
                put("exclusion_reason", row["exclusion_reason"] ?: if (status == "EXCLUDED") row["next_action"] ?: JsonNull else JsonNull)
                if (status == "READY_NOW") {
                    put(
                        "next_call",
                        ready ?: buildJsonObject {
                            put("tool", requireNotNull(owned).name)
                            put("arguments", owned.arguments)
                        }
                    )
                }
                put("evidence_reference", "capabilities:$id")
                put("execution_verified", false)
            }
        }
        return buildJsonObject {
            put("schema", "github.integration-preflight.v1")
            put("mode", GitHubIntegrationTestMode.selected(task)?.name ?: if (GitHubChecklistScope.readOnly(task)) "READ_ONLY" else "LEGACY_ACCEPTED_SCOPE")
            put("mode_selection_grants_approval", false)
            put("repository", context?.get("repository") ?: JsonNull)
            put("branch", context?.get("branch") ?: JsonNull)
            put("commit_sha", context?.get("commit_sha") ?: JsonNull)
            put("phase_order", JsonArray(listOf("CAPABILITY_INVENTORY", "REPOSITORY_PREFLIGHT", "READ_ONLY_TRAVERSAL", "APPROVED_FIXTURE_PREPARATION", "DEPENDENT_OPERATIONS", "OWNED_CLEANUP", "REPORT").map(::JsonPrimitive)))
            put("ready_count", nodes.count { it.text("readiness") == "READY_NOW" })
            put("excluded_count", nodes.count { it.text("readiness") == "EXCLUDED" })
            put("nodes", JsonArray(nodes))
            put("result_evaluation", "Readiness is not a test verdict. The original capability rows retain exact receipt IDs; conformance independently evaluates execution and source identity.")
            put("execution_policy", "Dispatch only a schema-valid ready recipe under current authorization and accepted budget. Read identifiers come from observed inventories. A plan, selected mode or dependency edge cannot authorize a write.")
            put("resume_policy", "Rebuild readiness from retained receipts and current authorization; preserve approvals, original mutation identities and owned cleanup obligations.")
            put("dependency_state_sha256", GitHubEvidenceBook.digest(JsonArray(nodes).toString()))
        }
    }

    /** The full bounded lifecycle is reviewable before its first resource is created. */
    fun fixtureApprovalPlan(task: String, source: JsonObject, proposal: ProviderEvent.ToolCall, approval: JsonObject?): JsonObject {
        val arguments = proposal.arguments
        val branch = arguments.text("branch")
        val content = arguments.text("fixture_plan") == GitHubOwnedFixtures.PLAN
        val resources = (arguments["fixture_resources"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content?.takeIf { kind -> kind in GitHubCollaborationFixture.kinds || kind == GitHubCiFixture.RESOURCE } }.takeIf { content }.orEmpty()
        val workflow = GitHubCiFixture.plan(arguments)
        val operations = buildList {
            add(
                buildJsonObject {
                    put("tool", proposal.name)
                    put("arguments", arguments)
                    put("phase", "CREATE_DISPOSABLE_BRANCH")
                }
            )
            if (content) {
                add(
                    buildJsonObject {
                        put("tool", "github_write")
                        put("action", "commit")
                        put("branch", branch)
                        put("path", GitHubOwnedFixtures.path(branch))
                        put("content", GitHubOwnedFixtures.content(branch, false))
                        put("expected_head_sha", arguments["expected_head_sha"] ?: JsonNull)
                        put("phase", "CREATE_SYNTHETIC_FILE")
                    }
                )
                add(
                    buildJsonObject {
                        put("tool", "github_stage_patch")
                        put("branch", branch)
                        put("path", GitHubOwnedFixtures.path(branch))
                        put("old_text", "phase: created")
                        put("new_text", "phase: staged")
                        put("head_lease_source", "Verified original fixture commit receipt")
                        put("phase", "STAGE_SYNTHETIC_REVISION")
                    }
                )
                add(
                    buildJsonObject {
                        put("tool", "github_commit")
                        put("action", "commit_staged_patch")
                        put("branch", branch)
                        put("stage_id_source", "Exact retained stage receipt")
                        put("head_lease_source", "Verified original fixture commit receipt")
                        put("phase", "PUBLISH_EXACT_STAGED_REVISION")
                    }
                )
            }
            addAll(GitHubCollaborationFixture.plan(resources, branch))
            workflow?.let { add(GitHubCiFixture.disclosure(it, branch)) }
            add(
                buildJsonObject {
                    put("tool", "github_commit")
                    put("action", if (content) "delete_fixture_branch" else "delete_branch")
                    put("branch", branch)
                    put("head_lease_source", if (content) "Last verified owned fixture mutation receipt" else "Verified branch creation receipt")
                    put("phase", "VERIFY_OWNERSHIP_DELETE_AND_CONFIRM_ABSENCE")
                }
            )
        }
        val displayedPlan = buildJsonObject {
            put("schema", "github.fixture-approval-plan.v1")
            put("request_digest", GitHubEvidenceBook.digest(task))
            put("binding", source["binding"] ?: JsonNull)
            put("repository", source["repository"] ?: JsonNull)
            put("source_receipt_id", source["receipt_id"] ?: JsonNull)
            put("source_branch", arguments["from_branch"] ?: JsonNull)
            put("source_revision", arguments["expected_head_sha"] ?: JsonNull)
            put("target_branch", branch)
            put("disposable", branch.matches(Regex("codex-self-test/[a-f0-9]{20}")))
            put("changed_files", JsonArray(if (content) listOf(JsonPrimitive(GitHubOwnedFixtures.path(branch))) else emptyList()))
            if (content) put("native_patch_approval", GitHubFixturePatchConsent.POLICY)
            put("operations", JsonArray(operations))
            put("fixture_resources", JsonArray(resources.map(::JsonPrimitive)))
            workflow?.let { put("fixture_workflow", it) }
            put("expected_cleanup", (if (resources.none(GitHubCollaborationFixture.kinds::contains)) "" else "Close only the acknowledged task-owned PR/issue under current metadata and head leases; verify CLOSED_RETAINED audit records before branch teardown. ") + (if (workflow == null) "" else "Verify the exact owned workflow run is terminal; after the bounded wait, cancel only that still-active owned run under its exact attempt/head leases and independently verify terminal state. Retain unresolved runs and their branch. ") + "Delete only the task-owned disposable branch after verifying its exact unchanged owned chain; independently verify remote absence. Preserve uncertain results for reconciliation.")
            put("default_branch_write_planned", false)
            put("protected_resource_approval_included", false)
            put("branch_protection", "Recheck current repository rules before each admitted mutation; this plan cannot override protection")
            put("expected_side_effects", JsonArray((listOf("Disposable branch creation and deletion", if (content) "Two synthetic content commits confined to the named branch" else "No file changes", "Repository-configured push workflows or notifications may run") + resources.map { if (it == GitHubCiFixture.RESOURCE) "One reviewed synthetic workflow run is dispatched; its terminal run/log audit remains and its artifact expires after one day" else "One owned $it is created and closed; its audit record and repository notifications remain" }).map(::JsonPrimitive)))
            put("unknown_outcome_policy", "Read back the original resource and operation identity; do not repeat an uncertain mutation")
        }
        val plan = GitHubFixtureApproval.preserveLegacyPlan(displayedPlan, approval?.get("exact_fixture_consent") as? JsonObject)
        return JsonObject(
            plan + mapOf(
                "plan_id" to JsonPrimitive("fixture_plan_" + GitHubEvidenceBook.digest(plan.toString()).take(24)),
                "approval_state" to JsonPrimitive(
                    when {
                        (approval?.get("exact_fixture_consent") as? JsonObject)?.get("state") == JsonPrimitive("DECLINED") -> "DECLINED"
                        GitHubFixtureApproval.approved(JsonObject(plan + ("plan_id" to JsonPrimitive("fixture_plan_" + GitHubEvidenceBook.digest(plan.toString()).take(24)))), approval) -> "EXACT_PLAN_APPROVED"
                        approval?.text("state") == "READY" && GitHubIntegrationTestMode.automaticFixturePolicyAllowed(task) -> "EXISTING_TASK_POLICY"
                        else -> "AWAITING_EXACT_APPROVAL"
                    }
                ),
                "plan_only" to JsonPrimitive(true),
                "selection_is_approval" to JsonPrimitive(false)
            )
        )
    }

    private fun dependencies(tool: String, action: String, read: Boolean): List<String> = buildList {
        if (tool != "github_context" || action != "status") add("github_context:status")
        when {
            !read -> if (tool != "github_commit" || action != "branch") add("github_commit:branch")
            tool == "github_issue" && action != "list" -> add("github_issue:list")
            tool == "github_pr" && action != "list" -> add("github_pr:list")
            tool == "github_ci" && action !in setOf("workflows", "definitions") -> {
                add("github_ci:workflows")
                if (action != "runs") add("github_ci:runs")
                if (action in setOf("logs", "job", "steps")) add("github_ci:jobs")
            }
            tool == "github_release" && action !in setOf("list", "tags") -> add("github_release:list")
            tool == "repository_graph" && action !in setOf("status", "index") -> add("repository_graph:index")
        }
    }

    private fun inputs(blocker: String): List<String> = when (blocker) {
        "ISSUE_ID_REQUIRED" -> listOf("Issue number from the selected repository issue inventory")
        "PULL_REQUEST_ID_REQUIRED" -> listOf("Pull request number and observed head from the selected repository PR inventory")
        "WORKFLOW_RUN_OR_JOB_REQUIRED" -> listOf("Workflow/run at the selected revision", "Observed job ID when the operation requires a job")
        "RELEASE_OR_TAG_REQUIRED" -> listOf("Release ID or tag from the selected repository inventory")
        "OPERATION_IDENTITY_REQUIRED", "REPOSITORY_LIFECYCLE_REQUIRED" -> listOf("Original operation ID and destination from its retained receipt")
        "CONTINUATION_REQUIRED" -> listOf("Exact retained continuation recipe and its issuing context")
        else -> listOf("Selected repository, immutable revision and current operation schema")
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
