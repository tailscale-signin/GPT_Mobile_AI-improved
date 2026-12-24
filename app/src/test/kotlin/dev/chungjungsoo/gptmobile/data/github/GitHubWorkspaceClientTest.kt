package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubPaginationBoundary
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubTool
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubWorkspaceClientTest {
    @Test fun unexpectedNotModifiedWithoutCachedBodyRecoversByUnconditionalRead() = runTest {
        var requests = 0
        val http = HttpClient(
            MockEngine { request ->
                assertEquals("/repos/o/r/tags", request.url.encodedPath)
                assertEquals(null, request.headers["If-None-Match"])
                requests++
                if (requests == 1) {
                    respond("", HttpStatusCode.NotModified)
                } else {
                    respond("""[{"name":"recovered"}]""")
                }
            }
        )
        try {
            val args = buildJsonObject {
                put("owner", "o")
                put("repo", "r")
            }
            val result = GitHubWorkspaceClient("fixture-token", http, responseCache = GitHubResponseCache()).execute("list_tags", args).jsonObject
            assertEquals("recovered", result.getValue("items").jsonArray.single().jsonObject.getValue("name").jsonPrimitive.content)
            assertEquals(2, requests)
        } finally {
            http.close()
        }
    }

    @Test fun defaultChecksDispatchOneHundredRowsToBothIndependentFeeds() = runTest {
        val head = "a".repeat(40)
        var feeds = 0
        val http = HttpClient(
            MockEngine { request ->
                when (request.url.encodedPath) {
                    "/repos/o/r/commits/main" -> respond("""{"sha":"$head"}""")
                    "/repos/o/r/commits/$head/check-runs" -> {
                        feeds++
                        assertEquals("100", request.url.parameters["per_page"])
                        respond("""{"total_count":101,"check_runs":[]}""")
                    }
                    "/repos/o/r/commits/$head/status" -> {
                        feeds++
                        assertEquals("100", request.url.parameters["per_page"])
                        respond("""{"state":"pending","total_count":0,"statuses":[]}""")
                    }
                    else -> error("Unexpected endpoint ${request.url.encodedPath}")
                }
            }
        )
        try {
            val result = GitHubWorkspaceClient("fixture-token", http, conditionalReads = false).execute(
                "get_commit_status_summary",
                buildJsonObject {
                    put("owner", "o")
                    put("repo", "r")
                    put("ref", "main")
                }
            ).jsonObject
            assertEquals(2, feeds)
            assertEquals(JsonPrimitive(100), result["per_page"])
            assertEquals(JsonPrimitive(100), result.getValue("continuation").jsonObject["per_page"])
            assertEquals(JsonPrimitive(head), result.getValue("continuation").jsonObject["commit_sha"])
            assertEquals(JsonPrimitive("EMPTY"), result["legacy_status_feed_state"])
        } finally {
            http.close()
        }
    }

    @Test fun checkSummaryKeepsTheRequestedPageSizeAndImmutableRevisionAcrossBothFeeds() = runTest {
        val head = "a".repeat(40)
        // Both feeds are read side by side, so two requests can be recorded at the same moment.
        val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
        val http = HttpClient(
            MockEngine { request ->
                seen += request.url.toString()
                when (request.url.encodedPath) {
                    "/repos/o/r/commits/main", "/repos/o/r/commits/$head" -> respond("""{"sha":"$head"}""")
                    "/repos/o/r/commits/$head/check-runs" -> {
                        assertEquals("10", request.url.parameters["per_page"])
                        respond("""{"total_count":20,"check_runs":[]}""")
                    }
                    "/repos/o/r/commits/$head/status" -> {
                        assertEquals("10", request.url.parameters["per_page"])
                        respond("""{"total_count":0,"statuses":[]}""")
                    }
                    else -> error("Unexpected endpoint")
                }
            }
        )
        try {
            val client = GitHubWorkspaceClient("fixture-token", http, conditionalReads = false)
            val first = client.execute(
                "get_commit_status_summary",
                buildJsonObject {
                    put("owner", "o")
                    put("repo", "r")
                    put("ref", "main")
                    put("per_page", 10)
                    put("page", 1)
                }
            ).jsonObject
            val continuation = first.getValue("continuation").jsonObject
            assertEquals(JsonPrimitive(head), continuation["commit_sha"])
            assertEquals(JsonPrimitive(10), continuation["per_page"])
            val second = client.execute("get_commit_status_summary", JsonObject(continuation + mapOf("owner" to JsonPrimitive("o"), "repo" to JsonPrimitive("r")))).jsonObject
            assertEquals(JsonPrimitive(10), second["per_page"])
            assertEquals(JsonPrimitive(false), second["has_more"])
            assertFalse("continuation" in second)
            assertEquals(2, seen.count { "check-runs?" in it })
            assertEquals(2, seen.count { "/status?" in it })
            assertTrue(seen.filter { "page=2" in it }.all { head in it && "per_page=10" in it })
        } finally {
            http.close()
        }
    }

    @Test fun originalTaskPathRestrictionRunsBeforeNativeCommitPreparationAndAllowsOtherPaths() = runTest {
        var prepared = 0
        var requests = 0
        val http = HttpClient(
            MockEngine {
                requests++
                error("No HTTP request is required before retained patch admission")
            }
        )
        try {
            val client = GitHubWorkspaceClient("token", http, engineeringPrepare = { _, _ ->
                prepared++
                buildJsonObject { put("status", "PENDING_APPROVAL") }
            })
            fun args(path: String) = buildJsonObject {
                put("owner", "owner")
                put("repo", "repo")
                put("branch", "feature/task")
                put("expected_head_sha", "a".repeat(40))
                put("message", "Implement the accepted fix")
                put(
                    "files",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("path", path)
                                put("content", "updated")
                            }
                        )
                    }
                )
            }
            withContext(GitHubTaskIntentScope(GitHubTaskIntent.compile("Repair the feature. Do not edit locked.py."))) {
                val failure = runCatching { client.execute("commit_files", args("locked.py")) }.exceptionOrNull()
                assertTrue(failure is GitHubReadValidation)
                assertEquals("TASK_INTENT_PROHIBITED", (failure as GitHubReadValidation).code)
                assertEquals(0, prepared)
                assertEquals(0, requests)
                client.execute("commit_files", args("other.py"))
                assertEquals(1, prepared)
                assertEquals(0, requests)
            }
        } finally {
            http.close()
        }
    }

    @Test fun openPullInventoryPreservesCreationOrderIdentityForLatestBranchSelection() = runTest {
        val http = HttpClient(
            MockEngine { request ->
                assertEquals(HttpMethod.Get, request.method)
                assertEquals("/repos/o/r/pulls", request.url.encodedPath)
                respond("""[{"number":11,"state":"open","created_at":"2026-12-01T10:00:00Z","updated_at":"2026-12-06T10:00:00Z"},{"number":12,"state":"open","created_at":"2026-12-05T10:00:00Z","updated_at":"2026-12-05T10:00:00Z"}]""")
            }
        )
        try {
            val result = GitHubWorkspaceClient("token", http, conditionalReads = false).execute(
                "list_open_pull_requests",
                buildJsonObject {
                    put("owner", "o")
                    put("repo", "r")
                    put("per_page", 100)
                    put("page", 1)
                }
            ).jsonObject
            val items = result.getValue("items").jsonArray
            assertEquals(JsonPrimitive("2026-12-01T10:00:00Z"), items[0].jsonObject["created_at"])
            assertEquals(JsonPrimitive("2026-12-05T10:00:00Z"), items[1].jsonObject["created_at"])
            assertEquals(JsonPrimitive(false), result["has_more"])
            val tool = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_pr").copy(
                name = "github_pr__connection",
                githubSelectedRepository = "o/r",
                githubSelectedRef = "main"
            )
            val receipt = buildJsonObject {
                put("tool", tool.name)
                put("repository", "o/r")
                put("binding", "accepted-task")
                put("trusted", true)
                put("success", true)
                put("verification_eligible", true)
                put(
                    "arguments",
                    buildJsonObject {
                        put("action", "list")
                        put("state", "open")
                        put("per_page", 100)
                        put("page", 1)
                        put("verify_live", true)
                    }
                )
                put("result", result)
            }
            val plan = requireNotNull(GitHubReviewComparison.plan("Review the latest PR", listOf(tool), mapOf("inventory" to receipt)))
            assertEquals(JsonPrimitive(12), plan.nextCall?.arguments?.get("pull_number"))
        } finally {
            http.close()
        }
    }

    @Test fun fixtureAdmissionRechecksTopicAndLeavesOrdinaryBranchesIndependent() = runTest {
        var marked = true
        var reads = 0
        val http = HttpClient(
            MockEngine { request ->
                assertEquals(HttpMethod.Get, request.method)
                assertEquals("/repos/o/r", request.url.encodedPath)
                reads++
                respond(
                    """{"full_name":"o/r","private":true,"topics":${if (marked) "[\"${GitHubFixtureRepositoryPolicy.TOPIC}\"]" else "[]"}}""",
                    headers = io.ktor.http.headersOf("ETag", "\"metadata\"")
                )
            }
        )
        try {
            val client = GitHubWorkspaceClient("token", http)
            val fixture = buildJsonObject {
                put("owner", "o")
                put("repo", "r")
                put("branch", "codex-self-test/" + "d".repeat(20))
            }
            client.prepareFixtureCreation(fixture)
            marked = false
            val failure = runCatching { client.prepareFixtureCreation(fixture) }.exceptionOrNull()
            assertTrue(failure?.message.orEmpty().startsWith("ISOLATED_FIXTURE_REPOSITORY_REQUIRED:"))
            assertEquals(2, reads)
            client.prepareFixtureCreation(JsonObject(fixture + ("branch" to JsonPrimitive("feature/ordinary"))))
            assertEquals(2, reads)
        } finally {
            http.close()
        }
    }

    @Test fun selfTestBranchCreationRefreshesIsolationBeforeAnyRemoteMutation() = runTest {
        val head = "a".repeat(40)
        val branch = "codex-self-test/" + "d".repeat(20)
        var mutations = 0
        var metadataReads = 0
        val http = HttpClient(
            MockEngine { request ->
                if (request.method != HttpMethod.Get) mutations++
                when (request.url.encodedPath) {
                    "/repos/o/r/git/ref/heads/main" -> respond("""{"object":{"sha":"$head"}}""")
                    "/repos/o/r/git/ref/heads/codex-self-test%2F${"d".repeat(20)}" -> respond("""{"message":"Not Found"}""", HttpStatusCode.NotFound)
                    "/repos/o/r" -> {
                        metadataReads++
                        respond("""{"full_name":"o/r","private":true,"default_branch":"main","topics":[]}""")
                    }
                    else -> error("Unexpected fixture request ${request.method} ${request.url}")
                }
            }
        )
        try {
            val tool = GitHubTool("token", http, persistentState = false)
            val result = tool.execute(
                "create-fixture",
                buildJsonObject {
                    put("action", "create_branch")
                    put("owner", "o")
                    put("repo", "r")
                    put("branch", branch)
                    put("base", "main")
                    put("expected_head_sha", head)
                    put("fixture_plan", GitHubOwnedFixtures.PLAN)
                    put("select_created_branch", false)
                }
            )
            assertTrue(result.toString(), result.isError)
            assertEquals("ISOLATED_FIXTURE_REPOSITORY_REQUIRED", result.errorCode)
            assertEquals(1, metadataReads)
            assertEquals(0, mutations)
        } finally {
            http.close()
        }
    }

    @Test fun listReadsUseSameQueryNextLinksAndRetainApiVersionObservations() = runTest {
        val http = HttpClient(
            MockEngine { request ->
                assertEquals(GitHubWorkspaceClient.API_VERSION, request.headers["X-GitHub-Api-Version"])
                assertEquals("/repos/o/r/tags", request.url.encodedPath)
                respond(
                    """[{"name":"v1","commit":{"sha":"${"a".repeat(40)}"}}]""",
                    headers = io.ktor.http.headersOf(
                        "Link" to listOf("<https://api.github.com/repos/o/r/tags?per_page=30&page=2>; rel=\"next\""),
                        "X-GitHub-Request-Id" to listOf("NATIVE:123"),
                        "X-GitHub-Api-Version-Selected" to listOf(GitHubWorkspaceClient.API_VERSION)
                    )
                )
            }
        )
        try {
            val accounting = GitHubDispatchAccounting(record = {})
            val result = kotlinx.coroutines.withContext(accounting) {
                GitHubWorkspaceClient("token", http, conditionalReads = false).execute(
                    "list_tags",
                    buildJsonObject {
                        put("owner", "o")
                        put("repo", "r")
                    }
                ).jsonObject
            }
            assertEquals(JsonPrimitive(true), result["has_more"])
            assertEquals(JsonPrimitive(2), result["next_page"])
            assertEquals(JsonPrimitive("GITHUB_LINK_HEADER"), result["pagination_source"])
            val observed = accounting.finish(dev.chungjungsoo.gptmobile.data.agent.AgentToolResult("tags", ToolResultContent.Json(result), false), false).executionReceipt!!
            val api = observed.getValue("api_observations").jsonArray.single().jsonObject
            assertEquals(JsonPrimitive("NATIVE:123"), api["github_request_id"])
            assertEquals(JsonPrimitive("PASSED"), api.getValue("response_contract").jsonObject["status"])
        } finally {
            http.close()
        }
    }

    @Test fun malformedSuccessfulListIsAContractFailureNotAnEmptyList() = runTest {
        val http = HttpClient(MockEngine { respond("""{"items":[],"new_field":true}""") })
        try {
            val failure = runCatching {
                GitHubWorkspaceClient("token", http, conditionalReads = false).execute(
                    "list_tags",
                    buildJsonObject {
                        put("owner", "o")
                        put("repo", "r")
                    }
                )
            }.exceptionOrNull()
            assertTrue(failure is GitHubApiContractFailure)
            assertEquals(JsonPrimitive("FAILED"), (failure as GitHubApiContractFailure).evidence["status"])
        } finally {
            http.close()
        }
    }

    @Test fun anotherClientHydratesPaginationFromSharedFreshAndNotModifiedBodies() = runTest {
        for (action in listOf("list_tags", "list_branches")) {
            var requests = 0
            val cache = GitHubResponseCache()
            val http = HttpClient(
                MockEngine { request ->
                    requests++
                    if (requests == 1) {
                        respond(
                            """[{"name":"retained"}]""",
                            headers = io.ktor.http.headersOf(
                                "ETag" to listOf("\"inventory\""),
                                "Link" to listOf("<https://api.github.com/repos/o/r/${action.removePrefix("list_")}?per_page=30&page=2>; rel=\"next\"")
                            )
                        )
                    } else {
                        assertEquals("\"inventory\"", request.headers["If-None-Match"])
                        respond("", HttpStatusCode.NotModified)
                    }
                }
            )
            try {
                val args = buildJsonObject {
                    put("owner", "o")
                    put("repo", "r")
                }
                val first = GitHubWorkspaceClient("token", http, responseCache = cache).execute(action, args).jsonObject
                val second = GitHubWorkspaceClient("token", http, responseCache = cache).execute(action, args).jsonObject
                for (page in listOf(first, second)) {
                    assertEquals(JsonPrimitive(2), page["next_page"])
                    assertEquals(JsonPrimitive("GITHUB_LINK_HEADER"), page["pagination_source"])
                    assertEquals(JsonPrimitive(true), page["has_more"])
                }
                assertEquals(if (action == "list_branches") 1 else 2, requests)
            } finally {
                http.close()
            }
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun coalescedUncacheableReadsDeliverPaginationMetadataToEveryClient() = runTest {
        var requests = 0
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val scheduler = GitHubRequestScheduler(concurrency = 1)
        val http = HttpClient(
            MockEngine {
                requests++
                entered.complete(Unit)
                release.await()
                respond("""[{"name":"v1"}]""", headers = io.ktor.http.headersOf("Link", "<https://api.github.com/repos/o/r/tags?per_page=30&page=2>; rel=\"next\""))
            }
        )
        try {
            val args = buildJsonObject {
                put("owner", "o")
                put("repo", "r")
            }
            val first = async { GitHubWorkspaceClient("token", http, conditionalReads = false, scheduler = scheduler).execute("list_tags", args).jsonObject }
            entered.await()
            val second = async { GitHubWorkspaceClient("token", http, conditionalReads = false, scheduler = scheduler).execute("list_tags", args).jsonObject }
            runCurrent()
            release.complete(Unit)
            for (page in listOf(first.await(), second.await())) {
                assertEquals(JsonPrimitive(2), page["next_page"])
                assertEquals(JsonPrimitive("GITHUB_LINK_HEADER"), page["pagination_source"])
            }
            assertEquals(1, requests)
        } finally {
            http.close()
        }
    }

    @Test fun rejectedCanonicalContinuationRetainsTheObservedPage() = runTest {
        val paths = mutableListOf<String>()
        val http = HttpClient(
            MockEngine { request ->
                paths += request.url.encodedPath
                if (request.url.encodedPath == "/repos/o/r") {
                    respond("""{"id":123,"full_name":"o/r"}""")
                } else {
                    respond("""[{"name":"v1"}]""", headers = io.ktor.http.headersOf("Link", "<https://api.github.com/repositories/999/tags?per_page=30&page=2>; rel=\"next\""))
                }
            }
        )
        try {
            val args = buildJsonObject {
                put("action", "list_tags")
                put("owner", "o")
                put("repo", "r")
            }
            val boundary = GitHubPaginationBoundary()
            val dispatch = boundary.preparePage("github_release", args)
            val page = GitHubWorkspaceClient("token", http).execute("list_tags", args).jsonObject
            val result = boundary.assessPage("github_release", args, page, dispatch.observation)
            assertEquals("GITHUB_PAGINATION_INCOMPLETE", result.errorCode)
            assertEquals(JsonPrimitive(false), result.data["complete"])
            assertEquals(JsonPrimitive(1), result.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
            assertEquals(JsonPrimitive("v1"), result.data.getValue("items").jsonArray.single().jsonObject["name"])
            assertEquals(listOf("/repos/o/r/tags", "/repos/o/r"), paths)
        } finally {
            http.close()
        }
    }

    @Test fun successfulHundredItemPagesContinueBeforeCoverageIsEvaluated() = runTest {
        val pinned = "a".repeat(40)
        for ((operation, action) in listOf(
            "github_context" to "list_branches",
            "github_context" to "list_commits",
            "github_release" to "list_tags",
            "github_release" to "list_releases"
        )) {
            for (linkMode in listOf("named", "canonical", "absent")) {
                val pages = mutableListOf<Int>()
                var metadataReads = 0
                val http = HttpClient(
                    MockEngine { request ->
                        assertEquals(HttpMethod.Get, request.method)
                        if (request.url.encodedPath == "/repos/o/r") {
                            metadataReads++
                            respond("""{"id":123,"full_name":"o/r"}""")
                        } else if (request.url.encodedPath in setOf("/repos/o/r/commits/main", "/repos/o/r/commits/$pinned")) {
                            respond("""{"sha":"$pinned"}""")
                        } else {
                            assertEquals("/repos/o/r/${action.removePrefix("list_")}", request.url.encodedPath)
                            assertEquals("100", request.url.parameters["per_page"])
                            if (action == "list_commits") assertEquals(pinned, request.url.parameters["sha"])
                            val page = requireNotNull(request.url.parameters["page"]).toInt()
                            pages += page
                            val body = buildJsonArray {
                                (if (page == 1) 1..100 else 101..101).forEach { id ->
                                    add(
                                        buildJsonObject {
                                            put("id", id)
                                            put("name", "item-$id")
                                            put("tag_name", "v$id")
                                            put("sha", id.toString(16).padStart(40, '0'))
                                        }
                                    )
                                }
                            }
                            val next = io.ktor.http.URLBuilder(request.url).apply { parameters["page"] = "2" }.buildString().let {
                                if (linkMode == "canonical") it.replace("/repos/o/r/", "/repositories/123/") else it
                            }
                            respond(
                                body.toString(),
                                headers = if (linkMode != "absent" && page == 1) io.ktor.http.headersOf("Link", "<$next>; rel=\"next\"") else io.ktor.http.Headers.Empty
                            )
                        }
                    }
                )
                try {
                    val client = GitHubWorkspaceClient("token", http, conditionalReads = false)
                    val boundary = GitHubPaginationBoundary()
                    val arguments = buildJsonObject {
                        put("action", action)
                        put("owner", "o")
                        put("repo", "r")
                        put("ref", "main")
                        put("per_page", 100)
                    }
                    val dispatch = boundary.preparePage(operation, arguments)
                    assertEquals(null, dispatch.errorCode)
                    val first = boundary.assessPage(operation, arguments, client.execute(action, arguments).jsonObject, dispatch.observation)
                    assertEquals("$action first page (Link=$linkMode)", null, first.errorCode)
                    assertEquals(JsonPrimitive(true), first.data["has_more"])
                    assertEquals(JsonPrimitive(2), first.data["next_page"])
                    assertEquals(JsonPrimitive(100), first.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
                    val next = JsonObject(arguments + mapOf("page" to JsonPrimitive(2)) + if (action == "list_commits") mapOf("ref" to JsonPrimitive(pinned), "commit_sha" to JsonPrimitive(pinned)) else emptyMap())
                    val nextDispatch = boundary.preparePage(operation, next)
                    assertEquals(null, nextDispatch.errorCode)
                    val last = boundary.assessPage(operation, next, client.execute(action, next).jsonObject, nextDispatch.observation)
                    assertEquals(null, last.errorCode)
                    assertEquals(JsonPrimitive(true), last.data["complete"])
                    assertEquals(JsonPrimitive(101), last.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
                    assertEquals(listOf(1, 2), pages)
                    assertEquals(if (linkMode == "canonical") 1 else 0, metadataReads)
                } finally {
                    http.close()
                }
            }
        }
    }

    @Test fun failureDiscoveryPinsTheSelectedBranchBeforeLookingForFailedRuns() = runTest {
        val head = "a".repeat(40)
        val requests = mutableListOf<String>()
        val http = HttpClient(
            MockEngine { req ->
                requests += req.url.toString()
                when (req.url.encodedPath) {
                    "/repos/o/r/commits/main" -> respond("""{"sha":"$head"}""")
                    "/repos/o/r/actions/runs" -> {
                        assertEquals(head, req.url.parameters["head_sha"])
                        assertEquals("failure", req.url.parameters["status"])
                        assertEquals(null, req.url.parameters["branch"])
                        respond("""{"workflow_runs":[]}""")
                    }
                    "/repos/o/r/commits/$head/check-runs" -> respond("""{"total_count":0,"check_runs":[]}""")
                    "/repos/o/r/commits/$head/status" -> respond("""{"total_count":0,"statuses":[],"state":"pending"}""")
                    else -> error("Unexpected request ${req.url}")
                }
            }
        )
        try {
            val client = GitHubWorkspaceClient("token", http, conditionalReads = false)
            val result = client.execute(
                "ci_failure_digest",
                buildJsonObject {
                    put("owner", "o")
                    put("repo", "r")
                    put("ref", "main")
                }
            ).jsonObject
            assertEquals(JsonPrimitive(head), result["head_sha"])
            assertEquals(JsonPrimitive("no_failed_run"), result["status"])
            assertTrue(requests.first().endsWith("/commits/main"))
        } finally {
            http.close()
        }
    }

    @Test fun copilotAgentMergeUsesSelectedPrAndNeverCallsAutoMerge() = runTest {
        val expected = "a".repeat(40)
        var prState = "open"
        val methods = mutableListOf<HttpMethod>()
        val targets = mutableListOf<String>()
        var allowedAction = "fix_ci"
        val http = HttpClient(
            MockEngine { req ->
                methods += req.method
                targets += req.url.encodedPath
                when (req.url.encodedPath) {
                    "/repos/o/r/pulls/7" ->
                        respond("""{"state":"$prState","head":{"sha":"$expected","repo":{"full_name":"o/r"}}}""")
                    "/agents/repos/o/r/pulls/7/agent-merge" -> when (req.method) {
                        HttpMethod.Get -> respond("""{"allowed_actions":["$allowedAction"],"updated_at":"2026-11-18T00:00:00Z"}""")
                        HttpMethod.Put -> respond("""{"allowed_actions":["fix_ci"]}""")
                        HttpMethod.Delete -> respond("", HttpStatusCode.NoContent)
                        else -> error("Unsupported Agent Merge request")
                    }
                    else -> error("Unexpected request: ${req.url}")
                }
            }
        )
        try {
            val client = GitHubWorkspaceClient(
                "user-token",
                http,
                conditionalReads = false,
                connectionUid = "c",
                conversationId = "42",
                taskId = "agent-merge",
                stateStore = GitHubRepositoryStateStore(),
                durableIdentity = "user-identity"
            )
            val target = buildJsonObject {
                put("owner", "o")
                put("repo", "r")
                put("pull_number", 7)
            }
            val read = client.execute("agent_merge_status", target).jsonObject
            assertEquals(JsonPrimitive("ENROLLED"), read["state"])
            assertEquals(JsonPrimitive(false), read["agent_merge_controls_auto_merge"])
            assertFalse(targets.any { "auto-merge" in it })
            val oldRequests = methods.size
            val wrong = runCatching {
                client.execute("agent_merge_enable", JsonObject(target + mapOf("expected_head_sha" to JsonPrimitive("b".repeat(40)))))
            }
            assertTrue(wrong.isFailure)
            assertFalse(methods.drop(oldRequests).any { it == HttpMethod.Put })
            val mixed = Json.parseToJsonElement("""{"expected_head_sha":"$expected","allowed_actions":["fix_ci",false]}""").jsonObject
            assertTrue(runCatching { client.execute("agent_merge_enable", JsonObject(target + mixed)) }.isFailure)
            assertFalse(methods.drop(oldRequests).any { it == HttpMethod.Put })
            val enabled = client.execute(
                "agent_merge_enable",
                JsonObject(
                    target + mapOf(
                        "expected_head_sha" to JsonPrimitive(expected),
                        "allowed_actions" to buildJsonArray { add(JsonPrimitive("fix_ci")) }
                    )
                )
            ).jsonObject
            assertTrue(methods.contains(HttpMethod.Put))
            assertEquals(JsonPrimitive(false), enabled["agent_merge_controls_auto_merge"])
            val verification = enabled["enrollment_verification"]?.jsonObject
            assertEquals(JsonPrimitive("ENROLLMENT_VERIFIED"), verification?.get("state"))
            assertEquals(JsonPrimitive(expected), verification?.get("head_sha"))
            assertEquals(listOf(HttpMethod.Get, HttpMethod.Put, HttpMethod.Get, HttpMethod.Get), methods.takeLast(4))
            assertFalse(targets.any { "auto-merge" in it })
            val rejectedCount = methods.count { it == HttpMethod.Put }
            assertTrue(
                runCatching {
                    client.execute(
                        "agent_merge_update",
                        JsonObject(target + mapOf("expected_head_sha" to JsonPrimitive(expected), "allowed_actions" to buildJsonArray { add(JsonPrimitive("auto_merge")) }))
                    )
                }.isFailure
            )
            assertEquals(rejectedCount, methods.count { it == HttpMethod.Put })
            // A changed enrollment after an accepted PUT requires reconciliation.
            // Repeating the observation must not send the original PUT again.
            allowedAction = "resolve_merge_conflicts"
            val replay = client.execute(
                "agent_merge_enable",
                JsonObject(
                    target + mapOf(
                        "expected_head_sha" to JsonPrimitive(expected),
                        "allowed_actions" to buildJsonArray { add(JsonPrimitive("fix_ci")) }
                    )
                )
            ).jsonObject
            assertEquals(JsonPrimitive("RECONCILE_REQUIRED"), replay["status"])
            assertEquals(JsonPrimitive(false), replay["dispatched"])
            assertEquals(rejectedCount, methods.count { it == HttpMethod.Put })
            // GitHub allows cleanup even if eligibility changes after setup.
            prState = "closed"
            val disabled = client.execute(
                "agent_merge_disable",
                JsonObject(target + ("expected_head_sha" to JsonPrimitive(expected)))
            ).jsonObject
            assertEquals(JsonPrimitive(false), disabled["agent_merge_controls_auto_merge"])
            assertTrue(methods.contains(HttpMethod.Delete))
        } finally {
            http.close()
        }
    }

    @Test fun baselineCommitDetailPreservesSelectedRevisionAndConversationContext() = runTest {
        val selectedRef = "feature/review"
        val selectedSha = "a".repeat(40)
        val baselineSha = "b".repeat(40)
        val selectedTree = "c".repeat(40)
        val baselineTree = "d".repeat(40)
        val blobSha = "e".repeat(40)
        val content = "Selected feature source"
        val http = HttpClient(
            MockEngine { request ->
                assertEquals(HttpMethod.Get, request.method)
                respond(
                    when (request.url.encodedPath) {
                        "/repos/o/r/commits/feature%2Freview" -> """{"sha":"$selectedSha","commit":{"tree":{"sha":"$selectedTree"}}}"""
                        "/repos/o/r/commits/main", "/repos/o/r/commits/v1.2.3%2Bbuild7" -> """{"sha":"$baselineSha","commit":{"tree":{"sha":"$baselineTree"}},"files":[]}"""
                        "/repos/o/r/git/trees/$selectedTree" -> """{"sha":"$selectedTree","truncated":false,"tree":[{"path":"src/current.kt","type":"blob","size":${content.length},"sha":"$blobSha"}]}"""
                        "/repos/o/r/git/trees/$baselineTree" -> """{"sha":"$baselineTree","truncated":false,"tree":[]}"""
                        "/repos/o/r/git/blobs/$blobSha" -> """{"sha":"$blobSha","encoding":"base64","content":"${Base64.getEncoder().encodeToString(content.toByteArray())}"}"""
                        else -> error("Unexpected baseline context request: ${request.url}")
                    }
                )
            }
        )
        try {
            val store = GitHubRepositoryStateStore()
            val client = GitHubWorkspaceClient(
                "token",
                http,
                conditionalReads = false,
                connectionUid = "connection",
                conversationId = "conversation",
                taskId = "review",
                stateStore = store,
                durableIdentity = "account"
            )
            val target = buildJsonObject {
                put("owner", "o")
                put("repo", "r")
            }
            client.execute("resolve_context", JsonObject(target + ("ref" to JsonPrimitive(selectedRef))))
            val snapshot = requireNotNull(client.taskSnapshot())
            val context = GitHubRepositoryContext("o", "r", selectedRef)
            val conversationScope = "account:connection:conversation"
            val savedContext = requireNotNull(store.read(conversationScope, "selected_context"))
            assertEquals(selectedSha, snapshot.commitSha)
            assertEquals(JsonPrimitive(selectedRef), savedContext["ref"])

            for (baseline in listOf("main", "v1.2.3+build7")) {
                val detail = client.execute("get_commit_detail", JsonObject(target + ("ref" to JsonPrimitive(baseline)))).jsonObject
                assertEquals(baseline, JsonPrimitive(baselineSha), detail["commit_sha"])
                assertEquals(baseline, snapshot, client.taskSnapshot())
                assertEquals(baseline, context, client.taskContext())
                assertEquals(baseline, savedContext, store.read(conversationScope, "selected_context"))
            }

            val source = client.execute(
                "read_ranges",
                JsonObject(
                    target + buildJsonObject {
                        put("path", "src/current.kt")
                        put("start_line", 1)
                        put("end_line", 1)
                    }
                )
            ).jsonObject
            assertEquals(JsonPrimitive(selectedSha), source["commit_sha"])
            assertEquals(JsonPrimitive(content), source.getValue("items").jsonArray.single().jsonObject["content"])
            assertEquals(context, client.taskContext())
            assertEquals(savedContext, store.read(conversationScope, "selected_context"))

            // Selecting a context remains different from observing a baseline commit.
            // This control proves that the fixture detects the original caller's side effect.
            client.execute("resolve_context", JsonObject(target + ("ref" to JsonPrimitive("main"))))
            assertEquals(baselineSha, client.taskSnapshot()?.commitSha)
            assertEquals(GitHubRepositoryContext("o", "r", "main"), client.taskContext())
            assertEquals(JsonPrimitive("main"), store.read(conversationScope, "selected_context")?.get("ref"))
            assertEquals(JsonPrimitive(baselineSha), client.execute("index_status", target).jsonObject["commit_sha"])
        } finally {
            http.close()
        }
    }

    @Test fun repositoryStatusReadsSelectedBranchAndFiltersWorkflowByItsCommit() = runTest {
        val sha = "a".repeat(40)
        val http = HttpClient(
            MockEngine { request ->
                when {
                    request.url.encodedPath.endsWith("/commits/topic") -> respond("""{"sha":"$sha"}""")
                    request.url.encodedPath.endsWith("/actions/runs") -> {
                        assertEquals(sha, request.url.parameters["head_sha"])
                        respond("""{"workflow_runs":[{"head_sha":"$sha","head_branch":"topic","status":"completed","conclusion":"success"}]}""")
                    }
                    request.url.encodedPath.endsWith("/pulls") -> respond("[]")
                    request.url.encodedPath == "/search/issues" -> respond("""{"total_count":0}""")
                    request.url.encodedPath == "/repos/o/r" -> respond("""{"full_name":"o/r","default_branch":"main"}""")
                    else -> error("Unexpected status request: ${request.url}")
                }
            }
        )
        try {
            val result = GitHubWorkspaceClient("", http).execute(
                "repo_status",
                buildJsonObject {
                    put("owner", "o")
                    put("repo", "r")
                    put("ref", "topic")
                }
            ).jsonObject
            assertEquals("topic", result.getValue("branch").jsonPrimitive.content)
            assertEquals(sha, result.getValue("commit_sha").jsonPrimitive.content)
            assertEquals(sha, result.getValue("repository").jsonObject.getValue("head").jsonObject.getValue("sha").jsonPrimitive.content)
        } finally {
            http.close()
        }
    }

    @Test fun identicalPayloadCannotReplayInOneTaskButSeparatelyReviewedTaskCanMutate() = runTest {
        var updated = "first"
        var writes = 0
        val http = HttpClient(
            MockEngine { request ->
                if (request.method == HttpMethod.Patch) {
                    writes++
                    respond("""{"id":1,"number":1,"updated_at":"$updated"}""")
                } else {
                    respond("""{"id":1,"number":1,"updated_at":"$updated"}""")
                }
            }
        )
        try {
            val store = GitHubRepositoryStateStore()
            val client = GitHubWorkspaceClient("token", http, conditionalReads = false, taskId = "review-one", stateStore = store)
            suspend fun update(active: GitHubWorkspaceClient) = active.execute(
                "update_issue",
                buildJsonObject {
                    put("owner", "o")
                    put("repo", "r")
                    put("issue_number", 1)
                    put("expected_updated_at", updated)
                    put("title", "same reviewed title")
                }
            )
            update(client)
            update(client)
            assertEquals(1, writes)

            // Changing only a precondition in the same task cannot turn a
            // retained successful HTTP payload into another mutation.
            updated = "second"
            update(client)
            assertEquals(1, writes)

            // A genuinely new task with a fresh remote-state precondition is
            // a separate authorization scope and may perform another write.
            val newlyReviewed = GitHubWorkspaceClient("token", http, conditionalReads = false, taskId = "review-two", stateStore = store)
            update(newlyReviewed)
            assertEquals(2, writes)
        } finally {
            http.close()
        }
    }

    @Test fun uncertainIssueMutationCannotReturnAFakeCompletedReceipt() = runTest {
        var writes = 0
        var updated = "first"
        val http = HttpClient(
            MockEngine { request ->
                if (request.method == HttpMethod.Patch) {
                    writes++
                    updated = "second"
                    throw java.io.IOException("Lost response")
                }
                respond("""{"id":1,"number":1,"updated_at":"$updated"}""")
            }
        )
        try {
            val client = GitHubWorkspaceClient("token", http, conditionalReads = false)
            val args = buildJsonObject {
                put("owner", "o")
                put("repo", "r")
                put("issue_number", 1)
                put("expected_updated_at", "first")
                put("title", "reviewed")
            }
            assertTrue(runCatching { client.execute("update_issue", args) }.isFailure)
            val recovery = runCatching { client.execute("update_issue", args) }.exceptionOrNull()
            assertTrue(recovery is GitHubExecutionBlocked)
            assertEquals(1, writes)
        } finally {
            http.close()
        }
    }

    @Test fun pullRequestClosureRejectsAChangedMetadataLeaseBeforeDispatch() = runTest {
        val sha = "b".repeat(40)
        var writes = 0
        val http = HttpClient(
            MockEngine { request ->
                if (request.method == HttpMethod.Patch) writes++
                respond("""{"id":1,"number":1,"updated_at":"changed","head":{"sha":"$sha"},"state":"open"}""")
            }
        )
        try {
            val client = GitHubWorkspaceClient("token", http, conditionalReads = false)
            val failure = runCatching {
                client.execute(
                    "update_pull_request",
                    buildJsonObject {
                        put("owner", "o")
                        put("repo", "r")
                        put("pull_number", 1)
                        put("expected_head_sha", sha)
                        put("expected_updated_at", "observed")
                        put("state", "closed")
                    }
                )
            }.exceptionOrNull()
            assertTrue(failure?.message.orEmpty().contains("Pull request metadata changed"))
            assertEquals(0, writes)
        } finally {
            http.close()
        }
    }

    @Test fun appDiscoveryUsesUserInstallationEndpointsAndPreservesPaginationAndPermissions() = runTest {
        val requests = mutableListOf<String>()
        val http = HttpClient(
            MockEngine { request ->
                requests += request.url.encodedPath
                assertEquals("Bearer user-token", request.headers["Authorization"])
                assertEquals("2", request.url.parameters["page"])
                assertEquals("30", request.url.parameters["per_page"])
                respond(
                    when (request.url.encodedPath) {
                        "/user/installations" -> """{"installations":[{"id":42,"account":{"login":"team"},"permissions":{"contents":"read"},"suspended_at":null}]}"""
                        "/user/installations/42/repositories" -> """{"repositories":[{"name":"allowed","full_name":"team/allowed","owner":{"login":"team"},"permissions":{"push":true}}]}"""
                        else -> error("Unexpected endpoint")
                    }
                )
            }
        )
        try {
            val client = GitHubWorkspaceClient("user-token", http)
            val installations = client.execute("list_installations", buildJsonObject { put("page", 2) }).jsonObject
            assertEquals("read", installations["items"]!!.jsonArray.single().jsonObject["permissions"]!!.jsonObject["contents"]!!.jsonPrimitive.content)
            val repositories = client.execute(
                "list_installation_repositories",
                buildJsonObject {
                    put("page", 2)
                    put("installation_id", "42")
                }
            ).jsonObject
            assertEquals("team/allowed", repositories["items"]!!.jsonArray.single().jsonObject["full_name"]!!.jsonPrimitive.content)
            assertEquals("false", repositories["has_more"].toString())
            assertEquals(2, requests.size)
            for (invalid in listOf("", "../other", "0", "42?x=1")) {
                assertTrue(runCatching { client.execute("list_installation_repositories", buildJsonObject { put("installation_id", invalid) }) }.isFailure)
            }
            assertEquals(2, requests.size)
        } finally {
            http.close()
        }
    }

    @Test fun reviewReplyUsesPullRequestScopedEndpoint() = runTest {
        val sha = "a".repeat(40)
        var requests = 0
        val http = HttpClient(
            MockEngine { request ->
                requests++
                val body = when (requests) {
                    1 -> {
                        assertEquals("/repos/owner/repo/pulls/7", request.url.encodedPath)
                        """{"state":"open","head":{"sha":"$sha"}}"""
                    }
                    2 -> {
                        assertEquals("/repos/owner/repo/pulls/comments/9", request.url.encodedPath)
                        """{"pull_request_url":"https://api.github.com/repos/owner/repo/pulls/7"}"""
                    }
                    3 -> {
                        assertEquals(HttpMethod.Post, request.method)
                        assertEquals("/repos/owner/repo/pulls/7/comments/9/replies", request.url.encodedPath)
                        """{"id":10}"""
                    }
                    else -> error("Unexpected request")
                }
                respond(body)
            }
        )
        try {
            GitHubWorkspaceClient("token", http).execute(
                "reply_pull_request_comment",
                buildJsonObject {
                    put("owner", "owner")
                    put("repo", "repo")
                    put("pull_number", 7)
                    put("comment_id", 9)
                    put("expected_head_sha", sha)
                    put("body", "Addressed in the current revision.")
                }
            )
            assertEquals(3, requests)
        } finally {
            http.close()
        }
    }

    @Test fun legacyWritesRequireExplicitLeaseAndRejectTheObservedDefaultBranchBeforeMutation() = runTest {
        val requests = mutableListOf<String>()
        val http = HttpClient(
            MockEngine { request ->
                requests += "${request.method.value} ${request.url.encodedPath}"
                assertEquals(HttpMethod.Get, request.method)
                assertEquals("/repos/owner/repo", request.url.encodedPath)
                respond("""{"default_branch":"trunk"}""", HttpStatusCode.OK)
            }
        )
        try {
            val tool = GitHubTool("token", http, repositoryContext = GitHubRepositoryContext("owner", "repo", "feature/read"))
            for (missing in listOf("branch", "expected_head_sha")) {
                val result = tool.execute(
                    "missing-$missing",
                    buildJsonObject {
                        put("action", "update_file")
                        put("path", "new.txt")
                        put("content", "content")
                        if (missing != "expected_head_sha") put("expected_head_sha", "a".repeat(40))
                        if (missing != "branch") put("branch", "feature/write")
                    }
                )
                assertTrue(missing, result.isError)
                assertFalse(missing, result.dispatched)
                assertTrue(missing, requests.isEmpty())
            }
            val defaultBranch = tool.execute(
                "default-branch",
                buildJsonObject {
                    put("action", "update_file")
                    put("path", "new.txt")
                    put("content", "content")
                    put("expected_head_sha", "a".repeat(40))
                    put("branch", "trunk")
                }
            )
            assertTrue(defaultBranch.isError)
            assertEquals("WORKING_BRANCH_REQUIRED", defaultBranch.errorCode)
            assertFalse(defaultBranch.dispatched)
            assertEquals(listOf("GET /repos/owner/repo"), requests)
            assertEquals(JsonPrimitive(0), defaultBranch.executionReceipt?.get("mutation_requests"))
            assertEquals("feature/read", tool.planningContext().repository?.ref)
        } finally {
            http.close()
        }
    }

    @Test fun selectedRevisionSearchUsesTreeBlobsAndReportsExactSha() = runTest {
        var requests = 0
        val sha = "b".repeat(40)
        val http = HttpClient(
            MockEngine { request ->
                requests++
                val body = when (requests) {
                    1 -> {
                        assertTrue(request.url.encodedPath.endsWith("/commits/feature%2Fread"))
                        """{"sha":"$sha","commit":{"tree":{"sha":"tree"}}}"""
                    }
                    2 -> """{"truncated":false,"tree":[{"path":"src/new.kt","type":"blob","size":24,"sha":"blob"}]}"""
                    3 -> {
                        assertTrue(request.url.encodedPath.endsWith("/git/blobs/blob"))
                        """{"encoding":"base64","content":"${Base64.getEncoder().encodeToString("fun FeatureOnly() = 1".toByteArray())}"}"""
                    }
                    else -> error("Unexpected search request")
                }
                respond(body)
            }
        )
        try {
            val result = GitHubWorkspaceClient("token", http).execute(
                "find_symbol",
                buildJsonObject {
                    put("owner", "owner")
                    put("repo", "repo")
                    put("ref", "feature/read")
                    put("query", "FeatureOnly")
                }
            ).jsonObject
            assertEquals(sha, result["commit_sha"]!!.jsonPrimitive.content)
            assertEquals("src/new.kt", result["items"]!!.jsonArray.single().jsonObject["path"]!!.jsonPrimitive.content)
            assertEquals("false", result["truncated"].toString())
        } finally {
            http.close()
        }
    }

    private val head = "a".repeat(40)

    private fun changeSet(branch: String = "feature/code"): JsonObject = buildJsonObject {
        put("owner", "owner")
        put("repo", "repo")
        put("branch", branch)
        put("expected_head_sha", head)
        put("message", "Update script and README together")
        put(
            "files",
            buildJsonArray {
                add(
                    buildJsonObject {
                        put("path", "run.sh")
                        put("expected_blob_sha", "script-blob")
                        put("content", "#!/bin/sh\necho updated")
                    }
                )
                add(
                    buildJsonObject {
                        put("path", "README.md")
                        put("content", "Updated docs")
                    }
                )
            }
        )
    }

    @Test
    fun `multi file commit preserves base tree executable mode parent and non force update`() = runTest {
        var step = 0
        val http = HttpClient(
            MockEngine { request ->
                val body = (request.body as? TextContent)?.text?.let { Json.parseToJsonElement(it).jsonObject }
                val response = when (step++) {
                    0 -> {
                        assertEquals(HttpMethod.Get, request.method)
                        """{"default_branch":"main"}"""
                    }
                    1 -> """{"object":{"sha":"$head"}}"""
                    2 -> """{"tree":{"sha":"base-tree"}}"""
                    3 -> """{"truncated":false,"tree":[{"path":"run.sh","type":"blob","mode":"100755","sha":"script-blob"}]}"""
                    4 -> {
                        assertEquals(HttpMethod.Post, request.method)
                        assertEquals("base-tree", body!!["base_tree"]!!.jsonPrimitive.content)
                        val entries = body["tree"]!!.jsonArray
                        assertEquals(2, entries.size)
                        assertEquals("100755", entries[0].jsonObject["mode"]!!.jsonPrimitive.content)
                        assertEquals("100644", entries[1].jsonObject["mode"]!!.jsonPrimitive.content)
                        """{"sha":"new-tree"}"""
                    }
                    5 -> {
                        assertEquals(head, body!!["parents"]!!.jsonArray[0].jsonPrimitive.content)
                        assertEquals("new-tree", body["tree"]!!.jsonPrimitive.content)
                        """{"sha":"new-commit"}"""
                    }
                    6 -> {
                        assertEquals(HttpMethod.Patch, request.method)
                        assertEquals("false", body!!["force"].toString())
                        assertEquals("new-commit", body["sha"]!!.jsonPrimitive.content)
                        "{}"
                    }
                    else -> error("Unexpected API call")
                }
                respond(response)
            }
        )
        try {
            val result = GitHubWorkspaceClient("token", http).execute("commit_files", changeSet()).jsonObject
            assertEquals("new-commit", result["sha"]!!.jsonPrimitive.content)
            assertEquals(7, step)
        } finally {
            http.close()
        }
    }

    @Test
    fun deletionIsAtomicWithCreationAndRequiresTheCurrentBlob() = runTest {
        for (expectedBlob in listOf("script-blob", "stale", null)) {
            var step = 0
            val http = HttpClient(
                MockEngine { request ->
                    val body = (request.body as? TextContent)?.text?.let { Json.parseToJsonElement(it).jsonObject }
                    val response = when (step++) {
                        0 -> """{"default_branch":"main"}"""
                        1 -> """{"object":{"sha":"$head"}}"""
                        2 -> """{"tree":{"sha":"base-tree"}}"""
                        3 -> """{"truncated":false,"tree":[{"path":"run.sh","type":"blob","mode":"100755","sha":"script-blob"}]}"""
                        4 -> {
                            assertEquals("script-blob", expectedBlob)
                            assertEquals(HttpMethod.Post, request.method)
                            val entries = body!!["tree"]!!.jsonArray
                            assertEquals(2, entries.size)
                            assertEquals(kotlinx.serialization.json.JsonNull, entries[0].jsonObject["sha"])
                            assertFalse(entries[0].jsonObject.containsKey("content"))
                            assertEquals("100755", entries[0].jsonObject["mode"]!!.jsonPrimitive.content)
                            assertEquals("Updated docs", entries[1].jsonObject["content"]!!.jsonPrimitive.content)
                            """{"sha":"new-tree"}"""
                        }
                        5 -> """{"sha":"new-commit"}"""
                        6 -> {
                            assertEquals(HttpMethod.Patch, request.method)
                            assertEquals("false", body!!["force"].toString())
                            "{}"
                        }
                        else -> error("Unexpected mutation")
                    }
                    respond(response)
                }
            )
            try {
                val args = JsonObject(
                    changeSet() + (
                        "files" to buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("path", "run.sh")
                                    put("delete", true)
                                    if (expectedBlob != null) put("expected_blob_sha", expectedBlob)
                                }
                            )
                            add(
                                buildJsonObject {
                                    put("path", "README.md")
                                    put("content", "Updated docs")
                                }
                            )
                        }
                        )
                )
                val result = runCatching { GitHubWorkspaceClient("token", http).execute("commit_files", args) }
                assertEquals(expectedBlob == "script-blob", result.isSuccess)
                assertEquals(if (expectedBlob == "script-blob") 7 else 4, step)
            } finally {
                http.close()
            }
        }
    }

    @Test
    fun `overwriting existing files without blob preconditions is rejected before creating git objects`() = runTest {
        var requests = 0
        val http =
            HttpClient(
                MockEngine { request ->
                    requests++
                    assertEquals(HttpMethod.Get, request.method)
                    respond(
                        when (requests) {
                            1 -> """{"default_branch":"main"}"""
                            2 -> """{"object":{"sha":"$head"}}"""
                            3 -> """{"tree":{"sha":"base-tree"}}"""
                            4 -> """{"truncated":false,"tree":[{"path":"README.md","type":"blob","mode":"100644","sha":"readme-blob"}]}"""
                            else -> error("Mutation reached GitHub without expected_blob_sha")
                        }
                    )
                }
            )
        try {
            val change = buildJsonObject {
                put("owner", "owner")
                put("repo", "repo")
                put("branch", "feature/code")
                put("expected_head_sha", head)
                put("message", "Replace README")
                put(
                    "files",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("path", "README.md")
                                put("content", "New contents")
                            }
                        )
                    }
                )
            }
            val error = runCatching { GitHubWorkspaceClient("token", http).execute("commit_files", change) }.exceptionOrNull()
            assertTrue(error?.message?.contains("expected_blob_sha") == true)
            assertEquals(4, requests)
        } finally {
            http.close()
        }
    }

    @Test
    fun `stale blob SHA prevents overwrite before creating git objects`() = runTest {
        var requests = 0
        val http =
            HttpClient(
                MockEngine { request ->
                    requests++
                    assertEquals(HttpMethod.Get, request.method)
                    respond(
                        when (requests) {
                            1 -> """{"default_branch":"main"}"""
                            2 -> """{"object":{"sha":"$head"}}"""
                            3 -> """{"tree":{"sha":"base-tree"}}"""
                            4 -> """{"truncated":false,"tree":[{"path":"README.md","type":"blob","mode":"100644","sha":"current-blob"}]}"""
                            else -> error("Stale blob attempted a mutation")
                        }
                    )
                }
            )
        try {
            val change = buildJsonObject {
                put("owner", "owner")
                put("repo", "repo")
                put("branch", "feature/code")
                put("expected_head_sha", head)
                put("message", "Update README")
                put(
                    "files",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("path", "README.md")
                                put("expected_blob_sha", "old-blob")
                                put("content", "Updated")
                            }
                        )
                    }
                )
            }
            val error = runCatching { GitHubWorkspaceClient("token", http).execute("commit_files", change) }.exceptionOrNull()
            assertTrue(error?.message?.contains("Original blob changed") == true)
            assertEquals(4, requests)
        } finally {
            http.close()
        }
    }

    @Test
    fun `stale branch rejects changes before creating git objects`() = runTest {
        var requests = 0
        val http = HttpClient(
            MockEngine { request ->
                assertEquals(HttpMethod.Get, request.method)
                respond(if (requests++ == 0) """{"default_branch":"main"}""" else """{"object":{"sha":"${"b".repeat(40)}"}}""")
            }
        )
        try {
            val error = runCatching { GitHubWorkspaceClient("token", http).execute("commit_files", changeSet()) }.exceptionOrNull()
            assertTrue(error?.message?.contains("Branch changed") == true)
            assertEquals(2, requests)
        } finally {
            http.close()
        }
    }

    @Test
    fun `default branch writes and unauthenticated writes are refused`() = runTest {
        val http = HttpClient(
            MockEngine { request ->
                assertEquals(HttpMethod.Get, request.method)
                respond("""{"default_branch":"main"}""")
            }
        )
        try {
            assertTrue(runCatching { GitHubWorkspaceClient("token", http).execute("commit_files", changeSet("main")) }.isFailure)
            assertTrue(runCatching { GitHubWorkspaceClient("", http).execute("commit_files", changeSet()) }.isFailure)
        } finally {
            http.close()
        }
    }

    @Test
    fun `line reads use selected context and keep remaining lines discoverable`() = runTest {
        val content = Base64.getEncoder().encodeToString("one\ntwo\nthree\nfour".toByteArray())
        val http = HttpClient(
            MockEngine { request ->
                assertEquals("feature/read", request.url.parameters["ref"])
                assertTrue(request.url.encodedPath.endsWith("/contents/src/file%23.kt"))
                respond("""{"type":"file","path":"src/file#.kt","encoding":"base64","sha":"blob","content":"$content"}""")
            }
        )
        try {
            val tool = GitHubTool("token", http, repositoryContext = GitHubRepositoryContext("owner", "repo", "feature/read"))
            val result = tool.execute(
                "read",
                buildJsonObject {
                    put("action", "read_code")
                    put("path", "src/file#.kt")
                    put("start_line", 2)
                    put("end_line", 3)
                }
            )
            assertFalse(result.isError)
            val json = Json.parseToJsonElement((result.content as ToolResultContent.Text).text).jsonObject
            assertEquals("two\nthree", json["content"]!!.jsonPrimitive.content)
            assertEquals("true", json["has_more"].toString())
            assertEquals("4", json["total_lines"].toString())
        } finally {
            http.close()
        }
    }

    @Test
    fun `invalid paths cannot reach GitHub`() = runTest {
        val http = HttpClient(MockEngine { error("Invalid path reached network") })
        try {
            listOf("../secret", "src/../secret", "/absolute", "src//file", "src\\file").forEach { path ->
                assertTrue(
                    runCatching {
                        GitHubWorkspaceClient("token", http).execute(
                            "read_code",
                            buildJsonObject {
                                put("owner", "owner")
                                put("repo", "repo")
                                put("path", path)
                            }
                        )
                    }.isFailure
                )
            }
        } finally {
            http.close()
        }
    }

    @Test
    fun `permission failures return actionable errors without leaking response bodies`() = runTest {
        val http = HttpClient(MockEngine { respond("sensitive response details", HttpStatusCode.Forbidden) })
        try {
            val error = runCatching { GitHubWorkspaceClient("token", http).execute("get_account", buildJsonObject {}) }.exceptionOrNull()
            assertTrue(error?.message?.contains("GitHub HTTP 403") == true)
            assertTrue(error?.message?.contains("HTTP 403 alone", ignoreCase = true) == true)
            assertFalse(error?.message?.contains("sensitive") == true)
        } finally {
            http.close()
        }
    }

    @Test
    fun `directory paging returns complete entries and continuation without oversized payloads`() = runTest {
        val response = buildJsonArray {
            repeat(65) { index ->
                add(
                    buildJsonObject {
                        put("name", "file$index")
                        put("path", "file$index")
                        put("type", "file")
                    }
                )
            }
        }.toString()
        val http = HttpClient(MockEngine { respond(response) })
        try {
            val client = GitHubWorkspaceClient("token", http)
            val result = client.execute(
                "browse_files",
                buildJsonObject {
                    put("owner", "owner")
                    put("repo", "repo")
                    put("page", 2)
                }
            ).jsonObject
            assertEquals(30, result["entries"]!!.jsonArray.size)
            assertEquals("file30", result["entries"]!!.jsonArray[0].jsonObject["path"]!!.jsonPrimitive.content)
            assertEquals("true", result["has_more"].toString())
            val last = client.execute(
                "browse_files",
                buildJsonObject {
                    put("owner", "owner")
                    put("repo", "repo")
                    put("page", 3)
                }
            ).jsonObject
            assertEquals(5, last["entries"]!!.jsonArray.size)
            assertEquals("false", last["has_more"].toString())
        } finally {
            http.close()
        }
    }

    @Test
    fun actionsPermissionDeniedExplainsRequiredPermissionWithoutClaimingRateLimit() = runTest {
        val http = HttpClient(
            MockEngine {
                respond(
                    """{"message":"Resource not accessible by integration: Actions workflow permission required"}""",
                    HttpStatusCode.Forbidden
                )
            }
        )
        try {
            val failure = runCatching {
                GitHubWorkspaceClient("token", http).execute(
                    "get_repository",
                    buildJsonObject {
                        put("owner", "owner")
                        put("repo", "repo")
                    }
                )
            }.exceptionOrNull()
            assertTrue(failure is GitHubRequestRejected)
            assertEquals(403, (failure as GitHubRequestRejected).status)
            assertTrue(failure.message.orEmpty().contains("GITHUB_ENDPOINT_PERMISSION_REQUIRED"))
            assertTrue(failure.message.orEmpty().contains("Actions read permission", ignoreCase = true))
            assertFalse(failure.message.orEmpty().contains("write permission", ignoreCase = true))
            assertFalse(failure.message.orEmpty().contains("rate limit", ignoreCase = true))
        } finally {
            http.close()
        }
    }

    @Test
    fun ssoDeniedRequestExplainsOrganizationAuthorization() = runTest {
        val http = HttpClient(
            MockEngine {
                respond(
                    """{"message":"Resource protected by organization SAML enforcement"}""",
                    HttpStatusCode.Forbidden
                )
            }
        )
        try {
            val failure = runCatching {
                GitHubWorkspaceClient("token", http).execute(
                    "get_repository",
                    buildJsonObject {
                        put("owner", "owner")
                        put("repo", "repo")
                    }
                )
            }.exceptionOrNull()
            assertTrue(failure != null)
            assertTrue(failure!!.message.orEmpty().contains("SSO authorization", ignoreCase = true))
        } finally {
            http.close()
        }
    }

    @Test
    fun rejectedGitHubCredentialsStopFurtherRequestsWithinTheClient() = runTest {
        var requests = 0
        val http = HttpClient(
            MockEngine {
                requests++
                respond("""{"message":"Bad credentials"}""", HttpStatusCode.Unauthorized)
            }
        )
        try {
            val client = GitHubWorkspaceClient("invalid-token", http)
            val args = buildJsonObject {
                put("owner", "owner")
                put("repo", "repo")
            }
            val first = runCatching { client.execute("get_repository", args) }
            assertTrue(first.isFailure)
            val second = runCatching { client.execute("get_repository", args) }
            assertTrue(second.isFailure)
            assertTrue(second.exceptionOrNull()?.message.orEmpty().contains("Reconnect"))
            assertEquals(1, requests)
        } finally {
            http.close()
        }
    }

    @Test
    fun rejectedCredentialStateIsSharedAcrossClientsAndReplacementCredentialCanRecover() = runTest {
        var requests = 0
        val rejected = java.util.concurrent.atomic.AtomicBoolean()
        val http = HttpClient(
            MockEngine {
                requests++
                if (requests == 1) {
                    respond("""{"message":"Bad credentials"}""", HttpStatusCode.Unauthorized)
                } else {
                    respond("""{"name":"repo"}""", HttpStatusCode.OK)
                }
            }
        )
        try {
            val args = buildJsonObject {
                put("owner", "owner")
                put("repo", "repo")
            }
            val first = GitHubWorkspaceClient("expired", http, authenticationRejected = rejected)
            val sibling = GitHubWorkspaceClient("expired", http, authenticationRejected = rejected)
            assertTrue(runCatching { first.execute("get_repository", args) }.isFailure)
            assertTrue(runCatching { sibling.execute("get_repository", args) }.exceptionOrNull()!!.message.orEmpty().contains("Reconnect"))
            assertEquals(1, requests)
            GitHubWorkspaceClient("replacement", http).execute("get_repository", args)
            assertEquals(2, requests)
        } finally {
            http.close()
        }
    }

    @Test fun malformedFilesPreserveMetadataObservationAndOriginalError() = runTest {
        val base = "a".repeat(40)
        val head = "b".repeat(40)
        val http = HttpClient(
            MockEngine { request ->
                when (request.url.encodedPath) {
                    "/repos/o/r/pulls/7" -> respond("""{"number":7,"state":"open","changed_files":1,"head":{"sha":"$head"},"base":{"sha":"$base"}}""")
                    "/repos/o/r/pulls/7/files" -> respond("""{"message":"not a file list"}""")
                    else -> error("Unexpected read path")
                }
            }
        )
        try {
            val client = GitHubWorkspaceClient("token", http, conditionalReads = false)
            val arguments = buildJsonObject {
                put("owner", "o")
                put("repo", "r")
                put("pull_number", 7)
                put("include_checks", false)
                put("verify_live", true)
            }
            val failure = requireNotNull(runCatching { client.execute("pr_context", arguments) }.exceptionOrNull())
            assertTrue(failure is GitHubApiContractFailure)
            assertEquals(JsonPrimitive("CONSUMED_RESPONSE_ENVELOPE"), (failure as GitHubApiContractFailure).evidence["scope"])
            val evidence = failure.suppressedExceptions.filterIsInstance<GitHubPrReadStage>().single().observation
            assertEquals(JsonPrimitive("DECODE"), evidence["pr_failure_phase"])
            assertEquals(kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("METADATA"))), evidence["pr_completed_stages"])
            assertEquals(JsonPrimitive("FILES"), evidence["pr_read_stage"])
            assertEquals(JsonPrimitive(base), evidence["observed_pr_base_sha"])
            assertEquals(JsonPrimitive(head), evidence["observed_pr_head_sha"])
        } finally {
            http.close()
        }
    }

    @Test fun ordinaryUnpinnedPrContextRetriesOneHeadRaceWithoutMutation() = runTest {
        val first = "a".repeat(40)
        val second = "b".repeat(40)
        val base = "c".repeat(40)
        var prReads = 0
        var fileReads = 0
        val http = HttpClient(
            MockEngine { request ->
                assertEquals(HttpMethod.Get, request.method)
                when (request.url.encodedPath) {
                    "/repos/o/r/pulls/7" -> {
                        prReads++
                        val observed = if (prReads == 1) first else second
                        respond("""{"number":7,"title":"PR","state":"open","changed_files":1,"head":{"sha":"$observed"},"base":{"sha":"$base"}}""")
                    }
                    "/repos/o/r/pulls/7/files" -> {
                        fileReads++
                        respond("""[{"filename":"src/file.kt","status":"modified"}]""")
                    }
                    else -> error("Unexpected read path")
                }
            }
        )
        try {
            val client = GitHubWorkspaceClient("token", http, conditionalReads = false)
            val result = client.execute(
                "pr_context",
                buildJsonObject {
                    put("owner", "o")
                    put("repo", "r")
                    put("pull_number", 7)
                    put("include_checks", false)
                }
            ).jsonObject
            assertEquals(JsonPrimitive(second), result["expected_head"])
            assertEquals(JsonPrimitive("HEAD_CHANGED_DURING_FILES"), result["pr_context_refresh_reason"])
            assertEquals(4, prReads)
            assertEquals(2, fileReads)
        } finally {
            http.close()
        }
    }

    @Test fun explicitlyPinnedPrContextRejectsHeadRaceWithoutMovingRevision() = runTest {
        val first = "a".repeat(40)
        val second = "b".repeat(40)
        var prReads = 0
        val http = HttpClient(
            MockEngine { request ->
                assertEquals(HttpMethod.Get, request.method)
                when (request.url.encodedPath) {
                    "/repos/o/r/pulls/7" -> {
                        prReads++
                        val observed = if (prReads == 1) first else second
                        respond("""{"number":7,"state":"open","changed_files":1,"head":{"sha":"$observed"},"base":{"sha":"${"c".repeat(40)}"}}""")
                    }
                    "/repos/o/r/pulls/7/files" -> respond("""[{"filename":"src/file.kt","status":"modified"}]""")
                    else -> error("Unexpected read path")
                }
            }
        )
        try {
            val client = GitHubWorkspaceClient("token", http, conditionalReads = false)
            val failure = runCatching {
                client.execute(
                    "pr_context",
                    buildJsonObject {
                        put("owner", "o")
                        put("repo", "r")
                        put("pull_number", 7)
                        put("expected_head_sha", first)
                        put("verify_live", true)
                        put("include_checks", false)
                    }
                )
            }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
            assertEquals(2, prReads)
        } finally {
            http.close()
        }
    }

    @Test fun checksCollectedForAnOldPrHeadAreDiscardedOnRefresh() = runTest {
        val old = "a".repeat(40)
        val fresh = "b".repeat(40)
        val base = "c".repeat(40)
        var metadataReads = 0
        val checked = mutableListOf<String>()
        val http = HttpClient(
            MockEngine { request ->
                when (val path = request.url.encodedPath) {
                    "/repos/o/r/pulls/7" -> {
                        metadataReads++
                        val head = if (metadataReads == 1) old else fresh
                        respond("""{"number":7,"state":"open","head":{"sha":"$head"},"base":{"sha":"$base"}}""")
                    }
                    "/repos/o/r/commits/$old/check-runs", "/repos/o/r/commits/$fresh/check-runs" -> {
                        checked += path
                        respond("""{"total_count":0,"check_runs":[]}""")
                    }
                    else -> error("Unexpected endpoint")
                }
            }
        )
        try {
            val result = GitHubWorkspaceClient("token", http, conditionalReads = false).execute(
                "pr_context",
                buildJsonObject {
                    put("owner", "o")
                    put("repo", "r")
                    put("pull_number", 7)
                    put("include_files", false)
                    put("include_checks", true)
                }
            ).jsonObject
            assertEquals(JsonPrimitive(fresh), result["head_sha"])
            assertEquals(JsonPrimitive("HEAD_CHANGED_DURING_COLLECTION"), result["pr_context_refresh_reason"])
            assertEquals(JsonPrimitive(fresh), result.getValue("checks").jsonObject.getValue("inventory").jsonObject["head_sha"])
            assertEquals(2, checked.size)
        } finally {
            http.close()
        }
    }
}
