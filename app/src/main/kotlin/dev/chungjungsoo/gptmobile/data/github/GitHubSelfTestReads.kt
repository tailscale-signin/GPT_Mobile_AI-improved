package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationArguments
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Dependency-aware smoke reads. Identifiers retain the resource type that supplied them. */
internal object GitHubSelfTestReads {
    /** Selectors come from successful PR operations in the admitted workspace. A fixture
     * or historical PR may demonstrate a read capability, but never becomes a write target. */
    fun pullNumber(receipts: List<JsonObject>): JsonPrimitive? {
        val retired = GitHubSelfTestFixtures.retiredReadPredicate(receipts.mapIndexed { index, receipt -> index.toString() to receipt }.toMap())
        return GitHubSelfTestPullReads.select(receipts.filterNot(retired))?.row?.get("number") as? JsonPrimitive
    }

    fun next(tools: List<AgentToolDefinition>, receipts: List<JsonObject>): ProviderEvent.ToolCall? = available(tools, receipts).firstOrNull()

    /** Compute dependency recipes once per checklist, rather than once per capability row. */
    fun available(tools: List<AgentToolDefinition>, receipts: List<JsonObject>, task: String = ""): List<ProviderEvent.ToolCall> {
        val ready = mutableListOf<ProviderEvent.ToolCall>()
        val retiredRead = GitHubSelfTestFixtures.retiredReadPredicate(receipts.mapIndexed { index, receipt -> index.toString() to receipt }.toMap())
        val selected = GitHubSelfTestPrerequisites.selected(receipts)
        // Supplemental source repositories cannot supply identifiers or completed
        // reads for smoke tests executed in the selected workspace. The same
        // boundary applies to every dependency and to prior-action suppression;
        // a foreign successful read cannot consume this task's unexecuted read.
        val includesPull = GitHubRepresentativeScope.includesPull(task)
        val branchSample = if (includesPull) null else selected?.let { GitHubRepresentativeScope.BranchSample(it) }
        val observations = (selected?.receipts ?: receipts).filter {
            it["trusted"] == JsonPrimitive(true) &&
                it["verification_eligible"] != JsonPrimitive(false) &&
                it["repository_role"] != JsonPrimitive("READ_SOURCE") &&
                (includesPull || it.text("tool").githubOperationFamily() != "github_pr") &&
                branchSample?.accepts(it) != false &&
                !retiredRead(it)
        }
        GitHubPolicyReadRecovery.next(tools, observations)?.let { ready += it }
        ready += GitHubSelfTestGraph.available(tools, observations, GitHubChecklistScope.boundedConformance(task))
        // Old receipts may retain a count and only the first inventory row. Reacquire
        // their exact read once under today's authorization; never synthesize the lost rows.
        observations.forEachIndexed { index, receipt ->
            if (receipt["success"] != JsonPrimitive(true) || (receipt["result"] as? JsonObject)?.get("observationTruncated") != JsonPrimitive(true)) return@forEachIndexed
            val args = receipt["arguments"] as? JsonObject ?: return@forEachIndexed
            val name = receipt.text("tool")
            if (args.text("action") !in setOf("runs", "workflows", "jobs", "commits", "list", "tags", "branches") || "view_cursor" in args || !dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(name, args)) return@forEachIndexed
            val id = "inventory-source-" + GitHubEvidenceBook.digest("${receipt.text("binding")}|${receipt.text("receipt_id")}|$name|$args").take(24)
            if (observations.any { it.text("call_id") == id || it.text("call_id").startsWith("$id-") } ||
                observations.drop(index + 1).any { it.text("tool") == name && (it["arguments"] == args || GitHubActionIdentity.matches(name, args, it)) }
            ) {
                return@forEachIndexed
            }
            val tool = tools.firstOrNull { it.modelVisible && it.name == name && valid(it, args) } ?: return@forEachIndexed
            ready += ProviderEvent.ToolCall(id, tool.name, args)
        }
        val selectorTools = listOf("github_issue", "github_release", "github_pr").associateWith { family ->
            githubFamilyTools(tools, family).firstOrNull()?.name
        }
        fun roots(tool: String, action: String? = null) = observations.filter {
            it["success"] == JsonPrimitive(true) &&
                it.text("tool").githubOperationFamily() == tool &&
                (tool == "github_context" || selectorTools[tool]?.githubReadFacadeMatches(it.text("tool")) == true) &&
                (action == null || (it["arguments"] as? JsonObject)?.text("action") == action)
        }.mapNotNull(GitHubInventoryObservation::planningRoot).asReversed()
        fun records(tool: String, action: String, vararg fields: String) = roots(tool, action).flatMap { root ->
            fields.firstNotNullOfOrNull { root[it] as? JsonArray }.orEmpty().filterIsInstance<JsonObject>()
        }
        val status = roots("github_context", "status").firstOrNull()
        val sha = (status?.get("commit_sha") as? JsonPrimitive)?.takeIf { it.content.matches(Regex("[a-fA-F0-9]{40}")) }
        val branch = status?.get("branch") ?: status?.get("ref")
        val pull = GitHubSelfTestPullReads.select(
            observations.filter {
                it.text("tool").githubOperationFamily() != "github_pr" || selectorTools["github_pr"]?.githubReadFacadeMatches(it.text("tool")) == true
            }
        )
        val pr = pull?.row
        val rejectedHead = GitHubSelfTestPullReads.rejectedHead(pull, observations)
        val active = GitHubSelfTestPullReads.activeHead(pull, observations)
        val ciHead = if (rejectedHead) null else active ?: sha
        val workflowJobs = GitHubSelfTestWorkflowJobs.select(observations, ciHead)
        val currentRuns = workflowJobs.runs
        val run = currentRuns.firstOrNull { it.text("status") == "completed" && it.text("conclusion") in setOf("success", "failure", "timed_out", "action_required") }
            ?: currentRuns.firstOrNull { it.text("status") != "completed" }
            ?: currentRuns.firstOrNull()
        // Failure analysis has its own prerequisite. A successful run selected
        // for ordinary inspection must not hide a different observed failed run.
        val failedRun = currentRuns.firstOrNull { it.text("status") == "completed" && it.text("conclusion") in setOf("failure", "timed_out") }
        val job = workflowJobs.job
        val needsJobDependency = GitHubSelfTestWorkflowJobs.needsJobDependency(tools, observations)
        val jobsRun = if (needsJobDependency) workflowJobs.nextRun else run
        ready += GitHubSelfTestPullReads.recover(tools, observations, pull)
        // A malformed first row cannot strand usable authorized selectors later on
        // the page. Prefer an open issue, even when page two contains older rows.
        val issues = records("github_issue", "list", "items", "issues").filter { "pull_request" !in it && it.positiveId("number") != null }
        val issue = issues.firstOrNull { it.text("state") == "open" } ?: issues.firstOrNull()
        val milestone = records("github_issue", "milestones", "items", "milestones").firstOrNull { it.positiveId("number") != null }
        val releases = records("github_release", "list", "items", "releases")
        val release = releases.firstOrNull { it.positiveId("id") != null }
            ?: releases.firstOrNull { it["draft"] != JsonPrimitive(true) && it.selector("tag_name") != null }
            ?: releases.firstOrNull { it.selector("tag_name") != null }
            ?: roots("github_release", "status").firstNotNullOfOrNull { root ->
                (root["release"] as? JsonObject)?.takeIf { it["tag_name"] is JsonPrimitive }
                    ?: root.takeIf { it["published"] == JsonPrimitive(true) && it["tag_name"] is JsonPrimitive }
            }
        val tag = records("github_release", "tags", "items", "tags").firstNotNullOfOrNull { it.selector("name") }
        val path = GitHubInventoryObservation.searchPath(observations) ?: roots("github_context", "index").firstNotNullOfOrNull { index ->
            val sample = index["sample_source"] as? JsonObject
            (sample?.get("path") as? JsonPrimitive)?.takeIf {
                sha != null &&
                    index["commit_sha"] == sha &&
                    it.isString &&
                    it.content.isWorkspacePath() &&
                    GitHubInventoryQuery.commitSha(sample["sha"]) != null
            }
        }
        if (path == null) legacySearchSource(tools, observations)?.let { ready += it }
        val recipes = buildList<Pair<String, JsonObject>> {
            fun recipe(tool: String, action: String, vararg fields: Pair<String, JsonElement?>) {
                add(
                    tool to buildJsonObject {
                        put("action", action)
                        if (tools.any { it.name.githubOperationFamily() == tool && (it.inputSchema["properties"] as? JsonObject)?.containsKey("per_page") == true }) {
                            if (GitHubChecklistScope.boundedConformance(task) && GitHubPaginationConformance.collection(tool, buildJsonObject { put("action", action) })) {
                                put("per_page", 10)
                            } else if (tool in setOf("github_issue", "github_release") && action in setOf("list", "tags")) {
                                put("per_page", 100)
                            }
                        }
                        if (tool == "github_issue" && action == "list" && tools.any { it.name.githubOperationFamily() == tool && (it.inputSchema["properties"] as? JsonObject)?.containsKey("direction") == true }) {
                            put("sort", "created")
                            put("direction", "desc")
                        }
                        fields.forEach { (key, value) -> value?.let { put(key, it) } }
                    }
                )
            }
            if (active != null && pr != null) {
                recipe("github_context", "checks", "commit_sha" to active, "per_page" to JsonPrimitive(100))
                GitHubSelfTestPullReads.comparisonBase(pr, active)?.let { base ->
                    recipe("github_context", "changes", "base_sha" to base, "commit_sha" to active)
                }
                recipe("github_ci", "runs", "commit_sha" to active, "per_page" to JsonPrimitive(100))
            }
            listOf("resolve", "index", "efficiency", "capabilities", "repository", "recovery").forEach { recipe("github_context", it) }
            listOf("capabilities", "status").forEach { action ->
                GitHubRepositoryReadiness.read(action, tools, observations)?.arguments?.let { add("github_repository" to it) }
            }
            if (sha != null) {
                recipe("github_context", "commit", "commit_sha" to sha)
                recipe("github_context", "commit_search", "query" to JsonPrimitive("hash:${sha.content}"))
            }
            if (branch != null) listOf("branch", "branch_dependencies").forEach { recipe("github_context", it, "branch" to branch) }
            // The programmer workspace is pinned to one repository; account-wide discovery is outside its scope.
            recipe("github_search", "search", "query" to JsonPrimitive("README"), "mode" to JsonPrimitive("paths"), "commit_sha" to sha)
            if (path != null) {
                recipe(
                    "github_read",
                    "ranges",
                    "commit_sha" to sha,
                    "ranges" to JsonArray(
                        listOf(
                            buildJsonObject {
                                put("path", path)
                                put("start_line", 1)
                                put("end_line", 200)
                            }
                        )
                    )
                )
                // Exercise aliases explicitly on the observed path, without scanning the repository again.
                recipe("github_search", "search_repository", "query" to path, "mode" to JsonPrimitive("paths"), "path_suffix" to path, "commit_sha" to sha)
                recipe("github_search", "search_code", "query" to JsonPrimitive("the"), "mode" to JsonPrimitive("literal"), "path_suffix" to path, "commit_sha" to sha)
            }
            recipe("github_issue", "list", "state" to JsonPrimitive("all"))
            // Milestone discovery is repository-scoped. Its detail selector must
            // come from that inventory, never from an issue or pull request ID.
            recipe("github_issue", "milestones", "state" to JsonPrimitive("all"))
            milestone?.get("number")?.let { recipe("github_issue", "milestone", "milestone_number" to it) }
            listOf("tags", "list").forEach { recipe("github_release", it) }
            (release?.selector("tag_name") ?: tag)?.let { recipe("github_release", "status", "tag_name" to it) }
            tag?.let { recipe("github_release", "tag", "tag_name" to it) }
            val releaseId = release?.positiveId("id")
            if (releaseId != null && tools.any { it.name.githubOperationFamily() == "github_release" && (it.inputSchema["properties"] as? JsonObject)?.containsKey("release_id") == true }) {
                recipe("github_release", "detail", "release_id" to releaseId)
            } else {
                release?.selector("tag_name")?.takeIf { release["draft"] != JsonPrimitive(true) }?.let { recipe("github_release", "detail", "tag_name" to it) }
            }
            // Actions inventory includes deleted and generated workflows. Discover definitions
            // from the pinned source tree instead of assuming the first live ID exists there.
            if (sha != null) recipe("github_ci", "definitions", "commit_sha" to sha)
            run?.get("id")?.let { id ->
                listOf("run", "status", "artifacts").forEach { recipe("github_ci", it, "run_id" to id, "expected_head_sha" to ciHead) }
            }
            if (ciHead != null) {
                add(
                    "github_watch_checks" to buildJsonObject {
                        val runId = run?.get("id")
                        if (runId == null) put("all_checks", true) else put("run_id", runId)
                        put("commit_sha", ciHead)
                        put("wait_timeout_seconds", GitHubBoundedCheckWait.CHECKLIST_SECONDS)
                    }
                )
            }
            jobsRun?.get("id")?.let { id -> recipe("github_ci", "jobs", "run_id" to id, "run_attempt" to jobsRun["run_attempt"], "expected_head_sha" to ciHead) }
            if (ciHead != null) {
                // The native failure query supports an exact revision without a run ID.
                // Its no_failed_run response exercises the query, not failure repair.
                recipe("github_ci", "failure", "run_id" to failedRun?.get("id"), "expected_head_sha" to ciHead)
            }
            workflowJobs.metadataJob?.let { metadata ->
                recipe("github_ci", "job", "job_id" to metadata["id"], "run_id" to metadata["run_id"], "run_attempt" to metadata["run_attempt"], "expected_head_sha" to ciHead)
            }
            job?.get("id")?.let { id ->
                recipe("github_ci", "logs", "job_id" to id, "run_id" to job["run_id"], "run_attempt" to job["run_attempt"], "expected_head_sha" to ciHead, "start_line" to JsonPrimitive(1), "end_line" to JsonPrimitive(40))
            }
            pr?.get("number")?.let { id ->
                val head = ((pr["head"] as? JsonObject)?.get("sha") ?: pr["head_sha"]) as? JsonPrimitive
                val expected = head?.takeIf { it.content.matches(Regex("[a-fA-F0-9]{40}")) }
                val supportsHead = tools.any { it.name.githubOperationFamily() == "github_pr" && (it.inputSchema["properties"] as? JsonObject)?.containsKey("expected_head_sha") == true }
                listOf("headers", "context", "comments", "reviews", "threads", "agent_merge_status").forEach { action ->
                    val supportsHealth = tools.any {
                        it.name.githubOperationFamily() == "github_pr" && (it.inputSchema["properties"] as? JsonObject)?.containsKey("include_health") == true
                    }
                    val qualify = action == "context" && active != null && supportsHealth
                    recipe(
                        "github_pr",
                        action,
                        "pull_number" to id,
                        "expected_head_sha" to expected.takeIf { supportsHead && action != "agent_merge_status" },
                        "include_health" to JsonPrimitive(true).takeIf { qualify }
                    )
                }
            }
            recipe("github_pr", "copilot_tasks")
            records("github_pr", "copilot_tasks", "tasks").firstNotNullOfOrNull { observed ->
                listOf("gateway_job_id", "request_id", "task_id", "id").firstNotNullOfOrNull { key ->
                    observed.selector(key)?.takeIf {
                        it.content.length <= 256 && (key != "request_id" || it.content.matches(Regex("[A-Za-z0-9_.:-]{1,80}")))
                    }?.let { (if (key == "id") "task_id" else key) to it }
                }
            }?.let { recipe("github_pr", "copilot_task_status", it) }
            issue?.get("number")?.let { id ->
                listOf("headers", "context", "comments", "history", "dependencies", "dependents").forEach { recipe("github_issue", it, "issue_number" to id) }
            }
        }
        for ((name, recipe) in recipes) {
            if (name == "github_pr" && ready.any { it.name.githubOperationFamily() == name && it.arguments["action"] == recipe["action"] && it.arguments["pull_number"] == recipe["pull_number"] }) continue
            val pullRead = name == "github_pr" && recipe.text("action") in setOf("headers", "context", "comments", "reviews", "threads")
            if (pullRead && rejectedHead) continue
            // The compact inspection facade deliberately omits comments, reviews
            // and threads. The full facade may use its observed PR selector only
            // on the same connection; an exact tool-name match strands those reads.
            val tool = githubFamilyTools(tools, name).firstOrNull {
                valid(it, recipe) && (!pullRead || pull?.receipt?.text("tool")?.githubReadFacadeMatches(it.name) == true)
            } ?: continue
            // A live-required capability should make its first admissible read
            // live. Re-reading every cached inventory page wastes the fixture
            // and verification budget without increasing capability coverage.
            val args = if (GitHubTestChecklist.requiresLiveTransport(name, recipe.text("action")) && (tool.inputSchema["properties"] as? JsonObject)?.containsKey("verify_live") == true) {
                JsonObject(recipe + ("verify_live" to JsonPrimitive(true)))
            } else {
                recipe
            }
            val prior = observations.filter {
                val previous = it["arguments"] as? JsonObject
                val revisionScoped = args.text("action") in setOf("checks", "changes", "runs")
                val sameRevision = previous?.get("commit_sha") == active && previous?.get("base_sha") == args["base_sha"]
                val matchesActiveRead = active == null || !revisionScoped || sameRevision
                val headScoped = name in setOf("github_ci", "github_watch_checks") &&
                    ("expected_head_sha" in args || name == "github_watch_checks")
                val sameHead = (previous?.get("expected_head_sha") ?: previous?.get("commit_sha")) == active
                val matchesHead = active == null || !headScoped || sameHead
                tool.name.githubReadFacadeMatches(it.text("tool")) &&
                    previous?.text("action") == args.text("action") &&
                    matchesActiveRead &&
                    matchesHead &&
                    (
                        !pullRead ||
                            previous["pull_number"] == args["pull_number"] &&
                            it["binding"] == pull?.receipt?.get("binding") &&
                            it["repository"] == pull?.receipt?.get("repository") &&
                            (it["success"] != JsonPrimitive(true) || args["expected_head_sha"] !is JsonPrimitive || GitHubSelfTestPullReads.observedAt(it, args["expected_head_sha"] as JsonPrimitive))
                        )
            }
            val legacyEmptyTasks = name == "github_pr" &&
                args.text("action") == "copilot_tasks" &&
                prior.singleOrNull()?.let { failed ->
                    val result = GitHubInventoryObservation.planningRoot(failed)
                    failed.text("error_code") == "GITHUB_PAGINATION_INCOMPLETE" &&
                        failed["success"] != JsonPrimitive(true) &&
                        result?.get("schema") == JsonPrimitive("github.copilot-task.v1") &&
                        result["tasks"] == JsonArray(emptyList()) &&
                        result["reason"] == JsonPrimitive("MISSING_REMOTE_RECORD_COLLECTION") &&
                        result["upstream_has_more"] == JsonPrimitive(false) &&
                        result["has_more"] == JsonPrimitive(false) &&
                        (failed["arguments"] == args || GitHubActionIdentity.matches(tool.name, args, failed))
                } == true
            if (prior.isNotEmpty()) {
                val additionalJobs = name == "github_ci" &&
                    args.text("action") == "jobs" &&
                    needsJobDependency &&
                    workflowJobs.nextRun?.get("id") == args["run_id"] &&
                    prior.all { it["success"] == JsonPrimitive(true) }
                if (!legacyEmptyTasks && prior.any { !additionalJobs && it["success"] == JsonPrimitive(true) || it["arguments"] == args || GitHubActionIdentity.matches(tool.name, args, it) }) continue
                // Correct legacy planner arguments once. Authorization failures never
                // unlock another attempt, and absent logs get only one alternate job.
                val correctable = when (name to args.text("action")) {
                    "github_pr" to "copilot_tasks" -> legacyEmptyTasks
                    "github_pr" to "agent_merge_status" -> prior.singleOrNull()?.let { failed ->
                        val previous = failed["arguments"] as? JsonObject ?: return@let false
                        val corrected = JsonObject(previous - "expected_head_sha")
                        failed.text("error_code") == "INVALID_ARGUMENTS" &&
                            failed["dispatched"] == JsonPrimitive(false) &&
                            "expected_head_sha" in previous &&
                            (corrected == args || GitHubActionIdentity.matches(tool.name, args, JsonObject(failed + ("arguments" to corrected))))
                    } == true
                    "github_release" to "status", "github_ci" to "definitions" -> prior.all { it.text("error_code") == "INVALID_ARGUMENTS" }
                    "github_release" to "detail" -> prior.singleOrNull()?.let { failed ->
                        val previous = failed["arguments"] as? JsonObject
                        "release_id" in args &&
                            failed.text("error_code") == "GITHUB_NOT_FOUND_OR_HIDDEN" &&
                            previous?.get("tag_name") is JsonPrimitive &&
                            previous["tag_name"] == release?.get("tag_name") &&
                            "release_id" !in previous
                    } == true
                    "github_ci" to "jobs" -> additionalJobs
                    "github_ci" to "logs" -> prior.size == 1 && prior.single().text("error_code") == "GITHUB_NOT_FOUND_OR_HIDDEN"
                    else -> false
                }
                if (!correctable) continue
            }
            if (!valid(tool, args)) continue
            val prefix = if (legacyEmptyTasks) "copilot-empty-list-recheck-" else "checklist-"
            ready += ProviderEvent.ToolCall(prefix + GitHubEvidenceBook.digest("${tool.name}:$args").take(24), tool.name, args)
        }
        return ready.filter { call -> tools.any { it.name == call.name && valid(it, call.arguments) } }.sortedBy(::priority)
    }

    /** Family schemas contain fields shared by several actions; dispatch also enforces the chosen action. */
    internal fun valid(tool: AgentToolDefinition, args: JsonObject): Boolean = ToolArgumentValidator.errors(args, tool.inputSchema).isEmpty() &&
        (args.keys == setOf("view_cursor") || GitHubOperationArguments.errors(tool.name.githubOperationFamily(), args).isEmpty())

    /** Reacquire one lost selector under the existing budget; no missing source row is synthesized. */
    private fun legacySearchSource(tools: List<AgentToolDefinition>, receipts: List<JsonObject>): ProviderEvent.ToolCall? {
        val selected = GitHubSelfTestPrerequisites.selected(receipts) ?: return null
        val revision = GitHubInventoryQuery.commitSha(selected.head) ?: return null
        for (receipt in GitHubInventoryObservation.searchReceipts(receipts).asReversed()) {
            val inventory = receipt["inventory_observation"] as? JsonObject ?: continue
            if (inventory["schema"] != JsonPrimitive("github.inventory-observation.v1") ||
                ((inventory["fetched"] as? JsonPrimitive)?.longOrNull ?: 0) <= 0 ||
                (receipt["result"] as? JsonObject)?.get("observationTruncated") != JsonPrimitive(true) &&
                inventory["planning_records"] !is JsonArray
            ) {
                continue
            }
            if (GitHubActionIdentity.digest(receipt) == null) continue
            val name = receipt.text("tool")
            val original = receipt["arguments"] as? JsonObject ?: continue
            val tool = tools.singleOrNull { it.modelVisible && it.name == name } ?: continue
            val id = "search-source-" + GitHubEvidenceBook.digest("${receipt.text("binding")}|${receipt.text("repository")}|$name|$revision").take(24)
            if (selected.receipts.any { it.text("call_id") == id || it.text("call_id").startsWith("$id-") }) continue
            val later = selected.receipts.drop(selected.receipts.indexOf(receipt) + 1).filter { it.text("tool") == name && (it["arguments"] as? JsonObject)?.text("action") == "search" }
            if (later.any { it["success"] != JsonPrimitive(true) || JsonObject((it["arguments"] as JsonObject) - "verify_live") == JsonObject(original - "verify_live") }) continue
            val arguments = JsonObject(
                original + buildJsonObject {
                    put("commit_sha", revision)
                    if ((tool.inputSchema["properties"] as? JsonObject)?.containsKey("verify_live") == true) put("verify_live", true)
                }
            )
            if (dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(name, arguments) && valid(tool, arguments)) return ProviderEvent.ToolCall(id, name, arguments)
        }
        return null
    }

    fun isDependency(call: ProviderEvent.ToolCall): Boolean = priority(call) <= 1

    private fun priority(call: ProviderEvent.ToolCall): Int = when {
        call.callId.startsWith("policy-read-") -> 0
        call.callId.startsWith("pr-head-refresh-") || call.callId.startsWith("pr-head-retry-") -> 0
        call.name.githubOperationFamily() == "github_context" && call.arguments.text("action") == "checks" -> 1
        call.callId.startsWith("inventory-source-") -> 0
        call.callId.startsWith("search-source-") -> 0
        call.callId.startsWith("graph-reconciliation-") -> 0
        call.name.githubOperationFamily() == "github_issue" && call.arguments.text("action") == "list" -> 1
        call.name.githubOperationFamily() == "github_release" && call.arguments.text("action") in setOf("tags", "list") -> 1
        call.name.githubOperationFamily() == "github_ci" && call.arguments.text("action") == "jobs" -> 1
        call.name.githubOperationFamily() == "github_ci" && call.arguments.text("action") == "definitions" -> 3
        // Building a large repository graph can require hundreds of batches.
        // Qualify independent reads first so every new cursor cannot monopolize
        // the shared acceptance budget. Failed batches still reconcile first.
        call.name.githubOperationFamily() == "repository_graph" && call.arguments.text("action") == "index" -> 4
        else -> 2
    }

    private fun JsonObject.positiveId(key: String) = (get(key) as? JsonPrimitive)?.takeIf { !it.isString && (it.longOrNull ?: 0) > 0 }

    private fun JsonObject.selector(key: String) = (get(key) as? JsonPrimitive)?.takeIf {
        it.isString && it.content.isNotBlank() && it.content.none(Char::isISOControl)
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
