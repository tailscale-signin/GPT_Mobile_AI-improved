package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationArguments
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubTool
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCiLogReuseTest {
    private val head = "a".repeat(40)
    private val source = (1..180).joinToString("\n") { "2027-01-01T00:00:00Z retained fixture output $it" }
    private fun arguments(job: Int = 17, attempt: Int = 2, start: Int = 1, live: Boolean = false) = buildJsonObject {
        put("action", "get_job_logs")
        put("owner", "fixture")
        put("repo", "project")
        put("run_id", 7)
        put("run_attempt", attempt)
        put("expected_head_sha", head)
        put("job_id", job)
        put("start_line", start)
        put("end_line", start + 79)
        if (live) put("verify_live", true)
    }
    private fun job(id: Int = 17, attempt: Int = 2) = buildJsonObject {
        put("id", id)
        put("run_id", 7)
        put("run_attempt", attempt)
        put("head_sha", head)
        put("status", "completed")
        put("conclusion", "failure")
    }
    private fun body(result: AgentToolResult) = when (val content = result.retainedContent ?: result.content) {
        is ToolResultContent.Json -> content.value.jsonObject
        is ToolResultContent.Text -> Json.parseToJsonElement(content.text).jsonObject
        else -> error("Expected CI source")
    }

    @Test fun threeOverlappingSlicesReuseOneTransportCaptureButExplicitLiveSlicesRemainLive() = runTest {
        for (everySliceLive in listOf(false, true)) {
            var metadata = 0
            var redirects = 0
            var downloads = 0
            var downloadedBytes = 0
            HttpClient(
                MockEngine { request ->
                    when {
                        request.url.host != "api.github.com" -> {
                            assertNull(request.headers[HttpHeaders.Authorization])
                            downloads++
                            downloadedBytes += source.encodeToByteArray().size
                            respond(source)
                        }
                        request.url.encodedPath.endsWith("/logs") -> {
                            redirects++
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://fixture.blob.core.windows.net/log"))
                        }
                        else -> {
                            metadata++
                            respond(job().toString())
                        }
                    }
                }
            ).use { http ->
                val tool = GitHubTool("fixture-token", http, taskId = "task-one", persistentState = false)
                val results = listOf(1, 41, 81).mapIndexed { index, start ->
                    tool.execute("slice-$index", arguments(start = start, live = index == 0 || everySliceLive)).also {
                        assertFalse(it.toString(), it.isError)
                    }
                }
                assertEquals(1, results.map { body(it)["source_sha256"] }.distinct().size)
                assertEquals(listOf(3, if (everySliceLive) 3 else 0, if (everySliceLive) 3 else 0), results.map { (it.executionReceipt?.get("read_requests") as JsonPrimitive).content.toInt() })
                assertEquals(if (everySliceLive) 3 else 1, metadata)
                assertEquals(metadata, redirects)
                assertEquals(metadata, downloads)
                assertEquals(source.encodeToByteArray().size * downloads, downloadedBytes)
                if (!everySliceLive) {
                    assertTrue(results.drop(1).all { !it.dispatched && it.executionReceipt?.get("live_read_performed") == JsonPrimitive(false) })
                    assertTrue(results.drop(1).all { it.executionReceipt?.get("phase") == JsonPrimitive("LOCAL_OR_REPLAYED") })
                }
            }
        }
    }

    @Test fun alternatingCompletedJobsKeepBothSourcesAndChangedAttemptsRequireNewEvidence() = runTest {
        var attempt = 2
        var metadata = 0
        var downloads = 0
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("/logs")) {
                    downloads++
                    respond(source + "\nattempt=$attempt")
                } else {
                    metadata++
                    respond(job(request.url.encodedPath.substringAfterLast('/').toInt(), attempt).toString())
                }
            }
        ).use { http ->
            val tool = GitHubTool("fixture-token", http, taskId = "task-one", persistentState = false)
            for ((index, id) in listOf(17, 18, 17, 18).withIndex()) assertFalse(tool.execute("job-$index", arguments(job = id)).isError)
            assertEquals(2, metadata)
            assertEquals(2, downloads)
            attempt = 3
            assertFalse(tool.execute("rerun", arguments(attempt = 3)).isError)
            assertEquals(3, metadata)
            assertEquals(3, downloads)
            val stale = tool.execute("stale-pin", arguments(attempt = 2, live = true))
            assertTrue(stale.isError)
            assertEquals(3, downloads)
        }
    }

    @Test fun revokedOrReplacedCredentialsCannotDeliverCachedSlices() = runTest {
        var credential = "fixture-first"
        var denied = false
        var locallyAuthorized = true
        var downloads = 0
        HttpClient(
            MockEngine { request ->
                if (denied) {
                    respond("{}", HttpStatusCode.Unauthorized)
                } else if (request.url.encodedPath.endsWith("/logs")) {
                    downloads++
                    respond(source)
                } else {
                    respond(job().toString())
                }
            }
        ).use { http ->
            val tool = GitHubTool(
                credential,
                http,
                taskId = "task-one",
                persistentState = false,
                credentialProvider = {
                    check(locallyAuthorized) { "Fixture authority revoked" }
                    credential
                }
            )
            assertFalse(tool.execute("original", arguments()).isError)
            credential = "fixture-replacement"
            assertFalse(tool.execute("rotated", arguments(start = 41)).isError)
            assertEquals(2, downloads)
            denied = true
            assertTrue(tool.execute("live-revocation", arguments(live = true)).isError)
            val cached = tool.execute("after-revocation", arguments(start = 81))
            assertTrue(cached.isError)
            assertFalse(cached.content.toString().contains("retained fixture output"))
            assertEquals(2, downloads)
            locallyAuthorized = false
            assertTrue(runCatching { tool.execute("local-revocation", arguments()) }.isFailure)
        }
    }

    @Test fun metadataReuseIsBoundedToTaskCredentialSourceAndNonSlidingFreshness() {
        var now = 1_000L
        val cache = GitHubResponseCache(now = { now })
        val args = arguments()
        val key = requireNotNull(GitHubCiLogIdentity.metadataKey("https://api.github.com", "credential", "task-one", args))
        cache.putCiLogJob(key, job(), args)
        now += 14_999
        assertTrue(cache.getCiLogJob(key, args, 15_000) != null)
        now += 2
        assertNull(cache.getCiLogJob(key, args, 15_000))
        cache.putCiLogJob(key, job(), args)
        val beforeMutation = cache.ciLogGeneration()
        cache.invalidateMutable("/repos/fixture/project")
        cache.putCiLogJob(key, job(), args, beforeMutation)
        assertNull(cache.getCiLogJob(key, args, 15_000))
        val keys = listOf("credential" to "task-one", "replacement" to "task-one", "credential" to "task-two").map { (credential, task) -> GitHubCiLogIdentity.metadataKey("https://api.github.com", credential, task, args) }
        assertEquals(3, keys.distinct().size)
        for (field in listOf("run_id", "run_attempt", "job_id", "expected_head_sha")) assertNull(GitHubCiLogIdentity.metadataKey("https://api.github.com", "credential", "task-one", JsonObject(args - field)))
    }

    @Test fun malformedOrMisappliedSourcePinsFailSchemaAndSemanticAdmissionBeforeTransport() = runTest {
        var requests = 0
        HttpClient(
            MockEngine {
                requests++
                respond("{}")
            }
        ).use { http ->
            val tool = GitHubOperationTool("github_ci", GitHubTool("fixture-token", http, persistentState = false), "task")
            val log = JsonObject(arguments() + ("action" to JsonPrimitive("logs")))
            val projected = requireNotNull(GitHubActionSchema.project(tool.definition, "logs"))
            val valid = JsonObject(log + ("expected_source_sha256" to JsonPrimitive("d".repeat(64))))
            assertTrue(ToolArgumentValidator.errors(valid, tool.definition.inputSchema).isEmpty())
            assertTrue(ToolArgumentValidator.errors(valid, projected.inputSchema).isEmpty())
            assertTrue(GitHubOperationArguments.errors("github_ci", valid).isEmpty())
            for (digest in listOf("short", "D".repeat(64), "z".repeat(64))) {
                val invalid = JsonObject(log + ("expected_source_sha256" to JsonPrimitive(digest)))
                assertTrue(ToolArgumentValidator.errors(invalid, projected.inputSchema).isNotEmpty())
                assertTrue(GitHubOperationArguments.errors("github_ci", invalid).isNotEmpty())
                val result = tool.execute("bad-$digest", invalid)
                assertTrue(result.isError)
                assertFalse(result.dispatched)
            }
            val unrelated = JsonObject(valid + ("action" to JsonPrimitive("run")))
            assertTrue(GitHubOperationArguments.errors("github_ci", unrelated).isNotEmpty())
            assertTrue(tool.execute("wrong-action", unrelated).isError)
            assertEquals(0, requests)
        }
    }

    @Test fun aChangedLogAfterAForcedRedownloadCannotMixIntoThePreviousSource() = runTest {
        var text = source
        var downloads = 0
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath.endsWith("/logs")) {
                    downloads++
                    respond(text)
                } else {
                    respond(job().toString())
                }
            }
        ).use { http ->
            val tool = GitHubTool("fixture-token", http, persistentState = false)
            val first = tool.execute("first", arguments())
            assertFalse(first.isError)
            val digest = body(first).getValue("source_sha256")
            text += "\nchanged source"
            val changed = tool.execute("changed", JsonObject(arguments(start = 41, live = true) + ("expected_source_sha256" to digest)))
            assertTrue(changed.isError)
            assertEquals("GITHUB_CI_SOURCE_CHANGED", changed.errorCode)
            assertFalse(changed.content.toString().contains("changed source"))
            assertEquals(2, downloads)
        }
    }
}
