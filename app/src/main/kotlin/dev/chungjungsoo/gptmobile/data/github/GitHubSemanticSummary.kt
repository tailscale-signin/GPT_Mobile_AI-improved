package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ReplayJsonBytes
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Bounded facts from the captured source, independent of display-page traversal. */
internal object GitHubSemanticSummary {
    private val sha = Regex("[a-fA-F0-9]{40}")
    private const val MAX_SUMMARY_CHARACTERS = 2400

    fun from(operation: String, request: JsonObject, source: JsonObject): JsonObject {
        val data = data(source)
        val canonicalRequest = GitHubActionIdentity.canonicalArguments(operation, request)
        val action = canonicalRequest.text("action")
        val repository = data["repository"] as? JsonObject
        val branch = data["branch"]
        val pull = if (operation.githubOperationFamily() == "github_pr" && action in setOf("", "context")) data["pull_request"] as? JsonObject else null
        val pullHead = pull?.get("head") as? JsonObject
        val pullRevision = pullHead?.text("sha")?.takeIf(sha::matches)
        val contextRead = operation.githubOperationFamily() == "github_context"
        val branchHead = if (contextRead && action == "branch" && branch is JsonObject) {
            (branch["commit"] as? JsonObject)?.text("sha")?.takeIf(sha::matches)
        } else {
            null
        }
        val consistentHead = branchHead == null || listOf("head_sha", "commit_sha").all { it !in data || data.text(it).equals(branchHead, true) }
        val checks = (data["check_details"] as? JsonObject) ?: (data["checks"] as? JsonObject) ?: data.takeIf { "check_runs" in it }
        val runs = (checks?.get("check_runs") as? JsonArray)?.filterIsInstance<JsonObject>()
        return bounded(
            buildJsonObject {
                put("schema", "github.semantic-summary.v1")
                put("operation", operation.substringBefore("__"))
                put("action", action)
                put("source_result_sha256", GitHubEvidenceBook.digest(source.toString()))
                put("hash_scope", "IMMUTABLE_SOURCE_RESULT")
                if (operation.githubOperationFamily() == "github_pr" && action in setOf("copilot_create_task", "copilot_task_status")) {
                    copilotObservation(data, canonicalRequest)?.let { put("copilot_observation", it) }
                }
                if (operation.githubOperationFamily() == "github_read" && action in setOf("", "ranges", "read_ranges")) {
                    val coverage = (data["source_coverage"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                    if (coverage.isNotEmpty()) {
                        put(
                            "source_ranges",
                            JsonArray(
                                coverage.take(12).map { row ->
                                    buildJsonObject {
                                        for (key in listOf("path", "commit_sha", "captured_lines", "complete_file")) row[key]?.let { put(key, it) }
                                        (row["unread_ranges"] as? JsonArray)?.firstOrNull()?.let { put("first_unread", it) }
                                    }
                                }
                            )
                        )
                    }
                }
                put("scope", "Captured observations only; task completion and required-check policy are independently verified.")
                GitHubCopilotProgress.facts(operation, canonicalRequest, data)?.let { put("copilot_task", it) }
                data.text("base_sha").takeIf(sha::matches)?.let { put("base_sha", it) }
                if (consistentHead) {
                    listOf("commit_sha", "head_sha").forEach { key ->
                        data.text(key).takeIf(sha::matches)?.let { put(key, it) }
                    }
                    ((data["head"] as? JsonObject)?.text("sha"))?.takeIf(sha::matches)?.let { put("head_sha", it) }
                    branchHead?.let { put("commit_sha", it) }
                    // The native PR reader validates files against expected_head and retains the upstream head repository.
                    if (pullRevision != null && data.text("expected_head").equals(pullRevision, true)) {
                        put("head_sha", pullRevision)
                        pullHead.text("ref").takeIf { it.isNotBlank() && it.length <= 256 }?.let { put("pr_head_ref", it) }
                        (pullHead["repo"] as? JsonObject)?.text("full_name")?.takeIf { it.isNotBlank() && it.length <= 512 }?.let { put("pr_head_repo", it) }
                    }
                }
                val branchName = when {
                    branch is JsonObject -> branch.text("name")
                    branch is JsonPrimitive -> branch.contentOrNull.orEmpty()
                    contextRead && action in setOf("", "resolve") -> data.text("ref")
                    else -> ""
                }
                branchName.takeIf { it.isNotBlank() }?.let { put("branch", it.take(160)) }
                (data.text("default_branch").ifBlank { repository?.text("default_branch").orEmpty() }).takeIf { it.isNotBlank() }?.let { put("default_branch", it.take(160)) }
                if (operation.githubOperationFamily() == "github_read" && sha.matches(data.text("commit_sha"))) {
                    val item = (data["items"] as? JsonArray)?.firstOrNull() as? JsonObject
                    val start = (item?.get("start_line") as? JsonPrimitive)?.intOrNull
                    val end = (item?.get("end_line") as? JsonPrimitive)?.intOrNull
                    if (item != null && item.text("path").isNotBlank() && start != null && start > 0 && end != null && end >= start) {
                        put(
                            "source_range",
                            buildJsonObject {
                                put("path", item.text("path").take(256))
                                put("start", start)
                                put("end", end)
                                put("complete", item["range_complete"] == JsonPrimitive(true))
                            }
                        )
                    }
                }
                if (operation.githubOperationFamily() == "github_context" && action in setOf("", "status")) {
                    listOf("open_issue_count", "open_pull_request_count").forEach { key ->
                        (data[key] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }?.let { put(key, it) }
                    }
                    (data["latest_workflow"] as? JsonObject)?.let { run ->
                        put(
                            "latest_workflow",
                            buildJsonObject {
                                listOf("id", "name", "status", "conclusion", "head_branch", "head_sha").forEach { key ->
                                    run.text(key).takeIf { it.isNotBlank() && it != "null" }?.let { put(key, it.take(160)) }
                                }
                            }
                        )
                    }
                }
                if (operation.githubOperationFamily() == "github_context" && action == "branches") {
                    val rows = ((data["branches"] ?: data["items"]) as? JsonArray).orEmpty()
                    val branches = rows.take(4).filterIsInstance<JsonObject>().mapNotNull { row ->
                        val name = row.text("name").takeIf { it.isNotBlank() && it.length <= 256 } ?: return@mapNotNull null
                        buildJsonObject {
                            put("name", name)
                            ((row["commit"] as? JsonObject)?.text("sha") ?: row.text("sha")).takeIf(sha::matches)?.let { put("sha", it) }
                        }
                    }
                    if (branches.isNotEmpty()) put("branch_observations", JsonArray(branches))
                    put("branches_observed", rows.size)
                    put("branch_preview_complete", branches.size == rows.size)
                    put("branch_inventory_complete", data["has_more"] == JsonPrimitive(false) && ((data["page"] as? JsonPrimitive)?.intOrNull ?: 1) == 1)
                }
                if (operation.githubOperationFamily() == "github_ci" && action == "workflows") {
                    val progress = data["pagination_progress"] as? JsonObject
                    val rows = (data["workflows"] ?: data["items"]) as? JsonArray
                    val observed = (progress?.get("unique_records_observed") as? JsonPrimitive)?.intOrNull ?: rows?.size
                    observed?.let { put("workflow_definitions_observed", it) }
                    (data["total_count"] as? JsonPrimitive)?.intOrNull?.let { put("workflow_definitions_total", it) }
                    put("workflow_inventory_complete", progress?.get("complete") == JsonPrimitive(true) || data["complete"] == JsonPrimitive(true))
                    put("workflow_execution_verified", false)
                }
                if (operation.githubOperationFamily() == "github_ci" && action in setOf("logs", "failure")) {
                    GitHubCiSizeGate.observation(canonicalRequest, data)?.let { put("apk_size_failure", it) }
                    if (action == "logs" &&
                        listOf("job_id", "run_id", "run_attempt").all { (canonicalRequest.text(it).toLongOrNull() ?: 0L) > 0 && canonicalRequest[it] == data[it] } &&
                        sha.matches(canonicalRequest.text("expected_head_sha")) &&
                        canonicalRequest["expected_head_sha"] == data["head_sha"]
                    ) {
                        ciLogObservation(canonicalRequest, data)?.let { put("ci_log_observation", it) }
                        (data["diagnostic_excerpts"] as? JsonArray)?.let { excerpts -> put("diagnostic_excerpts", JsonArray(excerpts.take(4))) }
                    }
                }
                if (operation.githubOperationFamily() == "github_ci" && action == "runs") {
                    GitHubCiFailureObservation.emptyRevision(request, data)?.let { head ->
                        put("commit_sha", head)
                        put("failure_query_complete", true)
                        put("failed_runs_observed", 0)
                        put("workflow_query_status", "failure")
                    }
                }
                if (operation.githubOperationFamily() == "github_ci" && action in setOf("jobs", "job")) {
                    val rows = (data["jobs"] as? JsonArray)?.filterIsInstance<JsonObject>()
                        ?: listOfNotNull(data.takeIf { it["steps"] is JsonArray })
                    val jobs = rows.filter { it.text("status") == "completed" && belongsToRequest(it, request, data) }
                    val failed = jobs.firstNotNullOfOrNull { job ->
                        if (job.text("conclusion") != "failure") return@firstNotNullOfOrNull null
                        val revision = job.text("head_sha")
                        val attempt = job["run_attempt"] ?: data["run_attempt"]
                        val id = job.text("id").toLongOrNull()?.takeIf { it > 0 } ?: return@firstNotNullOfOrNull null
                        val failedStep = (job["steps"] as? JsonArray)?.filterIsInstance<JsonObject>()?.firstOrNull {
                            it.text("status") == "completed" && it.text("conclusion") == "failure"
                        } ?: return@firstNotNullOfOrNull null
                        val name = failedStep.text("name").takeIf { it.isNotBlank() && it.length <= 160 } ?: return@firstNotNullOfOrNull null
                        buildJsonObject {
                            put("job_id", id)
                            put("head_sha", revision)
                            put("step", name)
                            val runId = job.text("run_id").toLongOrNull()?.takeIf { it > 0 }
                            val attemptId = (attempt as? JsonPrimitive)?.content?.toIntOrNull()?.takeIf { it > 0 }
                            runId?.let { put("run_id", it) }
                            attemptId?.let { put("run_attempt", it) }
                            put(
                                "attempt_identity_verified",
                                runId != null &&
                                    attemptId != null &&
                                    request.text("run_id").toLongOrNull() == runId &&
                                    request.text("run_attempt").toIntOrNull() == attemptId &&
                                    request.text("expected_head_sha").equals(revision, true)
                            )
                            job.text("name").takeIf { it.isNotBlank() && it.length <= 160 }?.let { put("job_name", it) }
                            (failedStep["number"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }?.let { put("step_number", it) }
                            job.text("completed_at").takeIf { it.length in 1..48 && runCatching { java.time.Instant.parse(it) }.isSuccess }?.let { put("completed_at", it) }
                        }
                    }
                    failed?.let { put("failed_job_step", it) }
                    GitHubStoppedJobs.observe(jobs)?.let { put(GitHubStoppedJobs.KEY, it) }
                }
                if (runs != null) {
                    put("observed_checks", runs.size)
                    val total = (checks["total_count"] as? JsonPrimitive)?.intOrNull ?: (data["checks"] as? JsonPrimitive)?.intOrNull
                    total?.let { put("reported_total_checks", it) }
                    (data["page"] as? JsonPrimitive)?.intOrNull?.let { put("remote_page", it) }
                    put("check_inventory_complete", total == runs.size && ((data["page"] as? JsonPrimitive)?.intOrNull ?: 1) == 1 && data["has_more"] != JsonPrimitive(true) && checks["has_more"] != JsonPrimitive(true))
                    put(
                        "check_counts",
                        buildJsonObject {
                            put("successful", runs.count { it.text("status") == "completed" && it.text("conclusion") == "success" })
                            put("skipped", runs.count { it.text("status") == "completed" && it.text("conclusion") == "skipped" })
                            put("in_progress", runs.count { it.text("status") != "completed" })
                            put("failed", runs.count { it.text("conclusion") in setOf("failure", "timed_out", "cancelled", "action_required", "startup_failure", "stale") })
                            put("other_completed", runs.count { it.text("status") == "completed" && it.text("conclusion") !in setOf("success", "skipped", "failure", "timed_out", "cancelled", "action_required", "startup_failure", "stale") })
                        }
                    )
                    put("pending_check_names", JsonArray(runs.filter { it.text("status") != "completed" }.take(4).map { JsonPrimitive(it.text("name").take(160)) }))
                    data.text("state").takeIf { it.isNotBlank() }?.let { put("observed_check_state", it.take(40)) }
                }
                (data["status_details"] as? JsonObject)?.let { statuses ->
                    (statuses["statuses"] as? JsonArray)?.let { put("observed_statuses", it.size) }
                    (statuses["total_count"] as? JsonPrimitive)?.intOrNull?.let { put("reported_total_statuses", it) }
                }
                if (operation.githubOperationFamily() == "github_issue" && GitHubIssueRemediation.completeEmptyOpenPage(canonicalRequest, source)) {
                    put("open_issue_inventory_empty", true)
                }
                if (operation.githubOperationFamily() == "github_pr" && action == "list") {
                    val items = (data["items"] ?: data["pull_requests"]) as? JsonArray
                    if (items != null && request.text("state") in setOf("", "open")) {
                        put("open_pull_requests_observed", items.size)
                        put("open_pull_request_inventory_complete", data["has_more"] == JsonPrimitive(false) && ((data["page"] as? JsonPrimitive)?.intOrNull ?: 1) == 1 && data["complete"] != JsonPrimitive(false))
                    }
                }
                if (action == "changes") {
                    val base = data.text("base_sha").ifBlank { request.text("base_sha") }
                    val head = data.text("head_sha").ifBlank { data.text("commit_sha").ifBlank { request.text("commit_sha") } }
                    if (sha.matches(base) && sha.matches(head)) {
                        put("base_sha", base)
                        put("head_sha", head)
                        put("comparison_observed", true)
                        val walk = data["tree_walk"] as? JsonObject
                        if (walk?.get("status") == JsonPrimitive("IN_PROGRESS") && data["tree_complete"] == JsonPrimitive(false)) {
                            // Discovery projects an empty files array. Its observed count is a lower bound.
                            val directories = (walk["directories_compared"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                            val observed = (data["files_observed"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                            if (directories != null && directories > 0 && observed != null && observed >= 0) {
                                put("directories_compared", directories)
                                put("changes_found_so_far", observed)
                            }
                        } else {
                            ((data["files"] ?: data["changed_files"]) as? JsonArray)?.let { put("changed_files_observed", it.size) }
                        }
                        put("source_review_verified", false)
                    }
                }
                EffectiveBranchPolicy.from(data)?.let { policy ->
                    put("required_checks_state", policy.state)
                    policy.names?.let { put("required_check_count", it.size) }
                    if (!policy.verified) {
                        val observations = GitHubStatusPolicyEvidence.snapshot(data)
                        for (key in listOf("branch_protection_observation", "branch_rules_observation", "status_policy_protection_http_status", "status_policy_rules_http_status", "status_policy_recovery_hint")) {
                            observations[key]?.let { put(key, it) }
                        }
                    }
                }
                val prefix = if (data === source) "" else "/data"
                val family = operation.githubOperationFamily()
                if (family in setOf("github_issue", "github_pr")) {
                    val collection = listOf("items", "issues", "pull_requests").firstOrNull { data[it] is JsonArray }
                    val rows = collection?.let { data[it] as JsonArray } ?: listOf(pull ?: data)
                    val observations = rows.take(4).mapIndexedNotNull { index, raw ->
                        val row = raw as? JsonObject ?: return@mapIndexedNotNull null
                        val number = (row["number"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 } ?: return@mapIndexedNotNull null
                        buildJsonObject {
                            put("resource", if (family == "github_issue") "issue" else "pull_request")
                            put("number", number)
                            put(
                                "pointer",
                                if (collection != null) {
                                    "$prefix/$collection/$index"
                                } else if (pull != null) {
                                    "$prefix/pull_request"
                                } else {
                                    prefix
                                }
                            )
                            listOf("title", "state", "state_reason").forEach { key -> row.text(key).takeIf(String::isNotBlank)?.let { put(key, it.take(180)) } }
                            row.text("body").takeIf(String::isNotBlank)?.let { body ->
                                // A bounded excerpt retains the reported symptom, never a model diagnosis.
                                put("reported_excerpt", body.take(320))
                                put("excerpt_complete", body.length <= 320)
                            }
                        }
                    }
                    if (observations.isNotEmpty()) {
                        put("resource_observations", JsonArray(observations))
                        put("resources_observed", rows.size)
                        put("resource_inventory_complete", collection == null || data["complete"] == JsonPrimitive(true) || data["has_more"] == JsonPrimitive(false) && ((data["page"] as? JsonPrimitive)?.intOrNull ?: 1) == 1)
                    }
                }
                if (family in setOf("github_read", "github_search") && sha.matches(data.text("commit_sha"))) {
                    val rows = (data["items"] as? JsonArray).orEmpty()
                    val excerpts = rows.take(3).mapIndexedNotNull { index, raw ->
                        val row = raw as? JsonObject ?: return@mapIndexedNotNull null
                        val textKey = listOf("content", "text").firstOrNull { row.text(it).isNotBlank() } ?: return@mapIndexedNotNull null
                        val text = row.text(textKey)
                        if (row.text("path").isBlank()) return@mapIndexedNotNull null
                        buildJsonObject {
                            put("path", row.text("path").take(256))
                            put("pointer", "$prefix/items/$index/$textKey")
                            listOf("start_line", "end_line", "line").forEach { key -> (row[key] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }?.let { put(key, it) } }
                            put("excerpt", text.take(480))
                            put("excerpt_complete", text.length <= 480)
                        }
                    }
                    if (excerpts.isNotEmpty()) put("source_excerpts", JsonArray(excerpts))
                }
                if (family == "github_search") {
                    put(
                        "search_identity",
                        buildJsonObject {
                            for (key in listOf("query", "mode", "path_prefix", "file_extension", "path_suffix", "case_sensitive", "fuzzy_match", "fuzzy_threshold", "min_lines", "max_lines")) {
                                val value = data[key] ?: canonicalRequest[key] ?: continue
                                if (value is JsonPrimitive && value.toString().length <= 512) put(key, value)
                            }
                        }
                    )
                    put("search_complete", data["matches_complete"] == JsonPrimitive(true))
                    listOf("scanned_files", "returned", "interval_start", "interval_end", "total_candidate_files", "stop_reason", "total_deferred_files", "no_progress_attempts").forEach { key -> data[key]?.let { put(key, it) } }
                    (data["deferred_files"] as? JsonArray)?.takeIf { it.isNotEmpty() }?.let { deferred ->
                        put(
                            "deferred_files",
                            JsonArray(
                                deferred.take(3).filterIsInstance<JsonObject>().map { row ->
                                    buildJsonObject {
                                        listOf("path", "sha", "reason", "attempts").forEach { key -> row[key]?.let { put(key, it) } }
                                    }
                                }
                            )
                        )
                        put("deferred_file_preview_complete", deferred.size <= 3)
                    }
                    val matches = (data["items"] as? JsonArray).orEmpty().take(3).mapIndexedNotNull { index, raw ->
                        val row = raw as? JsonObject ?: return@mapIndexedNotNull null
                        val match = (row["matches"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return@mapIndexedNotNull null
                        if (row.text("path").isBlank() || match.text("text").isBlank()) return@mapIndexedNotNull null
                        buildJsonObject {
                            put("path", row.text("path").take(256))
                            put("pointer", "$prefix/items/$index/matches/0/text")
                            match["line"]?.let { put("line", it) }
                            put("excerpt", match.text("text").take(320))
                            put("excerpt_complete", match.text("text").length <= 320)
                        }
                    }
                    if (matches.isNotEmpty()) put("search_observations", JsonArray(matches))
                    if (sha.matches(data.text("commit_sha"))) {
                        val paths = (data["items"] as? JsonArray).orEmpty().mapIndexedNotNull { index, raw ->
                            val row = raw as? JsonObject ?: return@mapIndexedNotNull null
                            val path = row.text("path").takeIf(String::isNotBlank) ?: return@mapIndexedNotNull null
                            buildJsonObject {
                                put("path", path.take(384))
                                put("path_complete", path.length <= 384)
                                row.text("sha").takeIf(sha::matches)?.let { put("sha", it) }
                                put("pointer", "$prefix/items/$index")
                            }
                        }
                        if (paths.isNotEmpty()) {
                            put("path_observations", JsonArray(paths.take(8)))
                            put("paths_observed", paths.size)
                            put("path_preview_complete", paths.size <= 8)
                            put("source_read_verified", false)
                        }
                    }
                }
            }
        )
    }

    /** Saved purpose uses the same task identity and observed phase as the live preview. */
    private fun copilotObservation(data: JsonObject, request: JsonObject): JsonObject? {
        val facts = GitHubCopilotProgress.facts("github_pr", request, data) ?: return null
        val repository = request.text("owner") + "/" + request.text("repo")
        if (!repository.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) || data.text("repository").let { it.isNotEmpty() && !it.equals(repository, true) }) return null
        val id = facts.text("task_id")
        val phase = when (val observed = facts.text("phase")) {
            "ACCEPTED" -> "saved by Gateway"
            "REMOTE_ACCEPTED" -> "accepted by GitHub"
            "RECONCILE_REQUIRED" -> "awaiting reconciliation"
            "QUEUED", "IN_PROGRESS", "COMPLETED", "FAILED", "IDLE", "WAITING_FOR_USER", "TIMED_OUT", "CANCELLED" -> observed.lowercase(java.util.Locale.ROOT)
            else -> return null
        }
        val intent = when {
            Regex("""\b(review|audit)\b""", RegexOption.IGNORE_CASE).containsMatchIn(request.text("prompt")) -> "review the requested change"
            Regex("""\b(test|tests|benchmark)\b""", RegexOption.IGNORE_CASE).containsMatchIn(request.text("prompt")) -> "work on the requested verification"
            else -> "work on the submitted task"
        }
        return buildJsonObject {
            put("repository", repository)
            put("phase", phase.replace('_', ' '))
            put("purpose", intent)
            put("controller", facts.text("controller"))
            if (id.isNotBlank() && id.length <= 256 && id.none(Char::isISOControl)) put("url", "https://github.com/$repository/copilot/tasks/${GitHubWorkspaceClient.segment(id)}")
        }
    }

    /** Keep useful observations when an older summary exceeds the replay allowance. */
    /** A compact receipt binds diagnostic locators to the exact observed log resource. */
    private fun ciLogObservation(request: JsonObject, data: JsonObject): JsonObject? {
        val runId = request.text("run_id").toLongOrNull()?.takeIf { it > 0 } ?: return null
        val attempt = request.text("run_attempt").toIntOrNull()?.takeIf { it > 0 } ?: return null
        val jobId = request.text("job_id").toLongOrNull()?.takeIf { it > 0 } ?: return null
        val head = request.text("expected_head_sha").takeIf(sha::matches) ?: return null
        if (data.text("run_id").toLongOrNull() != runId ||
            data.text("run_attempt").toIntOrNull() != attempt ||
            data.text("job_id").toLongOrNull() != jobId ||
            !data.text("head_sha").equals(head, true)
        ) {
            return null
        }
        val total = data.text("total_lines").toIntOrNull()?.takeIf { it > 0 }
        return buildJsonObject {
            put("run_id", runId)
            put("run_attempt", attempt)
            put("job_id", jobId)
            put("head_sha", head)
            request.text("start_line").toIntOrNull()?.takeIf { it > 0 }?.let { put("requested_start_line", it) }
            request.text("end_line").toIntOrNull()?.takeIf { it > 0 }?.let { put("requested_end_line", it) }
            request.text("start_offset").toIntOrNull()?.takeIf { it >= 0 }?.let { put("requested_start_offset", it) }
            total?.let { put("captured_total_lines", it) }
            put("captured_log_complete", data["log_complete"] == JsonPrimitive(true) && data["truncated"] == JsonPrimitive(false))
            if (data["has_more"] in setOf(JsonPrimitive(true), JsonPrimitive(false))) put("has_more_in_window", data.getValue("has_more"))
            if (total != null && data["failure_signal_scope"] == JsonPrimitive("CAPTURED_LOG_ONLY")) {
                val locations = (data["failure_signal_locations"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { row ->
                    val category = row.text("category").takeIf { it in GitHubCiLogPage.signalCategories } ?: return@mapNotNull null
                    val line = row.text("line").toIntOrNull()?.takeIf { it in 1..total } ?: return@mapNotNull null
                    buildJsonObject {
                        put("category", category)
                        put("line", line)
                    }
                }.distinct().take(GitHubCiLogPage.signalCategories.size)
                if (locations.isNotEmpty()) put("failure_signal_locations", JsonArray(locations))
                GitHubCiException.from(data["failed_step_exception"] as? JsonObject, total)?.let { put("failed_step_exception", it.toJson()) }
            }
            put("failure_cause_verified", false)
            put("scope", "CAPTURED_LOG_ONLY")
        }
    }

    /** A row for another run, attempt, job or revision never describes the requested one. */
    private fun belongsToRequest(job: JsonObject, request: JsonObject, data: JsonObject): Boolean {
        val revision = job.text("head_sha").takeIf(sha::matches) ?: return false
        return ("run_id" !in request || request.text("run_id") == job.text("run_id")) &&
            ("run_attempt" !in request || request["run_attempt"] == (job["run_attempt"] ?: data["run_attempt"])) &&
            ("head_sha" !in data || data["head_sha"] == job["head_sha"]) &&
            ("job_id" !in request || request.text("job_id") == job.text("id")) &&
            ("expected_head_sha" !in request || request.text("expected_head_sha").equals(revision, true))
    }

    internal fun bounded(summary: JsonObject, maxCharacters: Int = MAX_SUMMARY_CHARACTERS): JsonObject {
        fun fits(value: JsonObject) = ReplayJsonBytes.countCharactersUpTo(value, maxCharacters) <= maxCharacters
        if (fits(summary)) return summary
        val retained = summary.toMutableMap()
        // The schema already identifies a captured observation. Drop its repeated
        // explanatory prose before discarding any paths, symptoms or source text.
        // All identity, coverage and source-delivery fields remain authoritative.
        if (retained.remove("scope") != null) retained["summary_truncated"] = JsonPrimitive(true)
        if (fits(JsonObject(retained))) return JsonObject(retained)
        for (key in listOf("resource_observations", "source_excerpts", "search_observations", "path_observations", "branch_observations", "deferred_files", "pending_check_names")) {
            if (fits(JsonObject(retained))) break
            val rows = retained[key] as? JsonArray ?: continue
            if (rows.size <= 1) continue
            retained["summary_truncated"] = JsonPrimitive(true)
            if (key == "path_observations") retained["path_preview_complete"] = JsonPrimitive(false)
            if (key == "branch_observations") retained["branch_preview_complete"] = JsonPrimitive(false)
            // Find the largest fitting prefix without copying or rendering the
            // entire array at each removal. If other fields exceed the budget,
            // retain its first row for the independent priority projection below.
            var low = 1
            var high = rows.size - 1
            var keep = 1
            while (low <= high) {
                val middle = low + (high - low) / 2
                retained[key] = JsonArray(rows.subList(0, middle))
                if (fits(JsonObject(retained))) {
                    keep = middle
                    low = middle + 1
                } else {
                    high = middle - 1
                }
            }
            // Copy only the selected prefix; never retain an oversized backing array.
            retained[key] = JsonArray(rows.take(keep))
        }
        if (fits(JsonObject(retained))) return JsonObject(retained)
        // Legacy or malformed summaries cannot consume an unbounded replay. Keep
        // identity and the first useful observation, not an all-or-nothing placeholder.
        val priority = listOf("schema", "operation", "action", "copilot_task", "copilot_observation", "commit_sha", "head_sha", "base_sha", "pr_head_ref", "pr_head_repo", "source_result_sha256", "hash_scope", "ci_log_observation", "apk_size_failure", "diagnostic_excerpts", "failed_job_step", GitHubStoppedJobs.KEY, "failure_query_complete", "failed_runs_observed", "workflow_query_status", "search_identity", "search_complete", "path_observations", "paths_observed", "path_preview_complete", "source_read_verified", "source_ranges", "branch_observations", "branch_inventory_complete", "scope", "resource_observations", "source_excerpts", "source_range", "total_deferred_files", "no_progress_attempts", "deferred_files", "search_observations", "check_counts", "required_checks_state", "required_check_count", "branch_protection_observation", "branch_rules_observation", "status_policy_protection_http_status", "status_policy_rules_http_status", "status_policy_recovery_hint")
        val bounded = linkedMapOf<String, kotlinx.serialization.json.JsonElement>("summary_truncated" to JsonPrimitive(true))
        for (key in priority + retained.keys) {
            if (key in bounded) continue
            val original = retained[key] ?: continue
            val value = when {
                key == "path_preview_complete" && "path_observations" !in bounded -> JsonPrimitive(false)
                key == "branch_preview_complete" && "branch_observations" !in bounded -> JsonPrimitive(false)
                else -> original
            }
            if (fits(JsonObject(bounded + (key to value)))) bounded[key] = value
        }
        return JsonObject(bounded)
    }

    internal fun data(source: JsonObject): JsonObject = (source["data"] as? JsonObject)?.let { nested ->
        if (source["schema"] is JsonPrimitive || source.keys.all { it in setOf("data", "execution", "success", "error") }) nested else source
    } ?: source

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
