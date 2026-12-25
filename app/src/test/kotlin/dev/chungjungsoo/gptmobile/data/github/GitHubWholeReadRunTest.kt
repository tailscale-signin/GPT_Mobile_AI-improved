package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentRunEvent
import dev.chungjungsoo.gptmobile.data.agent.AgentRunLimits
import dev.chungjungsoo.gptmobile.data.agent.AgentRunner
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubPaginationBoundary
import dev.chungjungsoo.gptmobile.data.agent.tool.RepositoryGraphTool
import java.util.Base64
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One complete read-only GitHub test with the real runner, session, tool directory, evidence book
 * and phone map. Only the remote replies are synthetic. A single-component test cannot show that
 * the planner, the schema window and the stall guard agree over a whole run.
 */
class GitHubWholeReadRunTest {
    @Test fun aReadOnlyRunExercisesEveryAvailableCheckOnceAndNamesTheRest() = runBlocking {
        val run = run()
        val failure = run.failures.lastOrNull()
        val reasons = failure?.failureDetails?.get("stop_reason")
        assertTrue(run.describe(), run.failures.none { it.message.contains("stopped making progress") })
        // The directory page and the map preparation are the only schema lookups.
        assertTrue(run.describe(), run.calls.count { it.name == ProgressiveToolCatalog.NAME } <= 3)
        val reads = run.calls.filter { it.name != ProgressiveToolCatalog.NAME }
        assertEquals(run.describe(), reads.size, reads.distinctBy { it.name to it.arguments }.size)
        assertTrue(run.describe(), reads.any { it.name == GRAPH && it.arguments["action"] == JsonPrimitive("index") })
        // A sample reads at most two follow-on windows of a search that never ends.
        assertTrue(run.describe(), reads.count { it.name.startsWith("github_search") && "index_cursor" in it.arguments } in 1..2)
        run.assertOnlyGatewayChecksRemain()
        assertTrue("$reasons ${run.describe()}", failure == null)
    }

    /**
     * The recorded phone run asked 63 times for the schema of the map preparation, once before every read.
     * Its other tool schemas left no room for that schema beside the one that was reserved for the read.
     */
    @Test fun aNarrowContextPreparesTheMapWithoutAskingForItsSchemaAgain() = runBlocking {
        for (context in listOf(6_000, 8_192, 16_384)) {
            val run = run(contextTokens = context)
            val lookups = run.calls.filter { it.name == ProgressiveToolCatalog.NAME }
            assertTrue("context=$context ${run.describe()}", lookups.size <= 4)
            assertEquals("context=$context ${run.describe()}", 1, run.calls.count { it.name == GRAPH && it.arguments["action"] == JsonPrimitive("index") })
            run.assertOnlyGatewayChecksRemain()
        }
    }

    @Test fun aRepositoryWithoutMilestonesOrCloudTasksReportsThemAsExcluded() = runBlocking {
        val run = run()
        for ((id, code) in listOf("github_issue:milestone" to "EXCLUDED_REPOSITORY_HAS_NO_MILESTONES", "github_pr:copilot_task_status" to "EXCLUDED_REPOSITORY_HAS_NO_COPILOT_TASKS", "github_pr:agent_merge_status" to GitHubInapplicableChecks.AGENT_MERGE_NOT_VISIBLE)) {
            val row = run.rows.single { it.text("id") == id }
            assertEquals(JsonPrimitive(false), row["required"])
            assertEquals(code, row.text("exclusion_reason"))
        }
    }

    /** The phone map yields to a diagnostics export or a low heap. Its saved source allows one more try. */
    @Test fun anInterruptedMapPreparationDoesNotCostTheOtherChecks() = runBlocking {
        val run = run(interruptedIndexes = 1)
        assertTrue(run.describe(), run.failures.none { it.message.contains("stopped making progress") })
        val index = run.calls.filter { it.name == GRAPH && it.arguments["action"] == JsonPrimitive("index") }
        assertEquals(run.describe(), 2, index.size)
        run.assertOnlyGatewayChecksRemain()
    }

    /**
     * The recorded phone run rewrote the whole matrix after every read, although each receipt was already saved.
     * The matrix now follows at a bounded distance, and the last saved copy describes the finished run.
     */
    @Test fun theMatrixIsNotRewrittenAfterEveryReadAndItsLastCopyIsComplete() = runBlocking {
        val store = linkedMapOf<String, JsonObject>()
        val writes = mutableListOf<String>()
        val run = run(store = store, writes = writes)
        run.assertOnlyGatewayChecksRemain()
        val matrices = writes.count { it.startsWith("checklist_current_") }
        // At 1.5 seconds per call, 15 seconds hold ten calls.
        assertTrue("$matrices ${run.describe()}", matrices in 2..run.calls.size / 5)
        assertTrue(run.describe(), writes.count { it.startsWith("ev_") } >= run.calls.size - 1)
        val saved = store.entries.single { it.key.startsWith("checklist_current_") }.value
        val states = (saved.getValue("capabilities") as JsonArray).map { it.jsonObject }.associate { it.text("id") to it.text("status") }
        assertEquals(run.describe(), run.rows.associate { it.text("id") to it.text("status") }, states)
    }

    /** The checks that this phone cannot run stay excluded, and the report says what would include them. */
    @Test fun thePublishedReportSaysHowToIncludeTheGatewayChecks() = runBlocking {
        val run = run()
        run.assertOnlyGatewayChecksRemain()
        val gateway = run.rows.count { it.text("exclusion_reason") == GitHubInapplicableChecks.GATEWAY_NOT_CONNECTED }
        val steps = run.published.substringAfter("### Steps only you can take\n\n", "").substringBefore("\n\n")
        assertTrue(run.published.take(4000), steps.startsWith("- **Assign a Gateway.** $gateway checks run only on a Gateway"))
        // Nothing failed and GitHub reported no broad access, so no other step is named.
        assertEquals(steps, 1, steps.lines().size)
    }

    private class Run(val calls: List<ProviderEvent.ToolCall>, val failures: List<ProviderEvent.Failed>, val rows: List<JsonObject>, val unverified: List<String>, val published: String) {
        fun describe(): String = "calls=${calls.size} " + calls.joinToString("; ") { "${it.name.substringBefore("__")} ${it.arguments["action"] ?: it.arguments["names"] ?: ""}" }.take(3000) +
            " | failures=" + failures.joinToString { "${it.errorCode} ${it.message.take(160)}" } +
            " | open=" + rows.filter { it["required"] == JsonPrimitive(true) && it["status"] !in setOf(JsonPrimitive("PASSED"), JsonPrimitive("RECOVERED")) }.joinToString { "${it["id"]}:${it["blocker_code"]}" } +
            " | unverified=$unverified"

        /** Every check that the phone can run passed. The others are listed with their reason and never as passed. */
        fun assertOnlyGatewayChecksRemain() {
            assertEquals(describe(), emptyList<String>(), rows.filter { it["required"] == JsonPrimitive(true) && it["status"] !in setOf(JsonPrimitive("PASSED"), JsonPrimitive("RECOVERED")) }.map { it.text("id") })
            assertEquals(describe(), emptyList<String>(), unverified)
            val gateway = rows.filter { it["repository_graph_observation"] == JsonPrimitive("GATEWAY_REQUIRED") }
            assertTrue(describe(), gateway.size >= 8 && gateway.all { it.text("exclusion_reason") == GitHubInapplicableChecks.GATEWAY_NOT_CONNECTED && it.text("status") == "NOT_REQUESTED" })
        }
    }

    /**
     * A real repository moves while it is read: lists grow between two pages, a commit has more files than one
     * page, and a page is issued under one name of a tool and sent under the other.
     */
    @Test fun aLivingRepositoryNeedsOneFollowingPageOfEachList() = runBlocking {
        val run = run(living = true)
        assertEquals(run.describe(), emptyList<Any>(), run.failures)
        run.assertOnlyGatewayChecksRemain()
        val repeated = run.calls.filter { it.name != ProgressiveToolCatalog.NAME && it.name != GRAPH }
            .groupBy { it.name.githubReadFacade() to it.arguments }.filterValues { it.size > 1 }
        assertEquals(run.describe(), emptySet<Any>(), repeated.keys)
        for ((family, action) in listOf("github_context" to "commit", "github_context" to "branch_dependencies", "github_ci" to "definitions", "github_context" to "checks", "github_issue" to "list")) {
            assertEquals("$action ${run.describe()}", 2, run.calls.count { it.name.githubOperationFamily() == family && it.arguments.text("action") == action })
        }
    }

    /** New records push old ones onto the second page, and that page is the last one. */
    @Test fun aMovingListThatEndsOnItsSecondPageLeavesNoCheckOpen() = runBlocking {
        run(lastPage = 2).assertOnlyGatewayChecksRemain()
    }

    /** The phone sleeps or loses its network for ten minutes. Every first page has expired by then. */
    @Test fun aLongPauseLeavesNoExpiredPageOpen() = runBlocking {
        for (call in listOf(12, 30, 60)) {
            val run = run(pauseAtCall = call)
            run.assertOnlyGatewayChecksRemain()
            val reads = run.calls.filter { it.name != ProgressiveToolCatalog.NAME && it.name != GRAPH }
            assertTrue("$call ${run.describe()}", reads.groupBy { it.name to it.arguments }.all { it.value.size <= 2 })
        }
    }

    /** Several seconds per call are normal on a phone. The pages have to follow in time. */
    @Test fun aSlowPhoneReadsItsPagesBeforeTheyExpire() = runBlocking {
        for (seconds in listOf(8L, 15L, 30L)) run(callMillis = seconds * 1000).assertOnlyGatewayChecksRemain()
    }

    private suspend fun run(
        interruptedIndexes: Int = 0,
        contextTokens: Int = CONTEXT,
        living: Boolean = false,
        callMillis: Long = 1500,
        pauseAtCall: Int = 0,
        lastPage: Int = Int.MAX_VALUE,
        store: MutableMap<String, JsonObject> = linkedMapOf(),
        writes: MutableList<String> = mutableListOf()
    ): Run {
        var clock = 1_000_000L
        var started = 0
        val lists = Lists(GitHubPaginationBoundary({ clock }, { clock * 1_000_000 }), lastPage)
            .takeIf { callMillis != 1500L || pauseAtCall > 0 || lastPage != Int.MAX_VALUE }
        val calls = mutableListOf<ProviderEvent.ToolCall>()
        val map = phoneMap(interruptedIndexes)
        val native = GitHubOperationTool.names.filter { it in FAMILIES }.map { family ->
            val definition = GitHubOperationTool.definition(family, family + CONNECTION)
            tool(definition) { id, arguments ->
                clock += callMillis + if (++started == pauseAtCall) 600_000L else 0L
                reply(definition.name, id, arguments, living, lists)
            }
        } + tool(map.definition) { id, arguments ->
            clock += callMillis
            map.execute(id, arguments).copy(dispatched = true)
        }
        val definitions = native.map { it.definition }
        val catalog = requireNotNull(ProgressiveToolCatalog.create(definitions, REQUEST, githubMode = true, contextCeilingTokens = contextTokens))
        catalog.bindExecutionContracts(definitions)
        val authorized = definitions + catalog.definition
        val book = GitHubEvidenceBook(
            "task",
            "$OWNER/$REPO",
            "main",
            authorized.map { it.name }.toSet(),
            now = { clock },
            load = { id -> store[id] },
            save = { id, value ->
                writes += id
                store[id] = value
            },
            currentToolContracts = authorized.associate { it.name to it.inputSchema },
            authorizationRevision = "fixture"
        )
        book.retainTaskContract(REQUEST, 1, authorized, LIMIT)
        val task = book.effectiveIntegrationTask(REQUEST)
        assertTrue(GitHubChecklistScope.readOnly(task) && GitHubChecklistScope.boundedConformance(task))
        val delegate = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("The app plans this run without a model")
        }
        val session = GitHubVerifiedSession(
            delegate, book, task, { 8192 }, { delegate }, {}, {}, now = { clock }, authorizedTools = authorized,
            currentRequest = REQUEST, remainingToolCalls = { LIMIT - calls.size }, executionCallLimit = LIMIT
        )
        val events = AgentRunner(
            AgentRunLimits(githubTask = true, githubMode = true, githubTaskRequest = REQUEST, maxToolCalls = LIMIT, maxObservedToolCalls = 512, contextTokens = contextTokens, maxReplayTokens = 8000, maxReplayResultTokens = 2048),
            healthCatalog = catalog,
            onToolResult = book::observe,
            gitHubAdmissionContracts = definitions,
            retryClockMillis = { clock }
        ).run(session, native + catalog, dynamicTools = { native }, selectDefinitions = { catalog.selected(it) }).toList()
        events.filterIsInstance<AgentRunEvent.ToolStarted>().mapTo(calls) { it.call }
        val receipts = book.snapshot().first
        val rows = GitHubTestChecklist.rows(receipts, authorized, task).map { it.jsonObject }
        val report = GitHubCapabilityConformance.snapshot(
            task,
            JsonArray(rows),
            receipts,
            GitHubSelfTestFixtures.checkpoint(receipts),
            GitHubAuthorizedCatalog.snapshot(receipts, authorized),
            JsonArray(GitHubTestChecklist.pendingPages(receipts))
        )
        val unverified = (report.getValue("per_operation_results") as JsonArray).map { it.jsonObject }
            .filter { it["required"] == JsonPrimitive(true) && it.text("status") != "PASSED" }.map { it.text("operation") }
        return Run(calls, events.filterIsInstance<AgentRunEvent.Provider>().mapNotNull { it.event as? ProviderEvent.Failed }, rows, unverified, events.filterIsInstance<AgentRunEvent.Provider>().mapNotNull { (it.event as? ProviderEvent.TextDelta)?.text }.joinToString(""))
    }

    private fun tool(source: AgentToolDefinition, run: suspend (String, JsonObject) -> AgentToolResult) = object : AgentTool {
        override val definition = source
        override suspend fun execute(callId: String, arguments: JsonObject) = run(callId, arguments)
    }

    /** The app's own page tracker decides what an expired or a moved list looks like. */
    private class Lists(val pages: GitHubPaginationBoundary, val lastPage: Int)

    private fun Lists.assess(family: String, action: String, arguments: JsonObject, page: Int): GitHubPaginationBoundary.Assessment? {
        val raw = data(family, action, arguments, page)
        val field = raw.entries.firstOrNull { it.value is JsonArray }?.key?.takeIf { "pagination_progress" in raw } ?: return null
        val native = requireNotNull(GitHubOperationTool.nativeArguments(family, arguments))
        val dispatch = pages.preparePage(family, native)
        if (dispatch.checkpointExpired) return GitHubPaginationBoundary.Assessment(json("{}"), dispatch.errorCode)
        // One row of the page before this one was pushed onto it.
        val pushed = if (page > 1 && lastPage != Int.MAX_VALUE) listOf((data(family, action, arguments, page - 1).getValue(field) as JsonArray).last()) else emptyList()
        val changes = buildJsonObject {
            put(if (field == "checks") "check_runs" else field, JsonArray(pushed + raw.getValue(field).let { it as JsonArray }))
            put("has_more", page < lastPage)
            put("incomplete_results", false)
            if (family == "github_issue" && page < lastPage) put("continuation", json("""{"action":"list_issues","page":${page + 1},"after":"cursor-$page"}"""))
        }
        return pages.assessPage(family, native, JsonObject(raw - "pagination_progress" - "checks" + changes), dispatch.observation)
    }

    /** The app refuses the next page of an expired issue list and names a fresh first page. */
    private fun expired(tool: String, callId: String, arguments: JsonObject): AgentToolResult {
        val restart = JsonObject(arguments - "after" + mapOf("page" to JsonPrimitive(1), "verify_live" to JsonPrimitive(true)))
        val body = buildJsonObject {
            put("pagination_complete", false)
            put("last_remote_page", 1)
            put("complete", false)
            put("reason", "PAGINATION_CHECKPOINT_EXPIRED")
            put("has_more", false)
            put("traversal_state", "INCOMPLETE")
            put("correction_call", JsonObject(mapOf("tool" to JsonPrimitive(tool), "arguments" to restart)))
        }
        val receipt = buildJsonObject {
            put("schema", "github.pagination-restart.v2")
            put("call_id", callId)
            put("tool", tool)
            put("reason", "PAGINATION_CHECKPOINT_EXPIRED")
            put("dispatched", false)
            put("source_arguments", arguments)
            put("restart_arguments", restart)
            put("issued_cursor_sha256", GitHubRepositoryStateStore.digest(arguments.text("after")))
        }
        return AgentToolResult(callId, ToolResultContent.Json(body), true, errorCode = "GITHUB_PAGINATION_INCOMPLETE", dispatched = false, executionReceipt = receipt)
    }

    private fun reply(tool: String, callId: String, arguments: JsonObject, living: Boolean, lists: Lists? = null): AgentToolResult {
        val family = tool.substringBefore("__").removeSuffix("_inspect")
        val action = arguments.text("action")
        val local = family == "github_search" || family == "github_repository" || family == "github_context" && action in setOf("index", "efficiency", "capabilities", "recovery")
        val page = (arguments["page"] as? JsonPrimitive)?.intOrNull ?: 1
        val assessment = lists?.assess(family, action, arguments, page)
        if (assessment != null && assessment.data.isEmpty()) return expired(tool, callId, arguments)
        val data = assessment?.data ?: if (living) livingData(family, action, arguments, page) else data(family, action, arguments, page)
        val progress = data["pagination_progress"]
        val resources = JsonObject(arguments.filterKeys { it !in setOf("action", "verify_live") } + mapOf("owner" to JsonPrimitive(OWNER), "repo" to JsonPrimitive(REPO)))
        val execution = JsonObject(
            json(
                """{"schema":"github.dispatch.v1","phase":"${if (local) "LOCAL_OR_REPLAYED" else "OBSERVED"}","read_requests":${if (local) 0 else 1},"read_response_observations":${if (local) 0 else 1},
                "parent_result_successful":${assessment?.errorCode == null},"mutation_requests":0,"operation_outcome":{"handler":"COMPLETED"}}"""
            ) + ("resource_context" to resources) + listOfNotNull(progress?.let { "pagination_progress" to it })
        )
        val body = buildJsonObject {
            put("schema", "github.operation.v1")
            put("operation", family)
            put("local_page_complete", true)
            put("data", data)
            next(if (living) family + CONNECTION else tool, action, arguments, data, page)?.let { put("continuation_call", it) }
        }
        return AgentToolResult(callId, ToolResultContent.Json(body), assessment?.errorCode != null, errorCode = assessment?.errorCode, dispatched = !local, executionReceipt = execution)
    }

    /** GitHub always offers another page here, so only the sampling rules can end the run. */
    private fun next(tool: String, action: String, arguments: JsonObject, data: JsonObject, page: Int): JsonObject? {
        if (data["has_more"] != JsonPrimitive(true)) return null
        val cursor = when (action) {
            "search" -> mapOf("search_id" to data.getValue("search_id"), "index_cursor" to data.getValue("interval_end"))
            "definitions" -> mapOf("index_cursor" to JsonPrimitive(((arguments["index_cursor"] as? JsonPrimitive)?.intOrNull ?: 0) + 4))
            else -> mapOf("page" to JsonPrimitive(page + 1)) + listOfNotNull((data["continuation"] as? JsonObject)?.get("after")?.let { "after" to it })
        }
        return buildJsonObject {
            put("tool", tool)
            put("arguments", JsonObject(arguments + cursor))
        }
    }

    private fun livingData(family: String, action: String, arguments: JsonObject, page: Int): JsonObject {
        val start = (arguments["index_cursor"] as? JsonPrimitive)?.intOrNull ?: 0
        return when ("$family:$action") {
            "github_context:commit" -> json("""{"sha":"$HEAD","commit_sha":"$HEAD","page":$page,"per_page":30,"files":[{"filename":"file-$page.kt","status":"modified"}],"has_more":true}""")
            "github_context:branch_dependencies" -> json("""{"branch":{"name":"main"},"page":$page,"workflow_runs":{"total_count":2500,"workflow_runs":[{"id":${page + 700}}]},"has_more":true}""")
            "github_ci:definitions" -> json("""{"commit_sha":"$HEAD","total_count":34,"page_complete":true,"has_more":true,"workflows":[${(start until start + 4).joinToString { """{"path":".github/workflows/$it.yml"}""" }}]}""")
            else -> {
                val data = data(family, action, arguments, page)
                val progress = data["pagination_progress"] as? JsonObject
                if (page == 1 || progress == null) data else JsonObject(data + ("pagination_progress" to JsonObject(progress + ("upstream_changed_during_traversal" to JsonPrimitive(true)))))
            }
        }
    }

    private fun data(family: String, action: String, arguments: JsonObject, page: Int): JsonObject = when ("$family:$action") {
        "github_context:status" -> json("""{"repository":{"full_name":"$OWNER/$REPO","default_branch":"main"},"branch":"main","commit_sha":"$HEAD","open_pull_requests":[{"number":9,"head_sha":"$CHANGE","state":"open"}]}""")
        "github_context:resolve" -> json("""{"owner":"$OWNER","repo":"$REPO","branch":"main","commit_sha":"$HEAD","tree_sha":"$TREE"}""")
        "github_context:index" -> json("""{"commit_sha":"$HEAD","tree_sha":"$TREE","total_paths":5,"indexed_blobs":2,"eligible_paths":5,"complete":false,"tree_complete":true}""")
        "github_context:commit" -> json("""{"sha":"$HEAD","commit_sha":"$HEAD","files":[{"filename":"README.md","status":"modified"}],"has_more":false,"complete":true}""")
        "github_context:branch" -> json("""{"name":"main","commit_sha":"$HEAD","protected":false}""")
        "github_context:changes" -> json("""{"base_sha":"${arguments.text("base_sha")}","head_sha":"${arguments.text("commit_sha")}","comparison_method":"PINNED_TREE_PAIR","tree_walk":{"status":"IN_PROGRESS","directories_compared":4,"pending_directories":2},"files_observed":39,"files_confirmed":[{"filename":"app/Main.kt","status":"modified"}],"files":[],"complete":false}""")
        "github_context:branches" -> listing("items", page, 2) { json("""{"name":"branch-$it","commit":{"sha":"$HEAD"}}""") }
        "github_context:commits", "github_context:commit_search" -> listing("items", page, 2, HEAD) { json("""{"sha":"${"%040x".format(it + 900)}"}""") }
        "github_context:checks" -> listing("checks", page, 1, CHANGE) { json("""{"id":$it,"name":"check-$it","status":"completed","conclusion":"success"}""") }
        "github_pr:list" -> listing("pull_requests", page, 2) { json("""{"number":${if (it == 1) 9 else it + 20},"state":"open","head_sha":"$CHANGE","head":{"sha":"$CHANGE","ref":"topic"},"base":{"sha":"$HEAD","ref":"main"}}""") }
        "github_pr:copilot_tasks" -> json("""{"schema":"github.copilot-task.v1","tasks":[],"page":1,"has_more":false,"complete":true}""")
        // The real reply for a pull request that is not enrolled, or whose enrollment is hidden.
        "github_pr:agent_merge_status" -> json("""{"schema":"github.agent-merge.v1","state":"NOT_ENROLLED_OR_INACCESSIBLE","pull_number":9,"http_status":404}""")
        "github_pr:headers" -> json("""{"number":9,"state":"open","head_sha":"$CHANGE","base_sha":"$HEAD","head":{"sha":"$CHANGE"},"base":{"sha":"$HEAD"}}""")
        "github_pr:context" -> json("""{"pull_request":{"number":9,"head":{"sha":"$CHANGE"},"base":{"sha":"$HEAD"}},"head_sha":"$CHANGE","base_sha":"$HEAD","files":[{"filename":"README.md","sha":"$TREE"}],"page":1,"has_more":false,"complete":true}""")
        "github_pr:comments", "github_pr:reviews", "github_pr:threads" -> json("""{"items":[],"head_sha":"$CHANGE","page":1,"has_more":false,"complete":true}""")
        "github_issue:list" -> listing("items", page, 1) { json("""{"number":${it + 40},"title":"Issue","state":"open"}""") }
        "github_issue:milestones" -> json("""{"schema":"github.issue_management.v1","items":[],"page":1,"has_more":false,"complete":true}""")
        "github_issue:headers", "github_issue:context" -> json("""{"number":${arguments["issue_number"]},"state":"open","title":"Issue"}""")
        "github_issue:comments", "github_issue:history", "github_issue:dependencies", "github_issue:dependents" -> json("""{"issue_number":${arguments["issue_number"]},"items":[],"page":1,"has_more":false,"complete":true}""")
        "github_release:list" -> listing("items", page, 1) { json("""{"id":${it + 500},"tag_name":"v$it","draft":false}""") }
        "github_release:tags" -> listing("items", page, 1) { json("""{"name":"v$it","commit":{"sha":"$HEAD"}}""") }
        "github_release:detail" -> json("""{"id":${arguments["release_id"] ?: 501},"tag_name":"v1","draft":false}""")
        "github_release:tag", "github_release:status" -> json("""{"tag_name":"${arguments.text("tag_name")}","commit_sha":"$HEAD","status":"published"}""")
        "github_ci:workflows" -> listing("workflows", page, 1) { json("""{"id":$it,"name":"CI","path":".github/workflows/ci.yml","state":"active"}""") }
        "github_ci:runs" -> listing("workflow_runs", page, 1, CHANGE) { json("""{"id":${RUN + it - 1},"run_attempt":1,"head_sha":"$CHANGE","status":"completed","conclusion":"failure","workflow_id":1}""") }
        "github_ci:run", "github_ci:status" -> json("""{"id":$RUN,"run_attempt":1,"head_sha":"$CHANGE","status":"completed","conclusion":"failure"}""")
        "github_ci:jobs" -> listing("jobs", page, 1, CHANGE) { json("""{"id":${JOB + it - 1},"run_id":$RUN,"run_attempt":1,"head_sha":"$CHANGE","status":"completed","conclusion":"failure"}""") }
        "github_ci:job" -> json("""{"id":$JOB,"run_id":$RUN,"run_attempt":1,"head_sha":"$CHANGE","status":"completed","conclusion":"failure"}""")
        "github_ci:logs" -> json("""{"job_id":$JOB,"run_id":$RUN,"head_sha":"$CHANGE","start_line":1,"end_line":2,"lines":["one","two"],"total_lines":2,"has_more":false,"complete":true}""")
        "github_ci:failure" -> json("""{"run_id":$RUN,"head_sha":"$CHANGE","failed_jobs":[{"id":$JOB}],"complete":true}""")
        "github_ci:artifacts" -> json("""{"artifacts":[],"run_id":$RUN,"page":1,"has_more":false,"complete":true}""")
        "github_ci:definitions" -> json("""{"commit_sha":"$HEAD","definitions":[{"path":".github/workflows/ci.yml"}],"has_more":false,"complete":true}""")
        "github_read:ranges" -> json("""{"commit_sha":"$HEAD","items":[{"path":"README.md","sha":"$TREE","content":"# Sample","start_line":1,"end_line":1}],"complete":true}""")
        "github_watch_checks:" -> json("""{"status":"PENDING_CHECKS","head_sha":"${arguments.text("commit_sha")}","observations":1,"complete":false,"wait_outcome":"PENDING_TIMEOUT","background_subscription":false,"head_binding_verified":true}""")
        "github_search:search" -> window(arguments)
        "github_search:search_repository", "github_search:search_code" -> json("""{"query":"${arguments.text("query")}","mode":"paths","commit_sha":"$HEAD","items":[{"path":"README.md","sha":"$TREE"}],"has_more":false,"complete":true}""")
        else -> json("""{"action":"$action","commit_sha":"$HEAD","available":true,"complete":true}""")
    }

    private fun listing(field: String, page: Int, rows: Int, commit: String? = null, row: (Int) -> JsonObject) = buildJsonObject {
        commit?.let { put("commit_sha", it) }
        put(field, JsonArray((1..rows).map { row((page - 1) * rows + it) }))
        put("page", page)
        put("has_more", true)
        put("complete", false)
        put("pagination_progress", json("""{"schema":"github.pagination-progress.v1","remote_page":$page,"remote_pages_observed":${(1..page).toList()},"unique_records_observed":${page * rows},"complete":false}"""))
    }

    /** A path search that needs many windows. A sampled run must not read all of them. */
    private fun window(arguments: JsonObject): JsonObject {
        val start = (arguments["index_cursor"] as? JsonPrimitive)?.intOrNull ?: 0
        return json(
            """{"query":"${arguments.text("query")}","mode":"paths","commit_sha":"$HEAD","search_id":"${"e".repeat(64)}","interval_start":$start,"interval_end":${start + 1000},"total_candidate_files":50000,
            "page_complete":true,"items":${if (start == 0) """[{"path":"README.md","sha":"$TREE"}]""" else "[]"},"has_more":true,"complete":false}"""
        )
    }

    private fun phoneMap(interruptedIndexes: Int): RepositoryGraphTool {
        var interruptions = interruptedIndexes
        val sources = linkedMapOf(
            "app/src/main/kotlin/Chat.kt" to "package sample\nfun send() { deliver() }\nfun deliver() { println(1) }\n",
            "app/src/main/kotlin/Client.kt" to "package sample\nfun request() { send() }\n",
            "app/src/test/kotlin/ChatTest.kt" to "package sample\nfun testSend() { send() }\n",
            "app/build.gradle.kts" to "plugins { }\n",
            "README.md" to "# Sample\n"
        )
        val session = GitHubRepositorySession("account", "connection", "conversation", "map", GitHubRepositoryStateStore(), { path ->
            val sha = path.substringAfterLast('/')
            when {
                "/commits/" in path -> json("""{"sha":"$sha","commit":{"tree":{"sha":"$TREE"}}}""")
                "/git/trees/" in path -> buildJsonObject {
                    put("sha", TREE)
                    put("truncated", false)
                    put("tree", JsonArray(sources.keys.mapIndexed { index, name -> json("""{"path":"$name","sha":"${"%040x".format(index + 1)}","size":40,"type":"blob","mode":"100644"}""") }))
                }
                "/git/blobs/" in path -> buildJsonObject {
                    put("sha", sha)
                    put("encoding", "base64")
                    put("content", Base64.getEncoder().encodeToString(sources.values.toList()[sha.toInt(16) - 1].toByteArray()))
                }
                else -> error("Unexpected transport $path")
            }
        }, { _, _ -> error("The phone map must never write to GitHub") })
        val scope = GitHubConversationContext("connection", OWNER, REPO, "main", HEAD, "profile")
        return RepositoryGraphTool(GRAPH, repositoryScope = scope, accountIdentity = "account") { payload ->
            if (payload["action"] == JsonPrimitive("index") && interruptions-- > 0) {
                throw GatewayGraphResultException("READ_DEADLINE", "Phone source preparation yielded to diagnostic capture. Retained source remains available.", "READ_PHONE_INDEX_STATUS")
            }
            val options = payload["options"] as? JsonObject ?: JsonObject(emptyMap())
            session.repositoryMap(OWNER, REPO, JsonObject(payload - "options" + options + mapOf("ref" to JsonPrimitive("main"), "commit_sha" to JsonPrimitive(HEAD))))
        }
    }

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private companion object {
        const val REQUEST = "test github tools"
        const val OWNER = "owner"
        const val REPO = "sample"
        const val CONNECTION = "__github_api"
        const val GRAPH = "repository_graph$CONNECTION"
        const val CONTEXT = 32_768
        const val LIMIT = 384
        const val RUN = 71
        const val JOB = 72
        val HEAD = "a".repeat(40)
        val CHANGE = "c".repeat(40)
        val TREE = "b".repeat(40)
        val FAMILIES = setOf(
            "github_ci", "github_commit", "github_context", "github_context_inspect", "github_issue", "github_pr", "github_pr_inspect", "github_read",
            "github_release", "github_repository", "github_search", "github_stage_patch", "github_watch_checks", "github_write"
        )
    }
}

private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
