package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** A successful jobs query can still leave job/log dependencies unresolved. */
internal object GitHubSelfTestWorkflowJobs {
    private const val MAX_DEPENDENCY_PAGES = 8
    data class Selection(
        val job: JsonObject?,
        val nextRun: JsonObject?,
        val runs: List<JsonObject> = emptyList(),
        val metadataJob: JsonObject? = job
    )

    fun needsJobDependency(tools: List<AgentToolDefinition>, observations: List<JsonObject>): Boolean = tools.any { tool ->
        if (!tool.modelVisible || tool.name.githubOperationFamily() != "github_ci") return@any false
        val action = (tool.inputSchema["properties"] as? JsonObject)?.get("action") as? JsonObject
        val actions = (action?.get("enum") as? JsonArray).orEmpty() + listOfNotNull(action?.get("const"))
        actions.any action@{ value ->
            val name = (value as? JsonPrimitive)?.contentOrNull
            if (name !in setOf("job", "logs")) return@action false
            val prior = observations.filter { it.text("tool") == tool.name && (it["arguments"] as? JsonObject)?.text("action") == name }
            prior.isEmpty() || name == "logs" && prior.size == 1 && prior.single().text("error_code") == "GITHUB_NOT_FOUND_OR_HIDDEN"
        }
    }

    fun target(selected: GitHubSelfTestPrerequisites.Selected): JsonPrimitive? {
        val pull = GitHubSelfTestPullReads.select(selected.receipts)
        if (GitHubSelfTestPullReads.rejectedHead(pull, selected.receipts)) return null
        return GitHubSelfTestPullReads.activeHead(pull, selected.receipts) ?: selected.head
    }

    fun dependencyObservation(tools: List<AgentToolDefinition>, receipts: List<JsonObject>): String? {
        val selected = GitHubSelfTestPrerequisites.selected(receipts)
        val observations = selected?.receipts.orEmpty()
        if (!needsJobDependency(tools, observations)) return null
        if (selected == null) return "UNOBSERVED"
        val selection = select(observations, target(selected))
        return when {
            selection.job != null -> "OBSERVED_EXECUTED_JOB"
            selection.nextRun != null -> "RUN_READ_PENDING"
            latestFailures(observations).any { (it["arguments"] as? JsonObject)?.text("action") in setOf("jobs", "runs") } -> "READ_FAILED"
            else -> "MISSING_EXECUTED_JOB"
        }
    }

    fun select(receipts: List<JsonObject>, commitSha: JsonPrimitive?): Selection {
        val trusted = receipts.filter {
            it["trusted"] == JsonPrimitive(true) &&
                it["verification_eligible"] != JsonPrimitive(false) &&
                it["repository_role"] != JsonPrimitive("READ_SOURCE")
        }
        val selected = GitHubSelfTestPrerequisites.selected(trusted)
        if (selected?.let(::target) != commitSha || selected == null && trusted.any { it["binding"] != null || it["repository"] != null }) {
            return Selection(null, null)
        }
        // An old A -> B -> A epoch must not supply a job or suppress a new attempt.
        val observations = selected?.receipts ?: trusted
        val runs = GitHubObservedWorkflowRuns.current(observations, commitSha).filterNot {
            val skippedOldRun = selected != null && commitSha != selected.head && it.text("conclusion") == "skipped"
            skippedOldRun && dev.chungjungsoo.gptmobile.data.agent.GitHubCiReadProgress.utility(it)
        }.sortedWith(
            compareBy<JsonObject> { dev.chungjungsoo.gptmobile.data.agent.GitHubCiReadProgress.utility(it) }.thenBy {
                when {
                    it.text("status") == "completed" && executed(it) -> 0
                    it.text("status") != "completed" -> 1
                    else -> 2
                }
            }
        )
        val byRun = runs.associateBy { it["id"] }
        val jobReads = observations.filter {
            val args = it["arguments"] as? JsonObject
            val observedAttempt = byRun[args?.get("run_id")]?.get("run_attempt")
            it.text("tool").githubOperationFamily() == "github_ci" &&
                args?.text("action") == "jobs" &&
                (commitSha == null || args["expected_head_sha"] == null || args["expected_head_sha"] == commitSha) &&
                (observedAttempt == null || args["run_attempt"] == null || args["run_attempt"] == observedAttempt)
        }
        val logAttempts = observations.filter {
            it.text("tool").githubOperationFamily() == "github_ci" &&
                (it["arguments"] as? JsonObject)?.text("action") == "logs"
        }
        val jobs = jobReads.filter { it["success"] == JsonPrimitive(true) }.flatMap { receipt ->
            val args = receipt["arguments"] as? JsonObject ?: return@flatMap emptyList()
            val root = GitHubInventoryObservation.planningRoot(receipt) ?: return@flatMap emptyList()
            (root["jobs"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().filter { job ->
                val runId = job["run_id"]
                val run = byRun[runId]
                val attempts = listOfNotNull(job["run_attempt"], root["run_attempt"], args["run_attempt"]).distinct()
                val runAttempt = run?.get("run_attempt")
                (job["id"] as? JsonPrimitive)?.longOrNull?.let { it > 0 } == true &&
                    (args["run_id"] == null || args["run_id"] == runId) &&
                    (root["run_id"] == null || root["run_id"] == runId) &&
                    (root["head_sha"] == null || root["head_sha"] == commitSha) &&
                    (commitSha == null || run != null && (job["head_sha"] == null || job["head_sha"] == commitSha)) &&
                    attempts.size <= 1 &&
                    (runAttempt == null || attempts.singleOrNull() == runAttempt)
            }
        }.associateBy { it["run_id"] to it["id"] }.values
        val available = jobs.filter { candidate ->
            candidate.text("status") == "completed" &&
                executed(candidate) &&
                (candidate["steps"] !is JsonArray || (candidate["steps"] as JsonArray).filterIsInstance<JsonObject>().any { it.text("status") == "completed" && executed(it) }) &&
                logAttempts.none { (it["arguments"] as? JsonObject)?.get("job_id") == candidate["id"] }
        }
        val job = available.firstOrNull { it["steps"] is JsonArray } ?: available.firstOrNull()
        val next = if (job != null || latestFailures(jobReads).any { !GitHubTransportRecovery.retryable(it) }) {
            null
        } else {
            // The caller retains the accepted call budget and cleanup reserve.
            // Do not strand an already-observed candidate behind a second sample cap.
            runs.firstOrNull { run ->
                // One skipped run can qualify the jobs endpoint. Only confirmed
                // skipped runs are excluded; a cancelled or unknown run can
                // still contain completed jobs whose execution must be inspected.
                (jobReads.isEmpty() || run.text("status") != "completed" || run.text("conclusion") != "skipped") &&
                    jobReads.none { receipt ->
                        val args = receipt["arguments"] as? JsonObject
                        args?.get("run_id") == run["id"] &&
                            (run["run_attempt"] == null || args?.get("run_attempt") == run["run_attempt"])
                    }
            }
        }
        // A skipped job has readable metadata but cannot qualify logs or execution.
        // Require an exact run, revision and attempt for that fallback. Never guess
        // an ID from the skipped run itself or replay a job whose status is unknown.
        val metadataJob = job ?: jobs.firstOrNull { candidate ->
            commitSha != null &&
                candidate["head_sha"] == commitSha &&
                candidate.text("status") == "completed" &&
                candidate.text("conclusion") == "skipped" &&
                (candidate["run_attempt"] as? JsonPrimitive)?.longOrNull?.let { it > 0 } == true &&
                byRun[candidate["run_id"]]?.get("run_attempt") == candidate["run_attempt"]
        }
        return Selection(job, next, runs, metadataJob)
    }

    /** Follow a real selected-revision continuation to satisfy a missing job/log dependency. */
    fun dependencyPage(recipe: JsonObject, tools: List<AgentToolDefinition>, receipts: List<JsonObject>, issuer: JsonObject): Boolean {
        val name = recipe.text("tool")
        val args = recipe["arguments"] as? JsonObject ?: return false
        if (name.githubOperationFamily() != "github_ci" || args.text("action") != "runs" || "view_cursor" in args || ((args["page"] as? JsonPrimitive)?.longOrNull ?: 0L) < 2L) return false
        val selected = GitHubSelfTestPrerequisites.selected(receipts) ?: return false
        val source = selected.source
        val sha = target(selected) ?: return false
        val observations = selected.receipts
        val sourceArgs = issuer["arguments"] as? JsonObject ?: return false
        if (issuer !in observations || issuer["success"] != JsonPrimitive(true) || issuer.text("tool") != name || sourceArgs.text("action") != "runs" || sourceArgs["commit_sha"] != sha) return false
        if (args["commit_sha"] != sha) return false
        if (("owner" in args || "repo" in args) && "${args.text("owner")}/${args.text("repo")}" != source.text("repository")) return false
        val tool = tools.singleOrNull { it.modelVisible && it.name == name } ?: return false
        val actionSchema = (tool.inputSchema["properties"] as? JsonObject)?.get("action") as? JsonObject ?: return false
        val actions = (actionSchema["enum"] as? JsonArray).orEmpty() + listOfNotNull(actionSchema["const"])
        val missing = actions.any { action ->
            action in setOf(JsonPrimitive("job"), JsonPrimitive("logs")) &&
                observations.none {
                    it.text("tool") == name && (it["arguments"] as? JsonObject)?.get("action") == action
                }
        }
        if (!missing ||
            latestFailures(observations).any {
                it.text("tool") == name &&
                    (it["arguments"] as? JsonObject)?.text("action") in setOf("runs", "jobs", "job", "logs") &&
                    !GitHubTransportRecovery.retryable(it)
            }
        ) {
            return false
        }
        val selection = select(observations, sha)
        if (selection.job != null || selection.nextRun != null) return false
        val pages = observations.count {
            val prior = it["arguments"] as? JsonObject
            it.text("tool") == name &&
                prior?.text("action") == "runs" &&
                prior["commit_sha"] == sha &&
                ((prior["page"] as? JsonPrimitive)?.longOrNull ?: 1L) > 1
        }
        val history = observations.filter { receipt ->
            val prior = receipt["arguments"] as? JsonObject
            receipt.text("tool") == name && prior?.text("action") == "runs" && prior["commit_sha"] == sha && receipt["success"] == JsonPrimitive(true)
        }
        val unproductive = history.takeLast(2).let { recent ->
            recent.size == 2 &&
                recent.all { receipt ->
                    val rows = (GitHubInventoryObservation.planningRoot(receipt)?.get("workflow_runs") as? JsonArray)
                        .orEmpty().filterIsInstance<JsonObject>()
                    rows.isNotEmpty() && rows.all { it.text("status") == "completed" && it.text("conclusion") == "skipped" }
                }
        }
        // Permit one last issued page when its total proves that it closes
        // this exact query. A long history of skipped runs remains sampled.
        val pageSize = (args["per_page"] as? JsonPrimitive)?.longOrNull?.takeIf { it in 1L..100L }
        val page = (args["page"] as? JsonPrimitive)?.longOrNull
        val priorPage = (sourceArgs["page"] as? JsonPrimitive)?.longOrNull
        val result = GitHubInventoryObservation.planningRoot(issuer)
        val total = (result?.get("total_count") as? JsonPrimitive)?.longOrNull
        val finalPage = pageSize != null &&
            page != null &&
            page in 2L..(MAX_DEPENDENCY_PAGES + 1L) &&
            priorPage == page - 1 &&
            sourceArgs["per_page"] == args["per_page"] &&
            result?.get("has_more") == JsonPrimitive(true) &&
            result["pagination_inconsistent"] != JsonPrimitive(true) &&
            total != null &&
            total > (page - 1) * pageSize &&
            total <= page * pageSize &&
            sourceArgs.filterKeys { it != "page" } == args.filterKeys { it != "page" }
        return pages < MAX_DEPENDENCY_PAGES && (!unproductive || finalPage)
    }

    private fun executed(row: JsonObject): Boolean = row.text("conclusion") in setOf("success", "failure", "timed_out", "action_required")

    /** A retired failure cannot hide later exact observations or unrelated owned prerequisites. */
    private fun latestFailures(receipts: List<JsonObject>): List<JsonObject> = receipts.filterIndexed { index, receipt ->
        val args = receipt["arguments"] as? JsonObject ?: return@filterIndexed false
        receipt.text("tool").githubOperationFamily() == "github_ci" &&
            receipt["success"] != JsonPrimitive(true) &&
            receipts.drop(index + 1).none { later ->
                later["binding"] == receipt["binding"] &&
                    later["repository"] == receipt["repository"] &&
                    later["branch"] == receipt["branch"] &&
                    (GitHubActionIdentity.matches(receipt.text("tool"), args, later) || later["tool"] == receipt["tool"] && later["arguments"] == args)
            }
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
