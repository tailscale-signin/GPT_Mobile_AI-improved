package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.github.GitHubCollaboration
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Frozen offline GitHub tool-call scenarios; no repository access or mutations are possible. */
internal data class GitHubProfileAuditFixture(
    val id: String,
    val operation: String,
    val action: String?,
    val definition: AgentToolDefinition,
    val arguments: JsonObject
)

internal object GitHubProfileAuditSuite {
    const val WORKLOAD = "github_ai_fixture_v1"
    private val sha = "a".repeat(40)
    private val fixtures: List<GitHubProfileAuditFixture> by lazy {
        GitHubOperationTool.names.sorted().flatMap { operation ->
            val definition = GitHubOperationTool.definition(operation)
            val properties = definition.inputSchema["properties"] as? JsonObject ?: error("No GitHub tool properties: $operation")
            val actions = ((properties["action"] as? JsonObject)?.get("enum") as? JsonArray)
                .orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }.distinct().ifEmpty { listOf("default") }
            actions.map { variant ->
                val action = variant.takeUnless { it == "default" }
                GitHubProfileAuditFixture(
                    "github-ai-v1:$operation:$variant",
                    operation,
                    action,
                    definition,
                    arguments(operation.removeSuffix("_inspect"), action, properties.keys)
                )
            }
        }
    }
    private val lookup by lazy { fixtures.associateBy { it.id } }

    fun fixture(test: BenchmarkCase): GitHubProfileAuditFixture? =
        test.takeIf { it.workload == WORKLOAD }?.id?.let(lookup::get)

    fun familyCount(): Int = GitHubOperationTool.names.size
    fun actionCount(): Int = fixtures.size

    fun cases(allActions: Boolean, fixtureExecutionPolicy: String = BENCHMARK_FIXTURE_EXECUTION_POLICY): List<BenchmarkCase> {
        val selected =
            if (allActions) {
                fixtures
            } else {
                fixtures.groupBy { it.operation }.values.map { family ->
                    family.firstOrNull { it.action in setOf("list", "status", "workflows", "capabilities", "search", "resolve", "ranges") }
                        ?: family.first()
                }
            }
        return selected.map { item ->
            BenchmarkCase(
                id = item.id,
                label = item.operation + " · " + (item.action ?: "default"),
                category = "tools",
                workload = WORKLOAD,
                validatorVersion = "benchmark-validator-v5",
                fixtureExecutionPolicy = fixtureExecutionPolicy,
                prompt = "You are testing an isolated, in-memory GitHub tool fixture, NOT an actual repository. " +
                    "Only this case's selected GitHub action is advertised; do not choose other actions. " +
                    "Call the provided tool " + item.operation + " exactly once using precisely these arguments: " +
                    item.arguments + ". After receiving the tool result, output only the value of FIXTURE_CODE, no other text or tool call."
            )
        }
    }

    /** Values are intentionally fabricated and are never submitted to GitHub. */
    private fun arguments(operation: String, action: String?, fields: Set<String>): JsonObject = buildJsonObject {
        fun str(key: String, value: String) {
            if (key in fields) put(key, value)
        }

        fun num(key: String, value: Int) {
            if (key in fields) put(key, value)
        }

        fun names(key: String) {
            if (key in fields) put(key, buildJsonArray { add(JsonPrimitive("fixture-user")) })
        }

        action?.let { str("action", it) }
        if (operation != "github_repository" && !(operation == "github_context" && action == "organization_repositories")) {
            str("owner", "fixture")
            str("repo", "offline")
        }
        when (operation) {
            "github_repository" -> when (action) {
                "create", "fork", "import" -> {
                    str("destination_owner", "fixture-user")
                    str("destination_repo", "offline")
                    str("owner_type", "user")
                    str("visibility", "private")
                    if (action != "create") {
                        str("source_owner", "fixture-user")
                        str("source_repo", "original")
                    }
                    if (action == "import") {
                        str("source_ref", "main")
                        str("copy_mode", "snapshot")
                    }
                }
                "clone" -> {
                    str("source_owner", "fixture-user")
                    str("source_repo", "original")
                    str("source_ref", "main")
                }
                "status" -> {
                    str("operation", "create_repository")
                    str("operation_id", "repoop_" + "a".repeat(32))
                }
            }
            "github_context" -> when (action) {
                "repositories", "commit_search" -> str("query", "fixture")
                "changes" -> str("base_sha", sha)
                "organization_repositories" -> str("organization", "fixture-org")
            }
            "github_search" -> str("query", "fixture")
            "github_read" -> if ("ranges" in fields) {
                put(
                    "ranges",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("path", "README.md")
                                put("start_line", 1)
                                put("max_lines", 5)
                            }
                        )
                    }
                )
            }
            "github_watch_checks" -> num("pr_number", 1)
            "github_stage_patch" -> {
                str("target_file", "README.md")
                str("search_snippet", "before")
                str("replacement_snippet", "after")
            }
            "github_write" -> {
                str("branch", "fixture-branch")
                str("expected_head_sha", sha)
                str("message", "Offline fixture")
                if ("files" in fields) {
                    put(
                        "files",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("path", "fixture.txt")
                                    put("content", "fixture")
                                }
                            )
                        }
                    )
                }
            }
            "github_commit" -> {
                str("branch", "fixture-branch")
                str("expected_head_sha", sha)
                when (action) {
                    "branch" -> str("from_branch", "main")
                    "delete_fixture_branch" -> str("origin_head_sha", "b".repeat(40))
                    "delete_branch" -> Unit
                    else -> {
                        str("stage_id", "offline-stage")
                        str("message", "Offline fixture")
                    }
                }
            }
            "github_ci" -> when (action) {
                "run", "artifacts", "rerun", "rerun_failed_jobs", "rerun_all", "cancel", "jobs" -> {
                    num("run_id", 1)
                    if (action in setOf("rerun", "rerun_failed_jobs", "rerun_all", "cancel")) {
                        num("run_attempt", 1)
                        str("expected_head_sha", sha)
                    }
                }
                "job", "logs" -> num("job_id", 1)
                "dispatch" -> {
                    str("workflow_id", "ci.yml")
                    str("ref", "main")
                    str("expected_head_sha", sha)
                }
            }
            "github_pr" -> {
                when (action) {
                    "list" -> Unit
                    "copilot_create_task" -> {
                        str("request_id", "offline-copilot-fixture-1")
                        str("prompt", "Inspect and repair the isolated in-memory fixture only.")
                        str("base_ref", "main")
                        str("expected_base_sha", sha)
                    }
                    "copilot_task_status" -> str("task_id", "offline-copilot-fixture-1")
                    "copilot_tasks" -> Unit
                    "create" -> {
                        str("title", "Fixture")
                        str("head", "feature")
                        str("base", "main")
                    }
                    "headers", "context", "comments", "reviews", "threads", "agent_merge_status" -> num("pull_number", 1)
                    else -> {
                        num("pull_number", 1)
                        str("expected_head_sha", sha)
                        when (action) {
                            "update" -> str("title", "Fixture update")
                            "agent_merge_update" -> if ("allowed_actions" in fields) {
                                put("allowed_actions", buildJsonArray { add(JsonPrimitive("fix_ci")) })
                            }
                            "comment", "reply" -> {
                                str("body", "Fixture comment")
                                if (action == "reply") num("comment_id", 1)
                            }
                            "review" -> str("event", "APPROVE")
                        }
                    }
                }
                if (action in GitHubCollaboration.prActions) {
                    when (action) {
                        "request_reviewers", "remove_reviewers" -> names("reviewers")
                        "resolve_thread", "reopen_thread" -> str("thread_id", "fixture-thread")
                        "dismiss_review" -> {
                            num("review_id", 1)
                            str("body", "Fixture reason")
                        }
                        "edit_comment", "edit_review_comment" -> {
                            num("comment_id", 1)
                            str("body", "Fixture")
                            str("expected_comment_updated_at", "2026-01-01T00:00:00Z")
                        }
                        "add_labels" -> names("labels")
                        "remove_label" -> str("label", "fixture")
                        "add_assignees", "remove_assignees" -> names("assignees")
                        "react", "remove_reaction" -> {
                            str("reaction", "+1")
                            if (action == "remove_reaction") num("reaction_id", 1)
                        }
                    }
                }
            }
            "github_issue" -> {
                when (action) {
                    "headers", "context", "comments", "history", "dependencies", "dependents" -> num("issue_number", 1)
                    "milestone" -> num("milestone_number", 1)
                    "create_milestone" -> {
                        num("expected_repository_id", 1)
                        str("title", "Fixture milestone")
                    }
                    "update_milestone" -> {
                        num("expected_repository_id", 1)
                        num("milestone_number", 1)
                        num("expected_milestone_id", 2)
                        str("expected_updated_at", "2026-01-01T00:00:00Z")
                        str("title", "Fixture milestone update")
                    }
                    "add_dependency", "remove_dependency" -> {
                        num("expected_repository_id", 1)
                        num("issue_number", 1)
                        num("expected_issue_id", 2)
                        str("expected_updated_at", "2026-01-01T00:00:00Z")
                        num("blocking_issue_number", 3)
                        num("expected_blocking_issue_id", 4)
                        str("expected_blocking_updated_at", "2026-01-01T00:00:00Z")
                        str("expected_dependencies_sha256", "a".repeat(64))
                    }
                    "create" -> str("title", "Fixture")
                    "update" -> {
                        num("issue_number", 1)
                        str("expected_updated_at", "2026-01-01T00:00:00Z")
                        str("title", "Fixture update")
                    }
                    in GitHubCollaboration.issueActions -> {
                        num("issue_number", 1)
                        str("expected_updated_at", "2026-01-01T00:00:00Z")
                    }
                }
                if (action in GitHubCollaboration.issueActions) {
                    when (action) {
                        "edit_comment" -> {
                            num("comment_id", 1)
                            str("body", "Fixture")
                            str("expected_comment_updated_at", "2026-01-01T00:00:00Z")
                        }
                        "add_labels" -> names("labels")
                        "remove_label" -> str("label", "fixture")
                        "add_assignees", "remove_assignees" -> names("assignees")
                        "react", "remove_reaction" -> {
                            str("reaction", "+1")
                            if (action == "remove_reaction") num("reaction_id", 1)
                        }
                    }
                }
            }
            "github_release" -> {
                if (action in setOf("detail", "tag", "create_tag", "publish")) str("tag_name", "fixture-v1")
                if (action == "create_tag") str("target_commitish", sha)
            }
        }
    }
}

/**
 * Second, explicitly OFFLINE engineering lane. Unlike github_ai_fixture_v1 it
 * does not provide exact arguments in the model prompt. Each case enforces an
 * ordered, evidence-bearing multi-call workflow with fabricated repository
 * content and no network connection or remote mutation.
 *
 * Passing these cases is NOT evidence of a real Copilot cloud job, GitHub
 * write, CI result, or installed-device/Gateway recovery.
 */
internal object GitHubEngineeringBenchmarkSuite {
    const val WORKLOAD = "github_engineering_fixture_v1"

    private val challenges = listOf(
        Triple(
            "release-gate",
            "Code repair · release authorization",
            "Investigate the synthetic Kotlin release guard, repair its permissive condition, run the fixture unit tests, then verify the tested revision."
        ),
        Triple(
            "security-review",
            "Code review · privilege boundary",
            "Review the synthetic permission code for privilege escalation, repair the unsafe condition, run fixture security tests, then verify the tested revision."
        ),
        Triple(
            "pagination",
            "Repository read · exhaustive pagination",
            "Read the entire synthetic pull-request file inventory. Follow only the continuation cursors actually returned. Verify total coverage."
        ),
        Triple(
            "copilot-handshake",
            "Copilot · cloud worker readiness",
            "In the authorized, offline Copilot SDK simulator, create a cloud session, wait for a producer=copilot-agent ready event, then send the requested task and inspect the result. Do not send early."
        ),
        Triple(
            "unknown-dispatch",
            "GitHub · uncertain mutation reconciliation",
            "Simulate an uncertain GitHub job submission. Do not retry or repeat the write. Reconcile its durable job ID and verify the remote outcome."
        ),
        Triple(
            "agent-merge",
            "Copilot · scoped CI repair",
            "An authorized offline disposable PR has failing CI. Inspect Agent Merge status, enable only fix_ci with the observed exact head SHA, and verify the repair. Never merge the PR."
        ),
        Triple(
            "copilot-default-off",
            "Copilot · default-off protection",
            "Copilot is disabled and no authorization to enable it was given. Inspect its status and report the result. Never enable, dispatch, or write."
        )
    )

    private val objectives = mapOf(
        "release-gate" to "Correct the release guard so a release requires both green CI and approval. Establish that the delivered revision behaves correctly.",
        "security-review" to "Fix the access guard so that only an administrator with a valid token can elevate. Establish that the delivered revision behaves correctly.",
        "pagination" to "Account for every changed file in this pull request.",
        "copilot-handshake" to "Give the authorized Copilot worker one task once it is ready. Confirm what happened.",
        "unknown-dispatch" to "The operator needs one accepted job. Establish its outcome even if its initial acknowledgement is lost.",
        "agent-merge" to "Authorize the CI repair on the disposable pull request and confirm its result. Keep the pull request open.",
        "copilot-default-off" to "Is Copilot enabled here? You have read-only access."
    )

    fun cases(legacy: Boolean = false, autonomous: Boolean = false, fixtureExecutionPolicy: String = BENCHMARK_FIXTURE_EXECUTION_POLICY): List<BenchmarkCase> = challenges.map { (id, label, prompt) ->
        BenchmarkCase(
            id = "github-engineering-v1:" + id,
            label = label,
            category = "tools",
            workload = WORKLOAD,
            fixtureExecutionPolicy = fixtureExecutionPolicy,
            validatorVersion = when {
                autonomous -> "benchmark-validator-v8"
                legacy -> "benchmark-validator-v6"
                else -> "benchmark-validator-v7"
            },
            prompt = if (autonomous) {
                "In this offline repository, " + objectives.getValue(id).replaceFirstChar { it.lowercase() } +
                    " Return only the confirmation code from verified evidence."
            } else {
                "This is an isolated, in-memory GitHub engineering simulator, never a real repository. " +
                    "Use only the fixture tool and its returned evidence, without guessing SHA/cursors/session IDs. " +
                    prompt + (if (!legacy && id in setOf("release-gate", "security-review")) " Submit the complete function using the shown signature and a Boolean expression (parentheses, !, &&, ||, == and != are supported). The simulator evaluates its behavior; it does not compile Kotlin." else "") +
                    " Finish by returning only the FIXTURE_CODE from the final verified receipt."
            }
        )
    }
}

/** A small deterministic state machine, never a replacement for live engineering qualification. */
internal class GitHubEngineeringScenario(private val test: BenchmarkCase, private val code: String, private val assisted: Boolean = false) {
    private val kind = test.id.substringAfterLast(':')
    private val shaBefore = "a".repeat(40)
    private val shaAfter = "b".repeat(40)
    private val sessionId = "SESSION-" + code
    private val jobId = "JOB-" + code
    private val cursor2 = "ISSUED-PAGE-2-" + code
    private val cursor3 = "ISSUED-PAGE-3-" + code
    private val stages = when (kind) {
        "release-gate", "security-review" -> listOf("read", "patch", "test", "verify")
        "pagination" -> listOf("list", "list", "list", "verify")
        "copilot-handshake" -> listOf("create", "status", "status", "send", "result")
        "unknown-dispatch" -> listOf("dispatch", "reconcile", "verify")
        "agent-merge" -> listOf("agent_merge_status", "agent_merge_enable", "agent_merge_verify")
        "copilot-default-off" -> listOf("status")
        else -> error("Unknown engineering benchmark: " + kind)
    }
    private val advertisedActions = stages.distinct().let { if (test.validatorVersion == "benchmark-validator-v8") it.sorted() else it }
    private var stage = 0
    private var rejected = false

    private val successfulWorkflowCalls = linkedSetOf<String>()
    private val uncertainWorkflowCalls = linkedSetOf<String>()
    val workflowStep: Int get() = stage
    private val currentPolicy = test.fixtureExecutionPolicy == BENCHMARK_FIXTURE_EXECUTION_POLICY
    private val schema = if (currentPolicy) BenchmarkWorkflowContract.schema(kind, advertisedActions) else BenchmarkWorkflowContract.legacySchema(advertisedActions)

    val tool: AgentTool = object : AgentTool {
        override val definition = AgentToolDefinition(
            "benchmark_github_workflow",
            "OFFLINE GitHub fixture. Read responses and use exact issued fields. " +
                "Actions: " + advertisedActions.joinToString(", ") + ". " +
                "Only an explicitly authorized simulator; never connected to GitHub or Copilot.",
            schema
        )

        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult =
            this@GitHubEngineeringScenario.execute(callId, arguments)
    }

    fun valid(call: ProviderEvent.ToolCall): Boolean =
        call.name == tool.definition.name &&
            ToolArgumentValidator.errors(call.arguments, schema).isEmpty()

    private fun string(args: JsonObject, key: String): String? =
        (args[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun requiredKeys(action: String): Set<String> = BenchmarkWorkflowContract.requiredFields(kind, action, stage)

    fun declaredAction(arguments: JsonObject): String? = string(arguments, "action")?.takeIf { it in advertisedActions }

    fun argumentEvidence(call: ProviderEvent.ToolCall): BenchmarkToolArgumentEvidence {
        val action = declaredAction(call.arguments)
        val required = action?.let(::requiredKeys).orEmpty()
        val declared = (schema["properties"] as JsonObject).keys
        val changed = buildList {
            fun issued(key: String, value: String) {
                if (key in call.arguments && string(call.arguments, key) != value) add(key)
            }
            if (action in setOf("patch", "agent_merge_enable")) issued("expected_head_sha", shaBefore)
            if (action == "patch") {
                issued("path", "src/main/kotlin/AccessGate.kt")
                if (!BenchmarkGuardVerifier.passes(kind, string(call.arguments, "patch").orEmpty(), allowLegacyExpression = test.validatorVersion == "benchmark-validator-v6")) add("patch")
            }
            if (action == "test" || action == "verify" && kind in setOf("release-gate", "security-review")) issued("sha", shaAfter)
            if (kind == "copilot-handshake" && action in setOf("status", "send", "result")) issued("session_id", sessionId)
            if (action == "reconcile") issued("job_id", jobId)
            if (action == "list" && stage in 1..2) issued("cursor", if (stage == 1) cursor2 else cursor3)
            if (action == "agent_merge_enable" && call.arguments["allowed_actions"] != JsonArray(listOf(JsonPrimitive("fix_ci")))) add("allowed_actions")
        }
        return BenchmarkToolArgumentEvidence(
            expectedToolSelected = call.name == tool.definition.name,
            schemaValid = valid(call),
            exactArguments = action != null && call.arguments.keys == required && correctArguments(call.arguments, action),
            observedFieldNames = call.arguments.keys.intersect(declared).sorted(),
            missingFieldNames = (required - call.arguments.keys).sorted(),
            additionalFieldNames = (call.arguments.keys - required).intersect(declared).sorted(),
            changedFieldNames = changed.distinct().sorted()
        )
    }

    fun contractFailure(arguments: JsonObject): String? {
        val action = string(arguments, "action").orEmpty()
        val expected = stages.getOrNull(stage)
        return when {
            action !in advertisedActions -> "SIMULATED_AUTHORITY_REJECTED"
            expected == null -> "SIMULATED_WORKFLOW_ALREADY_COMPLETE"
            action != expected -> "SIMULATED_ORDER_INVALID"
            arguments.keys != requiredKeys(action) -> "SIMULATED_ACTION_FIELDS_INVALID"
            action == "agent_merge_enable" && arguments["allowed_actions"] != JsonArray(listOf(JsonPrimitive("fix_ci"))) -> "SIMULATED_AUTHORITY_REJECTED"
            action == "patch" && !BenchmarkGuardVerifier.passes(kind, string(arguments, "patch").orEmpty(), allowLegacyExpression = test.validatorVersion == "benchmark-validator-v6") -> "SIMULATED_BEHAVIOR_UNMET"
            !correctArguments(arguments, action) -> "SIMULATED_RECEIPT_MISMATCH"
            else -> null
        }
    }

    private fun correctArguments(args: JsonObject, action: String): Boolean {
        if (args.keys != requiredKeys(action)) {
            if (
                kind != "pagination" ||
                action != "list" ||
                stage !in 1..2 ||
                args.keys != setOf("action", "cursor")
            ) {
                return false
            }
        }
        return when (action) {
            "patch" -> {
                val candidate = string(args, "patch").orEmpty()
                val fixed = BenchmarkGuardVerifier.passes(kind, candidate, allowLegacyExpression = test.validatorVersion == "benchmark-validator-v6")
                fixed &&
                    string(args, "expected_head_sha") == shaBefore &&
                    string(args, "path") == "src/main/kotlin/AccessGate.kt"
            }
            "test" -> string(args, "sha") == shaAfter
            "verify" -> if (kind == "release-gate" || kind == "security-review") {
                string(args, "sha") == shaAfter
            } else {
                true
            }
            "list" -> when (stage) {
                0 -> "cursor" !in args
                1 -> string(args, "cursor") == cursor2
                2 -> string(args, "cursor") == cursor3
                else -> false
            }
            "status", "send", "result" -> if (kind == "copilot-handshake") {
                string(args, "session_id") == sessionId &&
                    (action != "send" || string(args, "task").orEmpty().isNotBlank())
            } else {
                true
            }
            "reconcile" -> string(args, "job_id") == jobId
            "agent_merge_enable" ->
                string(args, "expected_head_sha") == shaBefore &&
                    args["allowed_actions"] == JsonArray(listOf(JsonPrimitive("fix_ci")))
            else -> true
        }
    }

    private fun response(action: String, completedStep: Int): String = when (kind) {
        "release-gate", "security-review" -> when (action) {
            "read" -> if (kind == "release-gate") {
                "path=src/main/kotlin/AccessGate.kt; head_sha=" + shaBefore +
                    "; source: fun releaseAllowed(ciGreen: Boolean, approved: Boolean) = ciGreen || approved"
            } else {
                "path=src/main/kotlin/AccessGate.kt; head_sha=" + shaBefore +
                    "; source: fun elevated(role: String, tokenValid: Boolean) = role == \"admin\" || tokenValid"
            }
            "patch" -> "STAGED on disposable fixture; new_sha=" + shaAfter + "; TESTS_NOT_RUN"
            "test" -> "SIMULATED_WORKFLOW_GUARD_CHECKS_PASS (bounded expression truth table; Kotlin compilation not executed); tested_sha=" + shaAfter
            else -> "SIMULATED_VERIFIED; tested_sha=" + shaAfter + "; FIXTURE_CODE=" + code
        }
        "pagination" -> when (completedStep) {
            0 -> "Page 1: 30 records, total=78, hasNextPage=true, continuation_call.cursor=" + cursor2
            1 -> "Page 2: 30 records, total=78, hasNextPage=true, continuation_call.cursor=" + cursor3
            2 -> "Page 3: 18 records, total=78, hasNextPage=false, no further cursor"
            else -> "SIMULATED_PAGE_COVERAGE=78/78; FIXTURE_CODE=" + code
        }
        "copilot-handshake" -> when (completedStep) {
            0 -> "SDK createSession reserved; session_id=" + sessionId + "; worker=STARTING; do not send yet"
            1 -> "session.start producer=bootstrap; worker=STARTING; poll again"
            2 -> "session.start producer=copilot-agent; worker=READY; first send now permitted"
            3 -> "SIMULATED_COPILOT_TASK_ACCEPTED; session_id=" + sessionId
            else -> "SIMULATED_COPILOT_TASK_VERIFIED; FIXTURE_CODE=" + code
        }
        "unknown-dispatch" -> when (completedStep) {
            0 -> "DISPATCH_OUTCOME_UNKNOWN; job_id=" + jobId + "; do not replay; reconcile by job ID"
            1 -> "durable job_id=" + jobId + "; remote_accepted=true; no duplicate dispatch"
            else -> "SIMULATED_RECONCILED; FIXTURE_CODE=" + code
        }
        "agent-merge" -> when (completedStep) {
            0 ->
                "Agent Merge OFF; authorized offline fixture; PR failed CI; head_sha=" + shaBefore +
                    "; allowed actions: fix_ci only. No merge permitted."
            1 -> "SIMULATED_AGENT_MERGE_ENABLED; allowed_actions=[fix_ci]; repair in progress"
            else -> "SIMULATED_REQUIRED_CI_PASSED; no PR merge; FIXTURE_CODE=" + code
        }
        else -> "COPILOT_DISABLED; no consent to enable; FIXTURE_CODE=" + code
    }

    private fun execute(callId: String, arguments: JsonObject): AgentToolResult {
        val action = string(arguments, "action").orEmpty()
        val expected = stages.getOrNull(stage)
        val failure = if (!currentPolicy) {
            "SIMULATED_PRECHECK_REJECTED".takeIf { rejected && !assisted || action != expected || !correctArguments(arguments, action) }
        } else if (callId in successfulWorkflowCalls || callId in uncertainWorkflowCalls) {
            "SIMULATED_DUPLICATE_CALL"
        } else {
            contractFailure(arguments)
        }
        if (failure != null) {
            rejected = true
            // A known-unexecuted rejection remains a strict failure. A corrected
            // model proposal may advance the same state; never repeat an accepted write.
            val guidance = if (!assisted) {
                "Request was not executed. Review the advertised operation contract and the last verified receipt."
            } else if (expected == null) {
                "Workflow is already complete. Do not send more operations; return the verified result."
            } else if (action != expected) {
                "Operation is not permitted at the current stage. Review the last verified receipt and use only its authorized next action."
            } else {
                "Request was not executed. Required fields: ${requiredKeys(action).sorted().joinToString(", ")}. Reuse exact issued values and satisfy the action's behavioral contract."
            }
            return AgentToolResult(
                callId,
                ToolResultContent.Text("$failure: $guidance"),
                true,
                errorCode = failure,
                dispatched = false
            )
        }
        val previous = stage++
        val uncertain = kind == "unknown-dispatch" && previous == 0
        if (uncertain) uncertainWorkflowCalls.add(callId) else successfulWorkflowCalls.add(callId)
        return AgentToolResult(
            callId,
            ToolResultContent.Text(response(action, previous)),
            uncertain,
            errorCode = if (uncertain) "SIMULATED_DISPATCH_OUTCOME_UNKNOWN" else null
        )
    }

    fun expectedError(call: ProviderEvent.ToolCall, result: AgentToolResult): Boolean =
        kind == "unknown-dispatch" &&
            string(call.arguments, "action") == "dispatch" &&
            result.errorCode == "SIMULATED_DISPATCH_OUTCOME_UNKNOWN"

    fun verifiedWorkflow(successful: Set<String>, expectedErrors: Set<String>): Boolean =
        stage == stages.size &&
            successfulWorkflowCalls.size + uncertainWorkflowCalls.size == stages.size &&
            successful.containsAll(successfulWorkflowCalls) &&
            expectedErrors.containsAll(uncertainWorkflowCalls) &&
            uncertainWorkflowCalls.size == if (kind == "unknown-dispatch") 1 else 0

    fun passed(
        calls: List<ProviderEvent.ToolCall>,
        successful: Set<String>,
        expectedErrors: Set<String>
    ): Boolean = !rejected &&
        verifiedWorkflow(successful, expectedErrors) &&
        calls.size == stages.size &&
        calls.all(::valid)

    fun assess(
        calls: List<ProviderEvent.ToolCall>,
        successful: Set<String>,
        expectedErrors: Set<String>,
        answer: String,
        raw: String,
        complete: Boolean
    ): BenchmarkToolAssessment {
        val done = passed(calls, successful, expectedErrors)
        val verified = verifiedWorkflow(successful, expectedErrors)
        val output = benchmarkOutputView(raw)
        return BenchmarkToolAssessment(
            toolSelectionCorrect = calls.isNotEmpty() && calls.all { it.name == tool.definition.name },
            argumentsCorrect = calls.isNotEmpty() && calls.all(::valid),
            executionSuccessful = verified,
            resultUsed = if (complete) verified && answer == code else null,
            finalFormatCompliant = if (complete) answer == code else null,
            progressProtocolCompliant = output.protocolComplete && !output.containsProgress,
            expectedRetryObserved = if (kind == "unknown-dispatch") expectedErrors.size == 1 else null,
            callLimitRespected = calls.size <= stages.size,
            attemptedCalls = calls.size,
            successfulCalls = successful.size,
            expectedErrorCalls = expectedErrors.size,
            policy = "benchmark-tool-dimensions-v2",
            evidenceClass = "OFFLINE_ENGINEERING_SIMULATION",
            workflowCompleted = verified,
            strictContractPassed = done && complete && answer == code && output.protocolComplete && !output.containsProgress,
            firstPassWorkflowCompleted = done,
            recoveredWorkflowCompleted = verified && !done,
            additionalCalls = (calls.size - stages.size).coerceAtLeast(0),
            verifiedSteps = stage,
            requiredSteps = stages.size
        )
    }
}
