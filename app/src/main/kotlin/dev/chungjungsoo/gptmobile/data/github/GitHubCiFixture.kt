package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Only the reviewed synthetic workflow may join an approved owned-branch lifecycle. */
internal object GitHubCiFixture {
    const val RESOURCE = "workflow"
    const val PATH = ".github/workflows/integration-test.yml"
    const val DEFINITION_SHA256 = "738982f13fce5bb6d60524e0f632dbc9ecea63526f31368a99a7d799aadc1a79"
    const val DEFINITION_BLOB_SHA = "010041a4866211920cbb1d801882e594371c5f5a"
    const val MAX_CALLS = 8
    const val CLEANUP_RESERVE = 7
    private const val DISCOVERY_PAGES = 3
    private val activeStates = setOf("queued", "in_progress", "pending", "requested", "waiting")
    private val conclusions = setOf("success", "failure", "cancelled", "timed_out", "neutral", "skipped", "action_required", "stale", "startup_failure")
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.content.orEmpty()
    private fun JsonObject.id(key: String) = (get(key) as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }
    private fun args(receipt: JsonObject) = receipt["arguments"] as? JsonObject ?: JsonObject(emptyMap())
    private fun root(receipt: JsonObject) = (receipt["result"] as? JsonObject)?.let { it["data"] as? JsonObject ?: it } ?: JsonObject(emptyMap())
    private fun successful(receipt: JsonObject) = receipt["trusted"] == JsonPrimitive(true) && receipt["verification_eligible"] != JsonPrimitive(false) && receipt["success"] == JsonPrimitive(true)
    private fun scope(source: JsonObject, receipts: Collection<JsonObject>) = receipts.filter { it["trusted"] == JsonPrimitive(true) && it["verification_eligible"] != JsonPrimitive(false) && it["binding"] == source["binding"] && it["repository"] == source["repository"] }
    private fun after(receipt: JsonObject, rows: List<JsonObject>) = rows.dropWhile { it !== receipt && it != receipt }.drop(1)
    private fun tool(family: String, arguments: JsonObject, tools: List<AgentToolDefinition>) = githubFamilyTools(tools, family).firstOrNull { it.modelVisible && ToolArgumentValidator.errors(arguments, it.inputSchema).isEmpty() }
    private fun prior(family: String, arguments: JsonObject, rows: List<JsonObject>) = rows.lastOrNull { GitHubActionIdentity.matches(family, arguments, it) }
    private fun call(family: String, arguments: JsonObject, tools: List<AgentToolDefinition>) = tool(family, arguments, tools)?.let {
        ProviderEvent.ToolCall("fixture-ci-" + GitHubEvidenceBook.digest("${it.name}|$arguments").take(24), it.name, arguments)
    }

    fun isOwnedRef(ref: String) = ref.matches(Regex("codex-self-test/[a-f0-9]{20}"))
    fun inputs(branch: String, head: String) = buildJsonObject {
        put("fixture_id", "gptmobile-ci-" + GitHubEvidenceBook.digest("$branch|$head").take(24))
        put("expected_sha", head)
        put("confirmation", "disposable-test-only")
        put("mode", "success")
    }

    /** Trigger parsing alone does not establish that a workflow is safe synthetic code. */
    fun validateDefinition(source: String) {
        val normalized = source.trimEnd('\r', '\n') + "\n"
        require(GitHubEvidenceBook.digest(normalized) == DEFINITION_SHA256 && GitHubCommitReconciliation.blobSha(normalized) == DEFINITION_BLOB_SHA) {
            "FIXTURE_WORKFLOW_TEMPLATE_MISMATCH: Review the changed dedicated workflow before admitting a fixture dispatch."
        }
        GitHubWorkflowDispatch.validate(source, inputs("codex-self-test/" + "a".repeat(20), "a".repeat(40)))
    }

    private fun workflowList(page: Int = 1) = buildJsonObject {
        put("action", "workflows")
        put("page", page)
        put("per_page", 100)
        put("verify_live", true)
    }
    private fun definitionRead(sha: String) = buildJsonObject {
        put("action", "ranges")
        put("commit_sha", sha)
        put(
            "ranges",
            JsonArray(
                listOf(
                    buildJsonObject {
                        put("path", PATH)
                        put("start_line", 1)
                        put("end_line", 120)
                    }
                )
            )
        )
    }
    private fun workflow(rows: List<JsonObject>): Pair<JsonObject, JsonObject>? = rows.asReversed().asSequence()
        .filter { successful(it) && it.text("tool").githubOperationFamily() == "github_ci" && args(it).text("action") == "workflows" }
        .mapNotNull { receipt ->
            val found = (root(receipt)["workflows"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                .filter { it.text("path") == PATH && it.text("state") == "active" && it.id("id") != null }
            found.singleOrNull()?.let { receipt to it }
        }.firstOrNull()

    fun selection(source: JsonObject, tools: List<AgentToolDefinition>, receipts: Collection<JsonObject>): JsonObject {
        val rows = scope(source, receipts)
        val sha = root(source).text("commit_sha")
        val found = workflow(rows)
        val observed = prior("github_read", definitionRead(sha), rows)?.takeIf(::successful)
        val definition = observed?.let { row -> (root(row)["items"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().singleOrNull { it.text("path") == PATH } }
        val verified = observed != null && root(observed).text("commit_sha") == sha && definition != null && definition.text("sha") == DEFINITION_BLOB_SHA && runCatching { validateDefinition(definition.text("content")) }.isSuccess
        val code = when {
            !available(tools) -> "FIXTURE_WORKFLOW_SCHEMA_UNAVAILABLE"
            found == null -> discovery(rows).second
            observed == null -> "FIXTURE_WORKFLOW_DEFINITION_REQUIRED"
            !verified -> "FIXTURE_WORKFLOW_TEMPLATE_MISMATCH"
            else -> "NONE"
        }
        return buildJsonObject {
            put("state", if (code == "NONE") "READY" else "BLOCKED_PREREQUISITE")
            put("blocker_code", code)
            put("path", PATH)
            put("source_sha", sha)
            put("definition_sha256", DEFINITION_SHA256)
            put("definition_blob_sha", DEFINITION_BLOB_SHA)
            found?.second?.id("id")?.let { put("workflow_id", it) }
            found?.first?.get("receipt_id")?.let { put("registration_receipt", it) }
            observed?.get("receipt_id")?.let { put("definition_receipt", it) }
            put("default_branch_registration_rechecked_before_dispatch", true)
        }
    }

    private fun discovery(rows: List<JsonObject>): Pair<JsonObject?, String> {
        for (page in 1..DISCOVERY_PAGES) {
            val arguments = workflowList(page)
            val observed = prior("github_ci", arguments, rows) ?: return arguments to "DEDICATED_FIXTURE_WORKFLOW_DISCOVERY_REQUIRED"
            if (!successful(observed)) return null to "DEDICATED_FIXTURE_WORKFLOW_DISCOVERY_FAILED"
            val result = root(observed)
            if (result["workflows"] !is JsonArray) return null to "DEDICATED_FIXTURE_WORKFLOW_DISCOVERY_INCOMPLETE"
            if (result["has_more"] == JsonPrimitive(false)) return null to "DEDICATED_FIXTURE_WORKFLOW_REQUIRED"
            val next = result["continuation"] as? JsonObject
            if (result["has_more"] != JsonPrimitive(true) || next?.id("page") != page + 1L) return null to "DEDICATED_FIXTURE_WORKFLOW_DISCOVERY_INCOMPLETE"
        }
        return null to "DEDICATED_FIXTURE_WORKFLOW_DISCOVERY_INCOMPLETE"
    }

    /** These are read-only prerequisites; they never require or grant fixture creation consent. */
    fun preparation(source: JsonObject, tools: List<AgentToolDefinition>, receipts: Collection<JsonObject>): ProviderEvent.ToolCall? {
        if (!available(tools)) return null
        val rows = scope(source, receipts)
        val found = workflow(rows)
        if (found == null) {
            return discovery(rows).first?.let { call("github_ci", it, tools) }
        }
        val sha = root(source).text("commit_sha")
        if (!sha.matches(Regex("[a-f0-9]{40}"))) return null
        val arguments = definitionRead(sha)
        return if (prior("github_read", arguments, rows) == null) call("github_read", arguments, tools) else null
    }

    fun plan(creationArguments: JsonObject): JsonObject? = (creationArguments["fixture_workflow"] as? JsonObject)?.takeIf { value ->
        (creationArguments["fixture_resources"] as? JsonArray)?.contains(JsonPrimitive(RESOURCE)) == true &&
            value.text("state") == "READY" &&
            value.text("blocker_code") == "NONE" &&
            value.id("workflow_id") != null &&
            value.text("path") == PATH &&
            value.text("definition_sha256") == DEFINITION_SHA256 &&
            value.text("definition_blob_sha") == DEFINITION_BLOB_SHA &&
            value.text("source_sha") == creationArguments.text("expected_head_sha") &&
            value.text("registration_receipt").isNotBlank() &&
            value.text("definition_receipt").isNotBlank()
    }

    fun planSchema() = buildJsonObject {
        put("type", "object")
        put("additionalProperties", false)
        put(
            "properties",
            buildJsonObject {
                mapOf("state" to "READY", "blocker_code" to "NONE", "path" to PATH, "definition_sha256" to DEFINITION_SHA256, "definition_blob_sha" to DEFINITION_BLOB_SHA).forEach { (key, value) ->
                    put(key, buildJsonObject { put("enum", JsonArray(listOf(JsonPrimitive(value)))) })
                }
                put(
                    "workflow_id",
                    buildJsonObject {
                        put("type", "integer")
                        put("minimum", 1)
                    }
                )
                put(
                    "source_sha",
                    buildJsonObject {
                        put("type", "string")
                        put("pattern", "^[a-f0-9]{40}$")
                    }
                )
                listOf("registration_receipt", "definition_receipt").forEach { key ->
                    put(
                        key,
                        buildJsonObject {
                            put("type", "string")
                            put("minLength", 1)
                            put("maxLength", 200)
                        }
                    )
                }
                put("default_branch_registration_rechecked_before_dispatch", buildJsonObject { put("enum", JsonArray(listOf(JsonPrimitive(true)))) })
            }
        )
        put("required", JsonArray(listOf("state", "blocker_code", "path", "source_sha", "workflow_id", "definition_sha256", "definition_blob_sha", "registration_receipt", "definition_receipt", "default_branch_registration_rechecked_before_dispatch").map(::JsonPrimitive)))
    }

    fun dispatch(plan: JsonObject, branch: String, head: String) = buildJsonObject {
        put("action", "dispatch")
        put("workflow_id", requireNotNull(plan.id("workflow_id")))
        put("ref", branch)
        put("expected_head_sha", head)
        put("execution_id", "fixture-dispatch-" + GitHubEvidenceBook.digest("$branch|$head|${plan.id("workflow_id")}").take(24))
        put("inputs", inputs(branch, head))
    }
    private fun inspect(plan: JsonObject, branch: String, head: String, run: Long, phase: Int) = buildJsonObject {
        put("action", if (phase == 2) "status" else "run")
        put("run_id", run)
        put("workflow_id", requireNotNull(plan.id("workflow_id")))
        put("ref", branch)
        put("expected_head_sha", head)
        put("verify_live", true)
        if (phase != 0) put("run_attempt", 1)
    }
    private fun waitFor(head: String, run: Long, seconds: Int) = buildJsonObject {
        put("run_id", run)
        put("run_attempt", 1)
        put("commit_sha", head)
        put("wait_timeout_seconds", seconds)
    }
    private fun jobs(plan: JsonObject, branch: String, head: String, run: Long) = buildJsonObject {
        put("action", "jobs")
        put("run_id", run)
        put("run_attempt", 1)
        put("workflow_id", requireNotNull(plan.id("workflow_id")))
        put("ref", branch)
        put("expected_head_sha", head)
        put("page", 1)
        put("per_page", 100)
        put("verify_live", true)
    }
    fun cancellation(plan: JsonObject, branch: String, head: String, run: Long) = buildJsonObject {
        put("action", "cancel")
        put("run_id", run)
        put("run_attempt", 1)
        put("workflow_id", requireNotNull(plan.id("workflow_id")))
        put("ref", branch)
        put("expected_head_sha", head)
        put("execution_id", "fixture-cancel-" + GitHubEvidenceBook.digest("$branch|$head|$run").take(24))
    }
    fun available(tools: List<AgentToolDefinition>): Boolean {
        val branch = "codex-self-test/" + "a".repeat(20)
        val sha = "a".repeat(40)
        val plan = buildJsonObject { put("workflow_id", 1) }
        return listOf(dispatch(plan, branch, sha), inspect(plan, branch, sha, 1, 0), inspect(plan, branch, sha, 1, 1), inspect(plan, branch, sha, 1, 2), jobs(plan, branch, sha, 1), cancellation(plan, branch, sha, 1), workflowList())
            .all { tool("github_ci", it, tools) != null } &&
            tool("github_watch_checks", waitFor(sha, 1, 30), tools) != null &&
            tool("github_read", definitionRead(sha), tools) != null
    }

    fun requested(tools: List<AgentToolDefinition>): Boolean = tool("github_ci", dispatch(buildJsonObject { put("workflow_id", 1) }, "codex-self-test/" + "a".repeat(20), "a".repeat(40)), tools) != null

    fun runMatches(run: JsonObject, plan: JsonObject, branch: String, head: String, runId: Long): Boolean = run.id("id") == runId &&
        run.id("workflow_id") == plan.id("workflow_id") &&
        run.text("head_sha") == head &&
        run.text("head_branch") == branch &&
        run.text("event") == "workflow_dispatch" &&
        run.text("path").substringBefore('@') == PATH &&
        run.id("run_attempt") == 1L
    fun terminal(run: JsonObject) = run.text("status") == "completed" && run.text("conclusion") in conclusions
    fun acceptedRun(receipt: JsonObject): Long? {
        if (receipt.text("status") != "accepted" || receipt["upstream_completed"] != JsonPrimitive(true)) return null
        val body = receipt["receipt"] as? JsonObject ?: return null
        val id = body.id("workflow_run_id") ?: return null
        val continuation = receipt["continuation"] as? JsonObject
        return id.takeIf { continuation?.id("run_id")?.let { it == id } != false }
    }

    private data class Progress(val checkpoint: JsonObject, val nextFamily: String? = null, val nextArguments: JsonObject? = null)
    private fun progress(creation: JsonObject, head: String, observations: List<JsonObject>, allowCreate: Boolean, cleanupOnly: Boolean): Progress {
        val arguments = args(creation)
        val plan = plan(arguments) ?: return Progress(
            buildJsonObject {
                put("kind", RESOURCE)
                put("creation_attempted", false)
                put("final_state_verified", true)
                put("exercised", false)
                put("cleanup_status", "NOT_SELECTED")
                put("cleanup_call_reserve", 0)
            }
        )
        val branch = arguments.text("branch")
        val rows = scope(creation, observations)
        val dispatchArguments = dispatch(plan, branch, head)
        val sent = prior("github_ci", dispatchArguments, rows)
        val unsent = sent?.let(GitHubTransportRecovery::provenNoMutation) == true
        val runId = sent?.takeIf(::successful)?.let { acceptedRun(root(it)) }
        var observed: JsonObject? = null
        var finalReceipt: JsonObject? = null
        var cancelled: JsonObject? = null
        var nextFamily: String? = null
        var nextArguments: JsonObject? = null
        var blocker = "NONE"
        fun next(family: String, args: JsonObject) {
            nextFamily = family
            nextArguments = args
        }
        if (sent == null) {
            if (allowCreate && !cleanupOnly) next("github_ci", dispatchArguments)
        } else if (!unsent && runId == null) {
            blocker = "FIXTURE_WORKFLOW_RUN_ASSOCIATION_UNVERIFIED"
        } else if (runId != null) {
            val following = after(requireNotNull(sent), rows)
            val initialArgs = inspect(plan, branch, head, runId, 0)
            val initial = prior("github_ci", initialArgs, following)
            fun matching(receipt: JsonObject?): JsonObject? = receipt?.takeIf(::successful)?.let(::root)?.takeIf { runMatches(it, plan, branch, head, runId) }
            observed = matching(initial)
            if (initial == null) {
                next("github_ci", initialArgs)
            } else if (observed == null) {
                blocker = "FIXTURE_WORKFLOW_IDENTITY_CHANGED"
            } else if (terminal(observed)) {
                finalReceipt = initial
            } else if (observed.text("status") !in activeStates) {
                blocker = "FIXTURE_WORKFLOW_STATE_UNVERIFIED"
            } else {
                val waiting = waitFor(head, runId, 30)
                val waited = prior("github_watch_checks", waiting, after(initial, following))
                val currentArgs = inspect(plan, branch, head, runId, 1)
                val current = waited?.let { prior("github_ci", currentArgs, after(it, following)) }
                if (waited == null) {
                    next("github_watch_checks", waiting)
                } else if (current == null) {
                    next("github_ci", currentArgs)
                } else {
                    observed = matching(current)
                    if (observed == null) {
                        blocker = "FIXTURE_WORKFLOW_IDENTITY_CHANGED"
                    } else if (terminal(observed)) {
                        finalReceipt = current
                    } else if (observed.text("status") !in activeStates) {
                        blocker = "FIXTURE_WORKFLOW_STATE_UNVERIFIED"
                    } else {
                        val cancelArgs = cancellation(plan, branch, head, runId)
                        cancelled = prior("github_ci", cancelArgs, after(current, following))
                        if (cancelled == null) {
                            next("github_ci", cancelArgs)
                        } else {
                            val cleanupWaitArgs = waitFor(head, runId, 5)
                            val cleanupWait = prior("github_watch_checks", cleanupWaitArgs, after(cancelled, following))
                            val finalArgs = inspect(plan, branch, head, runId, 2)
                            val final = cleanupWait?.let { prior("github_ci", finalArgs, after(it, following)) }
                            if (cleanupWait == null) {
                                next("github_watch_checks", cleanupWaitArgs)
                            } else if (final == null) {
                                next("github_ci", finalArgs)
                            } else {
                                observed = matching(final)
                                if (observed != null && terminal(observed)) finalReceipt = final else blocker = if (observed == null) "FIXTURE_WORKFLOW_IDENTITY_CHANGED" else "FIXTURE_WORKFLOW_CLEANUP_PENDING"
                            }
                        }
                    }
                }
            }
        }
        val finished = finalReceipt != null
        val jobsRequired = finished && observed?.text("conclusion") == "success"
        var jobsReceipt: JsonObject? = null
        var jobsVerified = false
        var jobsContinuation: JsonObject? = null
        if (jobsRequired && runId != null) {
            val arguments = jobs(plan, branch, head, runId)
            val following = after(requireNotNull(sent), rows)
            jobsReceipt = prior("github_ci", arguments, following)
            if (jobsReceipt == null) {
                next("github_ci", arguments)
            } else {
                val page = root(jobsReceipt)
                val terminalBeforeJobs = following.takeWhile { it !== jobsReceipt && it != jobsReceipt }.any { receipt ->
                    successful(receipt) && receipt.text("tool").githubOperationFamily() == "github_ci" && args(receipt).text("action") in setOf("run", "status") && root(receipt).let { runMatches(it, plan, branch, head, runId) && terminal(it) && it.text("conclusion") == "success" }
                }
                val sameRun = page.id("run_id") == runId && page.id("run_attempt") == 1L && page.id("workflow_id") == plan.id("workflow_id") && page.text("head_sha") == head && page.text("head_branch") == branch && page.text("event") == "workflow_dispatch" && page.text("path").substringBefore('@') == PATH
                val completeJobs = if (successful(jobsReceipt) && terminalBeforeJobs && sameRun && page.id("page") == 1L && page.id("per_page") == 100L && page["pagination_inconsistent"] != JsonPrimitive(true)) GitHubWorkflowJobEvidence.completeJobs(listOf(page)) else null
                jobsVerified = completeJobs != null && completeJobs.all { it.id("id") != null && it.id("run_id") == runId && it.text("head_sha") == head && it.text("status") == "completed" && it.text("conclusion") in setOf("success", "skipped", "neutral") }
                if (!jobsVerified) {
                    blocker = if (successful(jobsReceipt) && !sameRun) "FIXTURE_WORKFLOW_JOBS_IDENTITY_CHANGED" else "FIXTURE_WORKFLOW_JOBS_UNVERIFIED"
                    jobsContinuation = arguments
                }
            }
        }
        val workflowSucceeded = jobsRequired && jobsVerified
        val exercised = workflowSucceeded || finished && cancelled != null && observed?.text("conclusion") == "cancelled"
        if (finished && !jobsRequired && !exercised) blocker = "FIXTURE_WORKFLOW_FAILED"
        val checkpoint = buildJsonObject {
            put("kind", RESOURCE)
            put("branch", branch)
            put("workflow_id", plan.getValue("workflow_id"))
            put("definition_sha256", DEFINITION_SHA256)
            put("head_sha", head)
            put("creation_attempted", sent != null)
            put("creation_not_dispatched", unsent)
            put("ownership_verified", runId != null)
            put("ownership_read_verified", observed != null)
            put("final_state_verified", sent == null || unsent || finished)
            put("exercised", exercised)
            put("workflow_succeeded", workflowSucceeded)
            put("jobs_required", jobsRequired)
            put("attempt_jobs_verified", jobsVerified)
            put("verification_pending", jobsRequired && !jobsVerified)
            put(
                "cleanup_status",
                if (finished) {
                    "TERMINAL_RETAINED"
                } else if (sent == null) {
                    "NOT_CREATED"
                } else if (unsent) {
                    "NOT_CREATED_VERIFIED"
                } else {
                    "PENDING_OR_BLOCKED"
                }
            )
            put(
                "cleanup_call_reserve",
                if (jobsRequired && !jobsVerified) {
                    1
                } else if (sent == null || unsent || finished) {
                    0
                } else {
                    CLEANUP_RESERVE
                }
            )
            put("blocker_code", blocker)
            put("retention", "The terminal workflow run and logs remain as an audit record. Synthetic artifacts use the reviewed one-day retention. This does not verify an Android build or device execution.")
            runId?.let {
                put("run_id", it)
                put("run_attempt", 1)
            }
            observed?.get("status")?.let { put("run_status", it) }
            observed?.get("conclusion")?.let { put("run_conclusion", it) }
            sent?.get("receipt_id")?.let { put("creation_receipt", it) }
            cancelled?.get("receipt_id")?.let { put("cleanup_receipt", it) }
            finalReceipt?.get("receipt_id")?.let { put("verification_receipt", it) }
            jobsReceipt?.get("receipt_id")?.let { put("jobs_receipt", it) }
            put("mutation_receipts", JsonArray(if (finished) listOfNotNull(sent?.get("receipt_id"), cancelled?.get("receipt_id")) else emptyList()))
            put("reconciled_mutation_receipts", JsonArray(if (finished && cancelled?.let(::successful) == false) listOfNotNull(cancelled["receipt_id"]) else emptyList()))
            if (blocker == "FIXTURE_WORKFLOW_CLEANUP_PENDING" && runId != null) {
                put(
                    "continuation_call",
                    buildJsonObject {
                        put("tool", "github_ci")
                        put("arguments", inspect(plan, branch, head, runId, 2))
                    }
                )
            }
            jobsContinuation?.let { arguments ->
                put(
                    "continuation_call",
                    buildJsonObject {
                        put("tool", "github_ci")
                        put("arguments", arguments)
                    }
                )
            }
        }
        return Progress(checkpoint, nextFamily, nextArguments)
    }

    fun checkpoint(creation: JsonObject, head: String, observations: List<JsonObject>): JsonObject? = plan(args(creation))?.let { progress(creation, head, observations, false, true).checkpoint }
    fun next(creation: JsonObject, head: String, tools: List<AgentToolDefinition>, observations: List<JsonObject>, allowCreate: Boolean, cleanupOnly: Boolean): GitHubCollaborationFixture.Step {
        if (plan(args(creation)) == null) return GitHubCollaborationFixture.Step(null, true)
        val result = progress(creation, head, observations, allowCreate, cleanupOnly)
        val next = result.nextFamily?.let { call(it, requireNotNull(result.nextArguments), tools) }
        val settled = result.nextFamily == null && result.checkpoint["final_state_verified"] == JsonPrimitive(true) && (result.checkpoint["creation_attempted"] == JsonPrimitive(true) || cleanupOnly) && (cleanupOnly || result.checkpoint["verification_pending"] != JsonPrimitive(true))
        return GitHubCollaborationFixture.Step(next, settled)
    }

    fun disclosure(plan: JsonObject, branch: String) = buildJsonObject {
        put("phase", "DISPATCH_VERIFY_AND_CLEANUP_OWNED_WORKFLOW")
        put("tool", "github_ci")
        put("workflow", plan)
        put("ref", branch)
        put("expected_head", "Last verified owned fixture commit, supplied as exact expected_head_sha")
        put("inputs", inputs(branch, "<last verified owned commit SHA>"))
        put("operations", JsonArray(listOf("dispatch once", "read exact returned run", "inline wait up to 30 seconds", "fresh run/attempt check", "cancel only this owned active run if needed", "inline wait up to 5 seconds", "verify terminal state", "verify one complete bounded jobs page for the exact successful run and attempt").map(::JsonPrimitive)))
        put("cleanup", "Delete the owned branch only after independently verifying the run is terminal. Unknown dispatch identity or pending cancellation retains the branch and cleanup obligation; it never dispatches a replacement.")
        put("retention", "Terminal run/log audit records remain. The synthetic artifact expires after one day; no run deletion is planned.")
        put("safety", "Only the reviewed dedicated workflow definition, registered on the default branch and present at the exact owned SHA; no arbitrary workflow, checkout, user code, environment, secret or write-scoped token.")
    }
}
