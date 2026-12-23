package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubTool
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCiGroundingTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject
    private fun data(result: AgentToolResult): JsonObject = when (val value = result.content) {
        is ToolResultContent.Json -> value.value.jsonObject
        is ToolResultContent.Text -> json(value.text)
        else -> error("No source")
    }

    @Test fun missingLogIsRecordedAsSentReadWithHttpStatus() = runTest {
        val http = HttpClient(MockEngine { respond("missing", HttpStatusCode.NotFound) })
        val accounting = GitHubDispatchAccounting()
        try {
            withContext(accounting) {
                val failure = runCatching {
                    GitHubCiLogReader(http, "token", GitHubRequestScheduler(), GitHubResponseCache())
                        .read("/repos/a/r/actions/jobs/9/logs", false)
                }.exceptionOrNull()
                assertTrue(failure?.message.orEmpty().contains("404"))
            }
            val result = accounting.finish(AgentToolResult("logs", ToolResultContent.Text("missing"), true, dispatched = false), mutation = false)
            assertTrue(result.dispatched)
            assertEquals("READ_FAILED", result.executionReceipt?.get("phase")?.jsonPrimitive?.content)
            assertEquals("1", result.executionReceipt?.get("read_requests")?.jsonPrimitive?.content)
            assertEquals("404", result.executionReceipt?.get("http_status")?.jsonPrimitive?.content)
        } finally {
            http.close()
        }
    }

    @Test fun runStatusRejectsUnrelatedWorkflowAndRevision() = runTest {
        val sha = "a".repeat(40)
        val http = HttpClient(
            MockEngine {
                respond("""{"id":42,"workflow_id":10,"path":".github/workflows/build.yml","head_sha":"$sha","status":"completed","conclusion":"success"}""")
            }
        )
        try {
            val tool = GitHubTool("token", http)
            for ((workflow, revision, rejected) in listOf(Triple("10", sha, false), Triple("11", sha, true), Triple("build.yml", "b".repeat(40), true))) {
                val result = tool.execute("$workflow-$revision", json("""{"action":"get_workflow_run","owner":"o","repo":"r","run_id":42,"workflow_id":"$workflow","commit_sha":"$revision"}"""))
                assertEquals(rejected, result.isError)
                if (rejected) assertTrue(result.content.toString().contains("MISMATCH"))
            }
        } finally {
            http.close()
        }
    }

    @Test fun definiteHttpRejectionAndEarlierAcceptedWritesKeepTheirEvidence() = runTest {
        val http = HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("/git/ref/heads/topic")) {
                    return@MockEngine respond("{}", HttpStatusCode.NotFound)
                } else if (request.method.value == "POST") {
                    respond("""{"message":"Forbidden"}""", HttpStatusCode.Forbidden)
                } else {
                    respond("""{"object":{"sha":"${"a".repeat(40)}"},"permissions":{"push":true}}""")
                }
            }
        )
        try {
            val result = GitHubTool("token", http).execute("rejected", json("""{"action":"create_branch","owner":"o","repo":"r","branch":"topic"}"""))
            assertTrue(result.dispatched)
            assertEquals("REJECTED", result.executionReceipt!!.getValue("phase").jsonPrimitive.content)
            assertEquals("403", result.executionReceipt!!.getValue("http_status").jsonPrimitive.content)
            assertEquals("false", result.executionReceipt!!.getValue("requires_reconciliation").jsonPrimitive.content)
        } finally {
            http.close()
        }
        val accounting = GitHubDispatchAccounting()
        kotlinx.coroutines.withContext(accounting) {
            GitHubDispatchAccounting.started(true)
            GitHubDispatchAccounting.responded(true, 201)
        }
        val partial = accounting.finish(AgentToolResult("partial", ToolResultContent.Text("Later preflight failed"), true, errorCode = "INVALID_ARGUMENTS"), true)
        assertTrue(partial.dispatched)
        assertEquals("PARTIAL_ACCEPTED", partial.executionReceipt!!.getValue("phase").jsonPrimitive.content)
        assertEquals("true", partial.executionReceipt!!.getValue("requires_reconciliation").jsonPrimitive.content)
    }

    @Test fun unsentValidationAndLostMutationResponseHaveDifferentRecoveryReceipts() = runTest {
        for (lost in listOf(false, true)) {
            var writes = 0
            val http = HttpClient(
                MockEngine { request ->
                    if (request.url.encodedPath.endsWith("/git/ref/heads/topic")) {
                        return@MockEngine respond("{}", HttpStatusCode.NotFound)
                    } else if (request.method.value == "POST") {
                        writes++
                        throw java.io.IOException("Connection closed before the response")
                    }
                    respond("""{"object":{"sha":"${"a".repeat(40)}"}}""")
                }
            )
            try {
                val result = GitHubTool("token", http).execute("call", json("""{"action":"create_branch","owner":"o","repo":"r","branch":"topic","expected_head_sha":"${(if (lost) "a" else "b").repeat(40)}"}"""))
                assertTrue(result.isError)
                assertEquals(lost, result.dispatched)
                assertEquals(if (lost) 1 else 0, writes)
                assertEquals(if (lost) "OUTCOME_UNKNOWN" else "PREFLIGHT_REJECTED", result.executionReceipt!!.getValue("phase").jsonPrimitive.content)
                assertEquals(lost.toString(), result.executionReceipt!!.getValue("requires_reconciliation").jsonPrimitive.content)
            } finally {
                http.close()
            }
        }
    }

    @Test fun oversizedReadIsAnAnsweredResponseWhileAnOversizedWriteStaysUnresolved() = runTest {
        val oversized = "x".repeat(4 * 1024 * 1024 + 1)
        val http = HttpClient(
            MockEngine { request ->
                when {
                    request.method.value == "POST" -> respond(oversized, HttpStatusCode.Created)
                    request.url.encodedPath.endsWith("/git/ref/heads/topic") -> respond("{}", HttpStatusCode.NotFound)
                    request.url.encodedPath.endsWith("/branches/large") -> respond(oversized)
                    else -> respond("""{"object":{"sha":"${"a".repeat(40)}"}}""")
                }
            }
        )
        try {
            val accounting = GitHubDispatchAccounting(record = {})
            val failure = withContext(accounting) {
                runCatching {
                    GitHubWorkspaceClient("token", http, persistentState = false).execute("branch_context", json("""{"owner":"o","repo":"r","branch":"large"}"""))
                }.exceptionOrNull()
            }
            assertTrue(failure.toString(), generateSequence(failure) { it.cause }.any { it is GitHubResponseTooLarge })
            val read = accounting.finish(AgentToolResult("read", ToolResultContent.Text("too large"), true), mutation = false).executionReceipt!!
            assertEquals("1", read.getValue("read_requests").jsonPrimitive.content)
            assertEquals("200", read.getValue("http_status").jsonPrimitive.content)
            assertEquals("0", read["unobserved_read_requests"]?.jsonPrimitive?.content ?: "0")
            assertEquals("false", read.getValue("requires_reconciliation").jsonPrimitive.content)

            val write = GitHubTool("token", http).execute("call", json("""{"action":"create_branch","owner":"o","repo":"r","branch":"topic","expected_head_sha":"${"a".repeat(40)}"}"""))
            assertTrue(write.isError)
            assertEquals("OUTCOME_UNKNOWN", write.executionReceipt!!.getValue("phase").jsonPrimitive.content)
            assertEquals("true", write.executionReceipt!!.getValue("requires_reconciliation").jsonPrimitive.content)
        } finally {
            http.close()
        }
    }

    @Test fun workflowTriggerAndInputsAreCheckedBeforePostAndUnchangedFailureSurvivesRestart() = runTest {
        val state = GitHubRepositoryStateStore()
        var reads = 0
        var writes = 0
        val definition = "on:\n  push:\n  workflow_dispatch:\n    inputs:\n      target:\n        type: string\n"
        val encoded = java.util.Base64.getEncoder().encodeToString(definition.toByteArray())
        val http = HttpClient(
            MockEngine { request ->
                if (request.method.value == "POST") {
                    writes++
                    respond("", HttpStatusCode.NoContent)
                } else {
                    reads++
                    when {
                        "/commits/" in request.url.encodedPath -> respond("""{"sha":"${"a".repeat(40)}"}""")
                        "/actions/workflows/" in request.url.encodedPath -> respond("""{"id":10,"state":"active","path":".github/workflows/build.yml"}""")
                        "/contents/" in request.url.encodedPath -> respond("""{"encoding":"base64","size":${definition.length},"content":"$encoded"}""")
                        else -> respond("""{"default_branch":"main"}""")
                    }
                }
            }
        )
        val bad = json("""{"action":"dispatch_workflow","owner":"o","repo":"r","workflow_id":"build.yml","ref":"topic","expected_head_sha":"${"a".repeat(40)}","inputs":{"ref":"topic"}}""")
        try {
            val first = GitHubTool("token", http, stateStore = state).execute("first", bad)
            assertEquals("WORKFLOW_INPUTS_INVALID", first.errorCode)
            assertFalse(first.dispatched)
            assertEquals(0, writes)
            val observed = reads
            val second = GitHubTool("token", http, stateStore = state).execute("different-call-id", bad)
            assertEquals("GITHUB_OPERATION_BLOCKED", second.errorCode)
            assertEquals(observed, reads)
            val alias = JsonObject(bad + ("workflow_id" to kotlinx.serialization.json.JsonPrimitive(".github/workflows/build.yml")))
            assertEquals("GITHUB_OPERATION_BLOCKED", GitHubTool("token", http, stateStore = state).execute("alias", alias).errorCode)
            assertEquals(observed, reads)
            val fixed = JsonObject(bad + ("inputs" to json("""{"target":"topic"}""")))
            val accepted = GitHubTool("token", http, stateStore = state).execute("fixed", fixed)
            assertFalse(accepted.isError)
            assertEquals(1, writes)
            assertEquals("ACCEPTED", accepted.executionReceipt!!.getValue("phase").jsonPrimitive.content)
        } finally {
            http.close()
        }
    }

    @Test fun freshWorkflowInventoryCanResolveAResourceBlockWithoutBroadeningPermissions() = runTest {
        val store = GitHubRepositoryStateStore()
        var visible = false
        var reads = 0
        var writes = 0
        val definition = "on: [workflow_dispatch]"
        val encoded = java.util.Base64.getEncoder().encodeToString(definition.toByteArray())
        val http = HttpClient(
            MockEngine { request ->
                if (request.method.value == "POST") {
                    writes++
                    respond("", HttpStatusCode.NoContent)
                } else {
                    reads++
                    when {
                        request.url.encodedPath.endsWith("/actions/workflows") -> respond("""{"total_count":1,"workflows":[{"id":10,"state":"active","path":".github/workflows/build.yml"}]}""")
                        "/commits/" in request.url.encodedPath -> respond("""{"sha":"${"a".repeat(40)}"}""")
                        "/actions/workflows/" in request.url.encodedPath -> if (visible) respond("""{"id":10,"state":"active","path":".github/workflows/build.yml"}""") else respond("""{"message":"Not Found"}""", HttpStatusCode.NotFound)
                        "/contents/" in request.url.encodedPath -> respond("""{"encoding":"base64","size":${definition.length},"content":"$encoded"}""")
                        else -> respond("""{"default_branch":"main","permissions":{"push":true}}""")
                    }
                }
            }
        )
        val input = json("""{"action":"dispatch_workflow","owner":"o","repo":"r","workflow_id":"build.yml","ref":"topic","expected_head_sha":"${"a".repeat(40)}"}""")
        try {
            val tool = GitHubTool("same-token", http, stateStore = store)
            assertEquals("GITHUB_NOT_FOUND_OR_INACCESSIBLE", tool.execute("hidden", input).errorCode)
            val observed = reads
            assertEquals("GITHUB_OPERATION_BLOCKED", tool.execute("same", input).errorCode)
            assertEquals(observed, reads)
            assertEquals(0, writes)
            visible = true
            assertFalse(tool.execute("inspect", json("""{"action":"list_workflows","owner":"o","repo":"r"}""")).isError)
            assertFalse(tool.execute("corrected-state", input).isError)
            assertEquals(1, writes)
        } finally {
            http.close()
        }
    }

    @Test fun invalidRunNeverRequestsJobsAndOffersRunDiscovery() = runTest {
        val paths = mutableListOf<String>()
        val http = HttpClient(
            MockEngine { request ->
                paths += request.url.encodedPath
                respond("""{"message":"Not Found"}""", HttpStatusCode.NotFound)
            }
        )
        try {
            val result = GitHubTool("token", http).execute("read", json("""{"action":"list_workflow_jobs","owner":"o","repo":"r","run_id":1}"""))
            assertTrue(result.isError)
            assertEquals(listOf("/repos/o/r/actions/runs/1"), paths)
            assertEquals("runs", data(result).getValue("recovery_call").jsonObject.getValue("arguments").jsonObject.getValue("action").jsonPrimitive.content)
        } finally {
            http.close()
        }
    }

    @Test fun jobsFailureRetainsActualRunAndExplicitErrorInsteadOfReportingSuccess() = runTest {
        val http = HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("/jobs")) {
                    respond("""{"message":"Unavailable"}""", HttpStatusCode.NotFound)
                } else {
                    respond("""{"id":41,"head_sha":"${"a".repeat(40)}","status":"completed","conclusion":"failure"}""")
                }
            }
        )
        try {
            val result = GitHubTool("token", http).execute("read", json("""{"action":"list_workflow_jobs","owner":"o","repo":"r","run_id":41}"""))
            assertTrue(result.isError)
            assertEquals("failure", data(result).getValue("run").jsonObject.getValue("conclusion").jsonPrimitive.content)
            assertEquals("run", data(result).getValue("recovery_call").jsonObject.getValue("arguments").jsonObject.getValue("action").jsonPrimitive.content)
        } finally {
            http.close()
        }
    }

    @Test fun movedRefAndMismatchedRunStopBeforeDispatchOrJobRequest() = runTest {
        for (action in listOf("dispatch_workflow", "list_workflow_jobs", "get_workflow_run")) {
            val paths = mutableListOf<String>()
            val http = HttpClient(
                MockEngine { request ->
                    paths += "${request.method.value} ${request.url.encodedPath}"
                    respond("""{"id":41,"sha":"${"b".repeat(40)}","head_sha":"${"b".repeat(40)}"}""")
                }
            )
            try {
                val result = GitHubTool("token", http).execute("read", json("""{"action":"$action","owner":"o","repo":"r","run_id":41,"workflow_id":"build.yml","ref":"main","expected_head_sha":"${"a".repeat(40)}"}"""))
                assertTrue(result.isError)
                assertFalse(paths.any { it.startsWith("POST") || it.endsWith("/jobs") })
            } finally {
                http.close()
            }
        }
    }

    @Test fun activeJobIsPendingWithoutAttemptingALogDownload() = runTest {
        var requests = 0
        val http = HttpClient(
            MockEngine { request ->
                requests++
                assertTrue(request.url.encodedPath.endsWith("/actions/jobs/125885674437"))
                respond("""{"id":125885674437,"run_id":41626680355,"head_branch":"release/fixture","status":"in_progress"}""")
            }
        )
        try {
            val result = GitHubTool("token", http).execute("logs", json("""{"action":"get_job_logs","owner":"o","repo":"r","job_id":125885674437}"""))
            assertFalse(result.isError)
            assertEquals("PENDING_LOG_AVAILABILITY", data(result)["status"]?.jsonPrimitive?.content)
            assertEquals("false", data(result)["complete"]?.jsonPrimitive?.content)
            assertEquals("release/fixture", data(result)["head_branch"]?.jsonPrimitive?.content)
            assertEquals(1, requests)
        } finally {
            http.close()
        }
    }

    @Test fun expiredStorageUrlIsRefreshedOnceWithoutForwardingCredentials() = runTest {
        var origins = 0
        var storage = 0
        val http = HttpClient(
            MockEngine { request ->
                if (request.url.host == "api.github.com") {
                    origins++
                    assertEquals("Bearer token", request.headers[io.ktor.http.HttpHeaders.Authorization])
                    respond("", HttpStatusCode.Found, io.ktor.http.headersOf(io.ktor.http.HttpHeaders.Location, "https://logs.blob.core.windows.net/job?attempt=$origins"))
                } else {
                    storage++
                    assertEquals(null, request.headers[io.ktor.http.HttpHeaders.Authorization])
                    if (storage == 1) respond("expired", HttpStatusCode.Forbidden) else respond("completed log")
                }
            }
        )
        try {
            val result = GitHubCiLogReader(http, "token", GitHubRequestScheduler(), GitHubResponseCache()).read("/repos/o/r/actions/jobs/7/logs", true)
            assertEquals("completed log", result.text)
            assertEquals(2, origins)
            assertEquals(2, storage)
        } finally {
            http.close()
        }
    }
}
