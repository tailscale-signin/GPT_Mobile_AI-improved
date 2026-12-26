package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** A durable prerequisite plan is not an execution receipt or permission to create unrelated resources. */
internal object GitHubIntegrationPreparation {
    /** Inform before acquisition; the existing task-bound decision and exact approval card remain authoritative. */
    fun preflightSummary(task: String, approval: JsonObject?): String {
        val scope = "Qualification scope: ${GitHubQualificationSummary.scopeLabel(task)}."
        if (GitHubChecklistScope.readOnly(task)) return "$scope Existing-fixture inspection is read-only; mutation coverage stays out of scope."
        when ((approval?.get("exact_fixture_consent") as? JsonObject)?.text("state")) {
            "APPROVED" -> return "$scope The exact disposable fixture plan is approved for this saved task. Current repository permissions and each native file-patch approval still apply; cleanup remains required."
            "DECLINED" -> return "$scope You kept this run read-only. Completed reads are retained and write capabilities are excluded from active coverage."
        }
        if (!GitHubIntegrationTestMode.automaticFixturePolicyAllowed(task)) return "$scope Prepare the exact repository, branch, operations, side effects and cleanup plan for approval. Protected-resource operations require a separate approval. Independent authorized reads can proceed; selecting a mode does not authorize changes."
        val fixture = when (approval?.text("state")) {
            "READY" -> "The saved fixture approval applies only to the task-owned disposable fixture; creation still needs current repository authorization and a verified cleanup plan."
            "CONDITIONAL" -> "Fixture writes need this task's existing exact approval interaction when its concrete fixture plan is ready. Continue preserves the saved approval decision; general tool auto-approval does not grant fixture authority."
            else -> "Fixture writes are blocked until the effective task-bound approval decision can be verified."
        }
        return "$scope $fixture Independent authorized reads can proceed. Test execution needs actual run/job receipts at the selected SHA; catalog discovery and saved pages are separate evidence."
    }

    fun snapshot(
        task: String,
        receipts: Map<String, JsonObject>,
        tools: List<AgentToolDefinition>,
        capabilities: JsonArray,
        remainingToolCalls: Int?,
        approval: JsonObject?,
        stageBudget: JsonObject? = null,
        acceptedContract: JsonObject? = null
    ): JsonObject {
        val budget = stageBudget ?: GitHubChecklistBudget.checkpoint(receipts, remainingToolCalls, GitHubSelfTestFixtures.minimumCalls(tools), acceptedContract)
        val remaining = (budget["remaining_calls"] as? JsonPrimitive)?.intOrNull ?: GitHubChecklistBudget.remaining(receipts, remainingToolCalls)
        val deadlineReached = budget["stop_reason"] == JsonPrimitive("ACCEPTED_TASK_DEADLINE_REACHED")
        val revision = GitHubIntegrationRunContext.snapshot(receipts, task)
        val revisionInvalidated = revision["state"] == JsonPrimitive("INVALIDATED")
        val pinned = revision["context"] as? JsonObject
        val source = receipts.values.firstOrNull { it["receipt_id"] == pinned?.get("source_receipt_id") }
            ?: receipts.values.firstOrNull { it.text("tool").githubOperationFamily() == "github_context" && (it["arguments"] as? JsonObject)?.text("action") == "status" && it["success"] == JsonPrimitive(true) }
        val isolation = GitHubFixtureRepositoryPolicy.snapshot(source)
        val verificationReserve = (budget["verification_reserve"] as? JsonPrimitive)?.intOrNull ?: 0
        val acquisitionAllowed = !deadlineReached && !revisionInvalidated && GitHubChecklistBudget.acquisitionAllowed(receipts, remaining, verificationReserve)
        val minimum = GitHubSelfTestFixtures.minimumCalls(tools) + verificationReserve
        val readCalls = if (acquisitionAllowed) {
            val dependent = if (pinned != null) GitHubSelfTestReads.available(tools, receipts.values.toList(), task) else emptyList()
            val initial = capabilities.filterIsInstance<JsonObject>().filter { it["required"] == JsonPrimitive(true) && it.text("fixture_state") == "NOT_APPLICABLE" }.mapNotNull { row ->
                val recipe = row["next_call"] as? JsonObject ?: return@mapNotNull null
                val arguments = recipe["arguments"] as? JsonObject ?: return@mapNotNull null
                if (pinned == null && row.text("id") != "github_context:status") return@mapNotNull null
                ProviderEvent.ToolCall("preflight-" + GitHubEvidenceBook.digest(recipe.toString()).take(24), recipe.text("tool"), arguments)
            }
            (dependent + initial).distinctBy { it.name to it.arguments }
        } else {
            emptyList()
        }
        val readOnly = GitHubChecklistScope.readOnly(task)
        val taskApproved = !readOnly && GitHubIntegrationPreflight.fixtureCreationApproved(task, receipts, tools, approval)
        val canCreate = acquisitionAllowed && isolation["allow_create"] == JsonPrimitive(true) && taskApproved && (remaining == null || remaining >= minimum)
        val fixtureCall = if (deadlineReached) null else GitHubSelfTestFixtures.next(task, tools, receipts, allowCreate = canCreate, cleanupOnly = !acquisitionAllowed, abortIncomplete = !acquisitionAllowed)
        val reviewPlan = if (fixtureCall == null &&
            acquisitionAllowed &&
            isolation["allow_create"] == JsonPrimitive(true) &&
            !readOnly &&
            (approval?.get("state") == JsonPrimitive("CONDITIONAL") || !GitHubIntegrationTestMode.automaticFixturePolicyAllowed(task)) &&
            (remaining == null || remaining >= minimum)
        ) {
            GitHubSelfTestFixtures.next(task, tools, receipts, allowCreate = true)?.takeIf { it.arguments["action"] == JsonPrimitive("branch") }
        } else {
            null
        }
        val pending = capabilities.filterIsInstance<JsonObject>().filter { it.text("status") !in setOf("PASSED", "RECOVERED", "OUT_OF_SCOPE", "NOT_REQUESTED") }
        val blockers = pending.groupBy { it.text("blocker_code").ifBlank { "BLOCKER_DETAIL_NOT_RECORDED" } }
        val fixtureActive = GitHubChecklistBudget.cleanupReserve(receipts) > 0
        val dependencyPlan = GitHubIntegrationPreflight.snapshot(task, capabilities, revision, acquisitionAllowed, fixtureCall, receipts)
        val creationAdmissible = canCreate && fixtureCall?.arguments?.get("action") == JsonPrimitive("branch")
        fun call(value: ProviderEvent.ToolCall) = buildJsonObject {
            put("tool", value.name)
            put("arguments", value.arguments)
            put("plan_only", true)
        }
        return buildJsonObject {
            put("schema", "github.integration-preparation.v1")
            put("request_digest", GitHubEvidenceBook.digest(task))
            put("execution_verified", false)
            put("qualification", GitHubQualificationSummary.snapshot(task, capabilities))
            put("pre_execution_notice", preflightSummary(task, approval))
            put(
                "status",
                when {
                    revisionInvalidated -> "REVISION_INVALIDATED"
                    deadlineReached -> "TIME_WINDOW_EXPIRED"
                    fixtureActive && !acquisitionAllowed -> "CLEANUP_RESERVE_ACTIVE"
                    fixtureCall != null -> "OWNED_FIXTURE_STEP_PREPARED"
                    readCalls.isNotEmpty() -> "BOUNDED_READS_PREPARED"
                    pending.isEmpty() -> "NO_PENDING_CAPABILITY_PREREQUISITES"
                    else -> "PREREQUISITES_REQUIRED"
                }
            )
            put("automatic_permission_changes", false)
            put("revision_state", revision)
            put("fixture_repository_preflight", isolation)
            put(
                "fixture_mutation_authority",
                buildJsonObject {
                    put("schema", "github.fixture-mutation-authority.v1")
                    put("task_authentication_binding", if (pinned?.text("authentication_identity_sha256")?.matches(Regex("[a-f0-9]{64}")) == true) "BOUND" else "UNVERIFIED")
                    put("repository_actor_write", isolation.getValue("repository_actor_write"))
                    put("credential_endpoint_write", "REQUIRES_LIVE_CHECK")
                    put("branch_policy", "REQUIRES_LIVE_CHECK")
                    put(
                        "task_approval",
                        when {
                            readOnly -> "READ_ONLY"
                            taskApproved -> "APPROVED"
                            else -> "NOT_APPROVED"
                        }
                    )
                    put("fixture_isolation_verified", isolation.getValue("isolated_repository"))
                    put(
                        "cleanup_and_verification_allowance",
                        when {
                            !acquisitionAllowed -> "BLOCKED"
                            remaining == null -> "UNKNOWN"
                            remaining >= minimum -> "SUFFICIENT"
                            else -> "INSUFFICIENT"
                        }
                    )
                    put("creation_plan_admissible", canCreate && fixtureCall?.arguments?.get("action") == JsonPrimitive("branch"))
                    put("mutation_authorized", false)
                    put("live_execution_authority_required", true)
                }
            )
            put("dependency_plan", dependencyPlan)
            put("feasibility", GitHubConformanceFeasibility.snapshot(dependencyPlan, budget, remaining, readCalls.size, minimum, creationAdmissible, GitHubSelfTestWorkflowJobs.dependencyObservation(tools, receipts.values.toList()), fixtureStepPrepared = fixtureCall != null))
            put("automatic_budget_increase", false)
            put("scope", "Prepare exact authorized reads and the supported task-owned content fixture. Missing IDs, approval or cleanup recipes remain explicit prerequisites.")
            put("budget", if (deadlineReached) GitHubChecklistBudget.afterDeadline(budget) else budget)
            put("ready_read_count", readCalls.size)
            put("required_pending_capability_count", pending.count { it["required"] != JsonPrimitive(false) })
            put("conditional_pending_capability_count", pending.count { it["required"] == JsonPrimitive(false) })
            put("ready_reads", JsonArray(readCalls.take(16).map(::call)))
            put("additional_ready_read_count", (readCalls.size - 16).coerceAtLeast(0))
            put("owned_fixture_creation_admissible", canCreate && fixtureCall?.arguments?.get("action") == JsonPrimitive("branch"))
            fixtureCall?.let { put("next_owned_fixture_call", call(it)) }
            reviewPlan?.let { put("fixture_approval_proposal", call(it)) }
            (reviewPlan ?: fixtureCall?.takeIf { it.arguments["action"] == JsonPrimitive("branch") })?.let { proposal ->
                source?.let { put("fixture_approval_plan", GitHubIntegrationPreflight.fixtureApprovalPlan(task, it, proposal, approval)) }
            }
            approval?.let { put("fixture_approval_preflight", it) }
            put("resume_policy", "Revalidate the current catalog and leases, reuse completed receipts, and resume the next missing step. Reconcile uncertain mutations before continuing. Verify owned-resource absence before releasing cleanup reserve.")
            put(
                "blockers",
                JsonArray(
                    blockers.map { (code, rows) ->
                        buildJsonObject {
                            put("code", code)
                            put("capability_ids", JsonArray(rows.mapNotNull { it["id"] }))
                            put("required_capability_ids", JsonArray(rows.filter { it["required"] != JsonPrimitive(false) }.mapNotNull { it["id"] }))
                            put("conditional_capability_ids", JsonArray(rows.filter { it["required"] == JsonPrimitive(false) }.mapNotNull { it["id"] }))
                            val exactInputs = rows.flatMap { (it["required_inputs"] as? JsonArray).orEmpty() }.distinct()
                            put("required_inputs", if (exactInputs.isNotEmpty()) JsonArray(exactInputs) else JsonArray(requiredInputs(code).map(::JsonPrimitive)))
                            put("next_action", GitHubCriterionBlocker.from(code)?.nextAction ?: GitHubCriterionBlocker.BLOCKER_DETAIL_NOT_RECORDED.nextAction)
                            put("explanations", JsonArray(rows.mapNotNull { it["next_action"] }.distinct()))
                            if (code == GitHubCriterionBlocker.OWNED_FIXTURE_REQUIRED.name) {
                                put(
                                    "supported_preparation_ids",
                                    JsonArray(
                                        rows.filter { row ->
                                            val id = row.text("id")
                                            GitHubSelfTestFixtures.supports(id.substringBefore(':'), id.substringAfter(':', ""))
                                        }.mapNotNull { it["id"] }
                                    )
                                )
                                put("unsupported_lifecycle_policy", "Provide a separately authorized disposable resource with a verified cleanup recipe; a test-all request does not authorize merging or mutating existing unrelated work.")
                            }
                        }
                    }
                )
            )
        }
    }

    private fun requiredInputs(code: String): List<String> = when (code) {
        "OWNED_FIXTURE_REQUIRED" -> listOf("Task/repository-bound ownership", "Exact current resource lease", "Authorized cleanup operation", "Remaining cleanup and verification allowance")
        "FIXTURE_APPROVAL_STATE_UNKNOWN" -> listOf("Effective task-bound approval decision")
        "FIXTURE_APPROVAL_MODE_REQUIRED" -> listOf("GitHub workspace > Settings > Chat decisions > Fixture-only auto-approval for a new task, or the existing exact Approve & Commit interaction", "The retained task approval preflight and any staged patch approval remain unchanged")
        "APPROVAL_REQUIRED" -> listOf("Decision on the existing exact approval card")
        "ISSUE_ID_REQUIRED" -> listOf("Issue number from an authorized issue inventory; PR numbers cannot substitute")
        "PULL_REQUEST_ID_REQUIRED" -> listOf("Pull request number from an authorized PR inventory", "Observed head SHA")
        "WORKFLOW_RUN_OR_JOB_REQUIRED" -> listOf("Run at the selected repository revision", "Observed executed job for logs or completed failed run for failure analysis")
        "CHECK_SUBSCRIPTION_REQUIRED" -> listOf("Observed PR, run, or exact commit SHA from the selected repository", "Bounded inline observation or separately verified saved-chat subscription")
        "RELEASE_OR_TAG_REQUIRED" -> listOf("Tag or release from the selected repository inventory")
        "REPOSITORY_INPUT_REQUIRED" -> listOf("Authorized repository/ref", "Observed immutable revision and source path")
        "GRAPH_INDEX_REQUIRED" -> listOf("Authorized graph status and index preparation for the selected immutable repository revision")
        "GRAPH_INDEX_UNCONFIRMED" -> listOf("Retained index checkpoint on the original gateway", "Independent status proving index progress or completion before another batch")
        "GRAPH_INPUT_REQUIRED" -> listOf("Indexed node or source path, comparison baseline, or observed revision-bound log required by this graph action")
        "REPOSITORY_LIFECYCLE_REQUIRED" -> listOf("Retained create/fork/import/clone operation", "Gateway operation_id or native expected_repository_id with its original destination and operation")
        "AUTHORIZATION_REQUIRED", "HISTORICAL_CONTRACT_CHANGED" -> listOf("Current operation authorization and catalog binding")
        "CONTINUATION_REQUIRED" -> listOf("Exact issued continuation and sufficient remaining read allowance")
        else -> listOf("The retained criterion's exact blocker and current authorized tool contract")
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
