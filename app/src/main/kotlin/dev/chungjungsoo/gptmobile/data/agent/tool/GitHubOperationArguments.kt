package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceClient
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Action-specific admission after schema validation, before any repository request. */
internal object GitHubOperationArguments {
    /**
     * Model-facing schema guard: an issued local result cursor is a complete call,
     * never an option mixed into a new GitHub read or write. The executor retains
     * its defensive validation for older clients and already-queued tool calls.
     */
    fun exclusiveSavedViewAlternatives(properties: JsonObject): JsonArray {
        require("view_cursor" in properties) { "Missing saved-view cursor schema" }
        // Root properties already validate the values. These branches constrain field presence only.
        val presence = buildJsonObject {}
        return JsonArray(
            listOf(
                buildJsonObject {
                    put(
                        "properties",
                        buildJsonObject {
                            put("view_cursor", presence)
                            if ("view_query" in properties) put("view_query", presence)
                        }
                    )
                    put("required", JsonArray(listOf(JsonPrimitive("view_cursor"))))
                    put("additionalProperties", false)
                },
                buildJsonObject {
                    // The root still validates every remote field and rejects unknown keys.
                    // Express only the two exclusions here instead of duplicating its field map.
                    put(
                        "not",
                        buildJsonObject {
                            if ("view_query" in properties) {
                                put("anyOf", JsonArray(listOf("view_cursor", "view_query").map { field -> buildJsonObject { put("required", JsonArray(listOf(JsonPrimitive(field)))) } }))
                            } else {
                                put("required", JsonArray(listOf(JsonPrimitive("view_cursor"))))
                            }
                        }
                    )
                }
            )
        )
    }
    val watchSelectors = listOf("pr_number", "run_id")
    fun wholeCommitWatch(args: JsonObject): Boolean = args["all_checks"] == JsonPrimitive(true) &&
        (args["commit_sha"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.matches(Regex("[a-fA-F0-9]{40}")) == true

    val readRangeFields = setOf("path", "start_line", "end_line", "max_lines", "start_offset")

    val contextActions = listOf("resolve", "status", "index", "changes", "efficiency", "capabilities", "branches", "branch", "branch_dependencies", "commits", "commit", "commit_search", "checks", "repository", "repositories", "organization_repositories", "recovery")
    val contextPrerequisites = mapOf("changes" to "base_sha", "repositories" to "query", "commit_search" to "query", "organization_repositories" to "organization")

    /** Advertise the same conditional prerequisites enforced before dispatch. */
    fun schemaAlternatives(operation: String, allowedActions: List<String>? = null): JsonArray? {
        if (operation == "github_context") {
            // Positive enums survive portable schema projection. A negative
            // selector can disappear on the wire, admitting a missing query or base.
            val groups = (allowedActions ?: contextActions).groupBy { contextPrerequisites[it] }
            return JsonArray(
                groups.map { (field, actions) ->
                    buildJsonObject {
                        put("properties", buildJsonObject { put("action", buildJsonObject { put("enum", JsonArray(actions.map(::JsonPrimitive))) }) })
                        // The ordinary branch also covers default resolve and cursor-only reads.
                        if (field != null) put("required", JsonArray(listOf("action", field).map(::JsonPrimitive)))
                    }
                }
            )
        }
        val selectors = when (operation) {
            "github_watch_checks" -> watchSelectors
            "github_read" -> listOf("ranges", "evidence_id")
            else -> null
        }
        if (selectors != null) {
            val alternatives = (selectors + "view_cursor").map { field ->
                buildJsonObject { put("required", JsonArray(listOf(JsonPrimitive(field)))) }
            }
            if (operation != "github_watch_checks") return JsonArray(alternatives)
            val wholeCommit = buildJsonObject {
                put("required", JsonArray(listOf("all_checks", "commit_sha").map(::JsonPrimitive)))
                put("properties", buildJsonObject { put("all_checks", buildJsonObject { put("const", true) }) })
            }
            return JsonArray(alternatives + wholeCommit)
        }
        val alternatives: List<Pair<List<String>, List<String>>> = when (operation) {
            "github_search" -> listOf(listOf("search", "search_repository", "search_code") to listOf("query"))
            "github_repository" -> listOf(
                listOf("capabilities") to emptyList(),
                listOf("create") to listOf("destination_owner", "destination_repo", "owner_type", "visibility"),
                listOf("fork") to listOf("destination_owner", "destination_repo", "owner_type", "visibility", "source_owner", "source_repo"),
                listOf("import") to listOf("destination_owner", "destination_repo", "owner_type", "visibility", "source_owner", "source_repo", "source_ref", "copy_mode"),
                listOf("clone") to listOf("source_owner", "source_repo", "source_ref"),
                listOf("status") to listOf("operation", "operation_id"),
                listOf("status") to listOf("operation", "destination_owner", "destination_repo", "owner_type", "visibility", "expected_repository_id")
            )
            "github_write" -> listOf(listOf("commit") to listOf("branch", "expected_head_sha", "message", "files"))
            "github_commit" -> listOf(
                listOf("branch", "delete_branch") to listOf("branch", "expected_head_sha"),
                listOf("delete_fixture_branch") to listOf("branch", "expected_head_sha", "origin_head_sha"),
                listOf("commit", "commit_staged_patch") to listOf("stage_id", "branch", "message", "expected_head_sha")
            )
            "github_pr" -> listOf(
                listOf("list", "copilot_tasks") to emptyList(),
                listOf("headers", "context", "comments", "reviews", "threads") to listOf("pull_number"),
                listOf("create") to listOf("title", "head", "base"),
                listOf("update", "merge", "review", "ready", "draft", "agent_merge_enable", "agent_merge_update", "agent_merge_disable") to listOf("pull_number", "expected_head_sha"),
                listOf("agent_merge_status") to listOf("pull_number"),
                listOf("copilot_create_task") to listOf("request_id", "prompt", "base_ref", "expected_base_sha"),
                listOf("copilot_task_status") to listOf("task_id"),
                listOf("copilot_task_status") to listOf("request_id"),
                listOf("copilot_task_status") to listOf("gateway_job_id"),
                listOf("comment") to listOf("pull_number", "body", "expected_head_sha"),
                listOf("reply") to listOf("pull_number", "comment_id", "body", "expected_head_sha"),
                dev.chungjungsoo.gptmobile.data.github.GitHubCollaboration.prActions.toList() to listOf("pull_number", "expected_head_sha")
            )
            "github_issue" -> listOf(listOf("list") to emptyList(), listOf("headers", "context", "comments", "history") to listOf("issue_number"), listOf("create") to listOf("title"), listOf("update") to listOf("issue_number", "expected_updated_at"), dev.chungjungsoo.gptmobile.data.github.GitHubCollaboration.issueActions.toList() to listOf("issue_number", "expected_updated_at")) +
                dev.chungjungsoo.gptmobile.data.github.GitHubIssueManagement.requiredFields.map { (action, required) -> listOf(action) to required }
            "github_ci" -> listOf(
                listOf("failure", "workflows", "definitions", "runs", "status") to emptyList(),
                listOf("run", "artifacts", "jobs") to listOf("run_id"),
                listOf("rerun", "rerun_failed_jobs", "rerun_all", "cancel") to listOf("run_id", "run_attempt", "expected_head_sha"),
                listOf("job", "logs", "jobs") to listOf("job_id"),
                listOf("dispatch") to listOf("workflow_id", "ref", "expected_head_sha")
            )
            else -> return null
        }
        val default = when (operation) {
            "github_repository" -> "capabilities"
            "github_commit", "github_write" -> "commit"
            "github_search" -> "search"
            "github_pr" -> "context"
            "github_issue" -> "list"
            else -> "workflows"
        }
        return JsonArray(
            listOf(buildJsonObject { put("required", JsonArray(listOf(JsonPrimitive("view_cursor")))) }) +
                listOfNotNull(prListAlternative(operation)) + alternatives.mapNotNull { (allActions, required) ->
                    val actions = allowedActions?.let { allActions.filter(it::contains) } ?: allActions
                    if (actions.isEmpty()) return@mapNotNull null
                    buildJsonObject {
                        put("properties", buildJsonObject { put("action", buildJsonObject { put("enum", JsonArray(actions.map(::JsonPrimitive))) }) })
                        put("required", JsonArray((required + if (default in actions) emptyList() else listOf("action")).map(::JsonPrimitive)))
                    }
                }
        )
    }
    private fun prListAlternative(operation: String): JsonObject? = if (operation == "github_pr") {
        buildJsonObject {
            put(
                "properties",
                buildJsonObject {
                    dev.chungjungsoo.gptmobile.data.github.GitHubActionIdentity.prListDefaults.forEach { put(it, buildJsonObject {}) }
                }
            )
            put("additionalProperties", false)
        }
    } else {
        null
    }

    enum class ReadRule(vararg val fields: String) {
        RANGE_ARRAY("ranges"),
        SOURCE_REQUIRED("ranges", "evidence_id"),
        RANGE_OBJECT("ranges"),
        RANGE_FIELDS("ranges", "path", "start_line", "end_line", "max_lines", "start_offset"),
        REPOSITORY_FILE_PATH("ranges", "path"),
        RANGE_OFFSET("ranges", "start_offset"),
        LINE_WINDOW("ranges", "start_line", "end_line", "max_lines")
    }

    enum class CiRule {
        BRANCH_NAME,
        COMMIT_SHA,
        POSITIVE_ID,
        WORKFLOW_SELECTOR,
        MISSING_SELECTOR,
        UNUSED_FIELD,
        LOG_START,
        LOG_ORDER,
        LOG_SPAN
    }

    /** Only fixed rule and field identities from the enforcing branch, never argument values. */
    data class CiRejection(val rule: CiRule, val fields: Set<String>)

    /** Fixed constraint names only; source paths and requested text never enter reports. */
    fun readWindowFailures(range: JsonObject): Set<String> = buildSet {
        fun number(key: String) = (range[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        val start = number("start_line") ?: 1.takeIf { "start_line" !in range }
        val end = number("end_line")
        val maximum = number("max_lines")
        if (start == null || start < 1) add("BAD_START")
        if ("end_line" in range && "max_lines" in range) add("CONFLICTING_LIMITS")
        if ("max_lines" in range && (maximum == null || maximum !in 1..2000)) add("BAD_MAX_LINES")
        if ("end_line" in range && (end == null || end != -1 && start != null && (end < start || end.toLong() - start >= 2000))) add("BAD_END")
    }

    fun errors(operation: String, args: JsonObject, readRules: MutableSet<ReadRule>? = null, ciRejections: MutableSet<CiRejection>? = null): List<String> {
        fun text(key: String) = (args[key] as? JsonPrimitive)?.content.orEmpty()
        val errors = mutableListOf<String>()
        fun readError(rule: ReadRule, message: String) {
            errors += message
            readRules?.add(rule)
        }
        fun ciError(rule: CiRule, fields: Set<String>, message: String) {
            errors += message
            if (operation == "github_ci" || operation == "github_pr") ciRejections?.add(CiRejection(rule, fields))
        }
        fun required(vararg keys: String) {
            keys.filter { text(it).isBlank() }.forEach { ciError(CiRule.MISSING_SELECTOR, setOf(it), "$it is required") }
        }
        fun positive(key: String) {
            if (key in args && text(key).toLongOrNull()?.let { it > 0 } != true) ciError(CiRule.POSITIVE_ID, setOf(key), "$key must be a positive integer ID returned by discovery")
        }
        fun unused(vararg keys: String) {
            keys.filter { it in args }.forEach { ciError(CiRule.UNUSED_FIELD, setOf(it), "$it is not used by this action; choose the intended action or remove the field before dispatch") }
        }
        for (key in listOf("branch", "from_branch")) {
            if (key in args && runCatching { dev.chungjungsoo.gptmobile.data.github.normalizeGitHubBranch(text(key)) }.isFailure) {
                ciError(CiRule.BRANCH_NAME, setOf(key), "$key must be a valid branch name or refs/heads/name; do not use a tag or revision expression")
            }
        }
        for (key in listOf("commit_sha", "source_commit_sha", "expected_head_sha", "expected_base_sha", "head_sha", "tree_sha", "origin_head_sha")) {
            if (key in args && (!text(key).matches(Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")) || text(key).all { it == '0' })) {
                ciError(CiRule.COMMIT_SHA, setOf(key), "$key must be a real commit/tree SHA, not a placeholder; discover the current head with github_context action=branch before retrying")
            }
        }
        if ("expected_source_sha256" in args) {
            if (operation != "github_ci" || text("action") != "logs") {
                unused("expected_source_sha256")
            } else if (!text("expected_source_sha256").matches(Regex("[a-f0-9]{64}"))) {
                ciError(CiRule.COMMIT_SHA, setOf("expected_source_sha256"), "expected_source_sha256 must be the exact 64-character lowercase source_sha256 from a captured job log")
            }
        }
        when (operation) {
            "github_repository" -> {
                val action = text("action").ifBlank { "capabilities" }
                if (action !in setOf("capabilities", "clone") && !(action == "status" && text("operation_id").isNotBlank())) required("destination_owner", "destination_repo", "owner_type", "visibility")
                if (action in setOf("fork", "import", "clone")) required("source_owner", "source_repo")
                if (action in setOf("import", "clone")) required("source_ref")
                if (action == "import") required("copy_mode")
                if (action == "status") {
                    required("operation")
                    if (text("operation_id").isBlank()) required("expected_repository_id")
                }
                if ("operation_id" in args && !text("operation_id").matches(Regex("repoop_[a-f0-9]{32}"))) errors += "operation_id must come from a retained gateway repository operation receipt"
                positive("expected_repository_id")
                unused("owner", "repo", "commit_sha")
                when (action) {
                    "create" -> unused("source_owner", "source_repo", "source_ref", "source_commit_sha", "copy_mode", "default_branch_only", "expected_head_sha", "expected_repository_id", "operation_id", "operation")
                    "fork" -> unused("source_ref", "source_commit_sha", "copy_mode", "auto_init", "expected_head_sha", "expected_repository_id", "operation_id", "operation")
                    "import" -> unused("auto_init", "default_branch_only", "expected_repository_id", "operation_id", "operation")
                    "clone" -> unused("destination_owner", "destination_repo", "owner_type", "visibility", "copy_mode", "auto_init", "default_branch_only", "expected_head_sha", "expected_repository_id", "operation_id", "operation", "description")
                }
            }
            "github_context" -> {
                contextPrerequisites[text("action")]?.let { required(it) }
                if (text("action") == "organization_repositories") {
                    if (!text("organization").matches(Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?"))) errors += "organization must be the exact selected organization login"
                    if ((text("page").toIntOrNull() ?: 1) > 1) required("expected_account_id", "expected_organization_id", "expected_account_binding")
                    positive("expected_account_id")
                    positive("expected_organization_id")
                    unused("query", "owner", "repo", "ref", "branch", "commit_sha", "base_sha", "stage_id")
                } else {
                    unused("organization", "expected_account_id", "expected_organization_id", "expected_account_binding")
                }
                if ("engineering_task_id" in args) {
                    if (text("action") != "recovery") errors += "engineering_task_id is only used by read-only native approval recovery"
                    unused("fixture_plan", "ref", "stage_id", "branch", "base_sha", "commit_sha")
                }
                if ("fixture_plan" in args) {
                    if (text("action") != "recovery") errors += "fixture_plan is only used by read-only fixture recovery"
                    required("branch", "base_sha", "commit_sha")
                    unused("ref", "stage_id")
                }
            }
            "github_watch_checks" -> {
                positive("pr_number")
                positive("run_id")
                if ("commit_sha" in args && !text("commit_sha").matches(Regex("[a-fA-F0-9]{40}"))) errors += "commit_sha must be the exact 40-character head to monitor"
                if (args["all_checks"] == JsonPrimitive(true) && !wholeCommitWatch(args)) errors += "all_checks requires the exact commit_sha"
                if (watchSelectors.none(args::containsKey) && !wholeCommitWatch(args)) errors += "provide pr_number, run_id, or all_checks=true with the exact commit_sha"
                if (args["follow_pr"] == JsonPrimitive(true) && ("pr_number" !in args || "run_id" in args)) errors += "follow_pr requires pr_number without a fixed run_id"
                if ("run_attempt" in args && "run_id" !in args) errors += "run_attempt requires run_id"
                if ("wait_timeout_seconds" in args && text("wait_timeout_seconds").toIntOrNull()?.let { it in 1..30 } != true) errors += "wait_timeout_seconds must be 1..30; omit it for the existing background subscription"
            }
            "github_read" -> {
                if ("ranges" in args && args["ranges"] !is JsonArray) readError(ReadRule.RANGE_ARRAY, "ranges must be an array of source range objects")
                if (text("evidence_id").isBlank() && (args["ranges"] as? JsonArray).isNullOrEmpty()) {
                    readError(ReadRule.SOURCE_REQUIRED, "provide ranges=[{path, start_line, end_line or max_lines}] or a retained evidence_id; end_line=-1 reads to EOF within the output bound")
                }
                (args["ranges"] as? JsonArray).orEmpty().forEachIndexed { index, item ->
                    val range = item as? JsonObject
                    if (range == null) {
                        readError(ReadRule.RANGE_OBJECT, "ranges[$index] must be a source range object")
                        return@forEachIndexed
                    }
                    if (range.keys.any { it !in readRangeFields }) {
                        readError(ReadRule.RANGE_FIELDS, "ranges[$index] accepts only path, start_line, end_line, max_lines and start_offset")
                    }
                    val path = (range["path"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
                    if (runCatching { GitHubWorkspaceClient.filePath(path) }.isFailure) readError(ReadRule.REPOSITORY_FILE_PATH, "ranges[$index].path must be a relative repository file path")
                    fun number(key: String) = (range[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                    val offset = number("start_offset")
                    if ("start_offset" in range && (offset == null || offset < 0)) readError(ReadRule.RANGE_OFFSET, "ranges[$index].start_offset must be an integer from 0 through ${Int.MAX_VALUE}")
                    if (readWindowFailures(range).isNotEmpty()) {
                        readError(ReadRule.LINE_WINDOW, "ranges[$index] needs start_line>=1 and either max_lines=1..2000 or an ordered end_line spanning at most 2000 lines; end_line=-1 means bounded EOF. Do not combine end_line with max_lines. Split larger explicit reads into ranges such as 1..2000, 2001..4000")
                    }
                }
            }
            "github_commit" -> {
                when (text("action")) {
                    "branch" -> {
                        required("branch", "expected_head_sha")
                        unused("stage_id", "message")
                        if (("fixture_resources" in args || "fixture_workflow" in args) && text("fixture_plan") != dev.chungjungsoo.gptmobile.data.github.GitHubOwnedFixtures.PLAN) errors += "fixture_resources requires the explicit content fixture plan"
                        if ("fixture_workflow" in args) required("fixture_resources")
                    }
                    "delete_branch" -> {
                        required("branch", "expected_head_sha")
                        unused("stage_id", "message", "from_branch", "fixture_plan", "origin_head_sha")
                    }
                    "delete_fixture_branch" -> {
                        required("branch", "expected_head_sha", "origin_head_sha")
                        unused("stage_id", "message", "from_branch", "fixture_plan")
                    }
                    else -> required("stage_id", "expected_head_sha", "branch", "message")
                }
                if (text("action") != "branch") unused("fixture_resources", "fixture_workflow")
                if ("expected_head_sha" in args && !text("expected_head_sha").matches(Regex("[a-fA-F0-9]{40}"))) errors += "expected_head_sha must be the current 40-character branch head"
            }
            "github_stage_patch" -> {
                if (args["commit_immediately"] == JsonPrimitive(true)) required("branch", "expected_head_sha", "message")
                if ("restore_stage_id" in args) {
                    required("restore_stage_id")
                    if (listOf("edits", "target_file", "search_snippet", "replacement_snippet").any { it in args }) errors += "restore_stage_id cannot be combined with new edits"
                    return errors
                }
                val compound = listOf("target_file", "search_snippet", "replacement_snippet").any { it in args }
                if (compound) {
                    required("target_file", "search_snippet")
                    if ("replacement_snippet" in args && text("search_snippet") == text("replacement_snippet")) {
                        errors += "search_snippet and replacement_snippet are identical. Use github_read to inspect the file, then stage an actual change."
                    }
                    if ("replacement_snippet" !in args) errors += "replacement_snippet is required (empty text deletes the exact anchor)"
                    if ("edits" in args) errors += "use either a target_file replacement or edits, not both"
                } else if ((args["edits"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().any {
                        it["old_text"] != null && it["old_text"] == it["new_text"]
                    }
                ) {
                    errors += "old_text and new_text are identical. Read the pinned file before staging an edit."
                } else if ((args["edits"] as? JsonArray).isNullOrEmpty()) {
                    errors += "provide target_file, search_snippet and replacement_snippet, or SHA-checked edits; select the intended repository revision before staging"
                }
            }
            "github_ci" -> {
                positive("run_id")
                positive("job_id")
                (args["workflow_id"] as? JsonPrimitive)?.let { id ->
                    if ((!id.isString && id.content.toLongOrNull()?.let { it > 0 } != true) ||
                        runCatching { dev.chungjungsoo.gptmobile.data.github.normalizeGitHubWorkflowSelector(id.content) }.isFailure
                    ) {
                        ciError(CiRule.WORKFLOW_SELECTOR, setOf("workflow_id"), "workflow_id must be a positive integer or a discovered workflow filename")
                    }
                }
                when (text("action")) {
                    "run", "artifacts" -> required("run_id")
                    "rerun", "rerun_failed_jobs" -> required("run_id", "run_attempt", "expected_head_sha")
                    "rerun_all", "cancel" -> {
                        required("run_id", "run_attempt", "expected_head_sha")
                        unused("job_id")
                    }
                    "job", "logs" -> required("job_id")
                    "jobs" -> if ("run_id" !in args && "job_id" !in args) ciError(CiRule.MISSING_SELECTOR, setOf("run_id", "job_id"), "jobs requires run_id to list jobs, or job_id to inspect one job; obtain IDs from action=runs")
                    "dispatch" -> {
                        required("workflow_id", "ref", "expected_head_sha")
                        unused("run_id", "job_id", "run_attempt")
                    }
                }
                if (text("action") != "dispatch") unused("inputs")
                if ("expected_head_sha" in args && !text("expected_head_sha").matches(Regex("[a-fA-F0-9]{40}"))) ciError(CiRule.COMMIT_SHA, setOf("expected_head_sha"), "expected_head_sha must be the current 40-character workflow head")
                val start = text("start_line").ifBlank { "1" }.toLongOrNull()
                val end = text("end_line").toLongOrNull()
                if (start == null || start !in 1..Int.MAX_VALUE.toLong() || end != null && (end < start || end - start >= 2000)) {
                    errors += "log start_line/end_line must be positive and ordered, spanning at most 2000 lines"
                    val rule = when {
                        start == null || start !in 1..Int.MAX_VALUE.toLong() -> CiRule.LOG_START
                        end != null && end < start -> CiRule.LOG_ORDER
                        else -> CiRule.LOG_SPAN
                    }
                    val fields = if (rule == CiRule.LOG_START) setOf("start_line") else setOf("start_line", "end_line")
                    ciRejections?.add(CiRejection(rule, fields))
                }
            }
            "github_pr" -> {
                val action = (dev.chungjungsoo.gptmobile.data.github.GitHubActionIdentity.canonicalArguments(operation, args)["action"] as? JsonPrimitive)?.content.orEmpty().ifBlank { "context" }
                if (action in dev.chungjungsoo.gptmobile.data.github.GitHubCollaboration.prActions) required("pull_number", "expected_head_sha")
                positive("pull_number")
                if ("review_inventory" in args && action != "context") unused("review_inventory")
                if ("inventory_after_page" in args) {
                    if (args["review_inventory"] != JsonPrimitive(true)) unused("inventory_after_page")
                    val cursor = args["inventory_after_page"] as? JsonPrimitive
                    if (cursor == null || cursor.isString || cursor.content.toIntOrNull() !in 1..59) errors += "inventory_after_page must identify a completed nonterminal review page"
                }
                if (args["review_inventory"] == JsonPrimitive(true)) {
                    required("pull_number", "expected_head_sha", "expected_base_sha")
                    unused("page", "per_page", "check_page", "include_health", "include_checks", "include_files", "include_patches")
                }
                positive("comment_id")
                if (action != "list") unused("sort", "direction")
                val copilotFields = arrayOf("request_id", "task_id", "gateway_job_id", "prompt", "base_ref", "head_ref", "model", "custom_agent", "create_pull_request")
                if (action !in dev.chungjungsoo.gptmobile.data.github.GitHubCopilotTasks.actions) {
                    unused(*copilotFields)
                } else {
                    unused("pull_number", "title", "body", "head", "base", "state", "draft", "comment_id", "event", "comments", "allowed_actions", "reviewers", "team_reviewers", "labels", "assignees", "reaction", "lock_reason", "merge_method", "thread_id", "after", "review_id", "reaction_id", "label", "expected_comment_updated_at", "include_patches", "include_files", "include_checks", "include_health", "check_page")
                }
                when (action) {
                    "copilot_create_task" -> {
                        required("request_id", "prompt", "base_ref", "expected_base_sha")
                        unused("task_id", "gateway_job_id", "page", "per_page")
                        if (!text("request_id").matches(Regex("[A-Za-z0-9_.:-]{1,80}"))) errors += "request_id must be a stable identifier of 1 to 80 characters"
                        if ("head_ref" in args) required("expected_head_sha") else unused("expected_head_sha")
                        runCatching { dev.chungjungsoo.gptmobile.data.github.GitHubCopilotTasks.creationBody(args) }.exceptionOrNull()?.message?.let(errors::add)
                    }
                    "copilot_task_status" -> {
                        val selectors = listOf("task_id", "request_id", "gateway_job_id").filter { text(it).isNotBlank() }
                        if (selectors.size != 1) errors += "copilot_task_status requires exactly one task_id, request_id or gateway_job_id from its saved receipt"
                        selectors.forEach { if (text(it).length > 256 || text(it).any(Char::isISOControl)) errors += "$it must be a bounded opaque identifier from its saved receipt" }
                        unused("prompt", "base_ref", "head_ref", "model", "custom_agent", "create_pull_request", "expected_base_sha", "expected_head_sha", "page", "per_page")
                    }
                    "copilot_tasks" -> unused(*copilotFields, "expected_base_sha", "expected_head_sha")
                    "create" -> {
                        required("title", "head", "base")
                        unused("pull_number", "comment_id", "event", "comments", "state", "expected_updated_at")
                        if (text("head").isNotBlank() && text("head") == text("base")) errors += "head and base must differ; discover branches and existing pull requests before creating a PR"
                    }
                    "update" -> {
                        required("pull_number", "expected_head_sha")
                        if (listOf("title", "body", "base", "state").none { it in args }) errors += "update requires at least one of title, body, base or state"
                        if ("state" in args && text("state") !in setOf("open", "closed")) errors += "state must be open or closed for an update"
                        unused("head", "draft", "comment_id", "event", "comments")
                        if ("draft" in args) errors += "Use action=ready or action=draft for an explicit draft-state transition"
                    }
                    "agent_merge_status" -> {
                        required("pull_number")
                        unused("title", "body", "head", "base", "state", "draft", "comment_id", "event", "comments", "expected_head_sha", "allowed_actions")
                    }
                    "agent_merge_enable", "agent_merge_update", "agent_merge_disable" -> {
                        required("pull_number", "expected_head_sha")
                        unused("title", "body", "head", "base", "state", "draft", "comment_id", "event", "comments")
                        if (action == "agent_merge_disable") {
                            unused("allowed_actions")
                        } else {
                            if (action == "agent_merge_update" && "allowed_actions" !in args) {
                                errors += "agent_merge_update requires explicit allowed_actions"
                            }
                            if ("allowed_actions" in args) {
                                val allowed = args["allowed_actions"] as? JsonArray
                                val selected = allowed
                                    ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content }
                                    .orEmpty()
                                val wrongCount = selected.size !in 1..2
                                val wrongTypes = selected.size != allowed?.size
                                val duplicates = selected.distinct().size != selected.size
                                val invalidValues = selected.any { it !in setOf("fix_ci", "resolve_merge_conflicts") }
                                if (wrongCount || wrongTypes || duplicates || invalidValues) {
                                    errors += "allowed_actions must contain 1 or 2 distinct values from fix_ci, resolve_merge_conflicts"
                                }
                            }
                        }
                    }
                    "merge", "ready", "draft" -> {
                        required("pull_number", "expected_head_sha")
                        unused("title", "body", "head", "base", "state", "draft", "comment_id", "event", "comments")
                    }
                    "comment", "reply" -> {
                        required("pull_number", "expected_head_sha", "body")
                        if (action == "reply") required("comment_id") else unused("comment_id")
                        unused("title", "head", "base", "state", "draft", "event", "comments")
                    }
                    "review" -> required("pull_number", "expected_head_sha")
                    "list" -> {
                        unused("pull_number", "title", "body", "draft", "comment_id", "event", "comments")
                        runCatching { dev.chungjungsoo.gptmobile.data.github.GitHubPullRequestQuery.parameters(args) }.exceptionOrNull()?.message?.let(errors::add)
                    }
                    "context", "headers", "comments", "reviews" -> unused("title", "body", "head", "base", "draft", "comment_id", "event", "comments")
                }
                if (action == "review") {
                    val inline = (args["comments"] as? JsonArray).orEmpty()
                    if (inline.isEmpty() && text("event") != "APPROVE" && text("body").isBlank()) {
                        errors += "a COMMENT or REQUEST_CHANGES review needs body text or inline comments; APPROVE may omit body"
                    }
                }
            }
            "github_issue" -> {
                dev.chungjungsoo.gptmobile.data.github.GitHubIssueManagement.nativeActions[text("action")]?.let { native ->
                    runCatching { dev.chungjungsoo.gptmobile.data.github.GitHubIssueManagement.validate(native, args) }.exceptionOrNull()?.let {
                        errors += it.message ?: "Invalid issue management arguments."
                    }
                }
                if (text("action") in dev.chungjungsoo.gptmobile.data.github.GitHubCollaboration.issueActions) required("issue_number", "expected_updated_at")
                positive("issue_number")
                when (text("action")) {
                    "headers", "context", "comments", "history" -> if (text("issue_number").isBlank()) {
                        errors += "issue_number is required; use github_issue action=list to discover an existing issue number before retrying"
                    }
                    "create" -> {
                        required("title")
                        unused("issue_number", "expected_updated_at", "state")
                    }
                    "update" -> {
                        required("issue_number", "expected_updated_at")
                        if (text("state") == "all") errors += "state=all is only valid for listing issues"
                        if (listOf("title", "body", "state").none { it in args }) errors += "update requires at least one of title, body or state"
                    }
                }
            }
            "github_release" -> {
                positive("workflow_run_id")
                positive("release_id")
                if (text("action") != "detail") unused("release_id")
                when (text("action")) {
                    "detail" -> if ("release_id" in args) unused("tag_name") else required("tag_name")
                    "tag", "create_tag", "publish" -> required("tag_name")
                }
                if (text("action") == "create_tag" && text("target_commitish").isBlank() && text("ref").isBlank()) errors += "create_tag requires target_commitish or ref from repository discovery"
                if (text("action") !in setOf("publish")) unused("inputs", "release_strategy")
            }
        }
        if (operation in setOf("github_pr", "github_issue")) {
            when (text("action")) {
                "resolve_thread", "reopen_thread" -> required("thread_id")
                "dismiss_review" -> required("review_id", "body")
                "edit_comment", "edit_review_comment" -> required("comment_id", "body", "expected_comment_updated_at")
                "remove_label" -> required("label")
                "react" -> required("reaction")
                "remove_reaction" -> required("reaction", "reaction_id")
                "add_labels" -> if ((args["labels"] as? JsonArray).isNullOrEmpty()) errors += "labels must be nonempty"
                "add_assignees", "remove_assignees" -> if ((args["assignees"] as? JsonArray).isNullOrEmpty()) errors += "assignees must be nonempty"
                "request_reviewers", "remove_reviewers" -> if ((args["reviewers"] as? JsonArray).isNullOrEmpty() && (args["team_reviewers"] as? JsonArray).isNullOrEmpty()) errors += "Supply reviewers or team_reviewers"
            }
        }
        return errors
    }
}
