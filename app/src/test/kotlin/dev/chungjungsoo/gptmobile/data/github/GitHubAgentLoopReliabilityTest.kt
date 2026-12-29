package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ReplayJsonBytes
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regressions from chat 4 of build 155: an unusable file map, the wrong PR, link-only issue pages and a lost draft. */
class GitHubAgentLoopReliabilityTest {
    private val sha = "a".repeat(40)
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject

    @Test fun onlyAnImmutableRecursiveListingGetsTheLargerLimit() {
        val api = "https://api.github.com/repos/o/r"
        assertEquals(8 * 1024 * 1024, githubInspectionLimit("$api/git/trees/$sha?recursive=1"))
        assertEquals(8 * 1024 * 1024, githubInspectionLimit("https://github.example.com/api/v3/repos/o/r/git/trees/$sha?recursive=1"))
        for (url in listOf("$api/git/trees/$sha", "$api/git/trees/main?recursive=1", "$api/git/trees/$sha?recursive=1&page=2", "$api/git/blobs/$sha", "$api/contents/a?x=/repos/o/r/git/trees/$sha?recursive=1", "not a url")) {
            assertEquals(url, GITHUB_INSPECTION_BYTES, githubInspectionLimit(url))
        }
    }

    /** The recorded repository had 14,337 files. Its listing was 4.8 MB, so the phone kept 33 root files and found nothing. */
    @Test fun aListingAboveFourMebibytesIsReadCompletely() = runBlocking {
        val rows = (1..16_600).joinToString(",") {
            """{"path":"app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/feature$it/GeneratedSourceFile$it.kt","mode":"100644","type":"blob","sha":"${it.toString(16).padStart(40, '0')}","size":12,"url":"https://api.github.com/repos/tailscale-signin/GPT_Mobile_AI-improved/git/blobs/${it.toString(16).padStart(40, '0')}"}"""
        }
        val body = """{"sha":"$sha","tree":[$rows],"truncated":false}"""
        assertTrue(body.length in (4 * 1024 * 1024 + 1)..(8 * 1024 * 1024))
        val http = HttpClient(MockEngine { respond(body) })
        try {
            val response = http.githubRequest("https://api.github.com/repos/o/r/git/trees/$sha?recursive=1") {}
            val tree = PhoneRepositoryTreeDiscovery.initial(GitHubRepositoryIndex.checkedTree(json(response.bodyAsText()), sha), sha)
            assertEquals(16_600, (tree["tree"] as JsonArray).size)
            assertEquals(JsonPrimitive(false), tree["truncated"])
            assertTrue(ReplayJsonBytes.countUpTo(tree, GitHubRepositoryStateStore.MAX_RECORD_BYTES) < GitHubRepositoryStateStore.MAX_RECORD_BYTES - 28)
            val other = runCatching { http.githubRequest("https://api.github.com/repos/o/r/git/blobs/$sha") {} }.exceptionOrNull()
            assertEquals(GITHUB_INSPECTION_BYTES, (other as GitHubResponseTooLarge).metadata("id", false)["inspectionLimitBytes"])
        } finally {
            http.close()
        }
    }

    private fun pull(number: Int, created: String, updated: String?, head: String, base: String = "main") =
        """{"number":$number,"state":"open","created_at":"$created",${updated?.let { "\"updated_at\":\"$it\"," }.orEmpty()}"head":{"ref":"$head"},"base":{"ref":"$base"}}"""

    private fun latest(build: String, vararg rows: String): Int? {
        val result = json("""{"pull_requests":[${rows.joinToString(",")}],"has_more":false}""")
        return GitHubReviewComparison.latestOpenPullNumber(result, result["pull_requests"] as JsonArray, build)
    }

    @Test fun latestPrPrefersTheBranchOfTheRunningAppOverANewerUnrelatedPr() {
        val app = "feature/nexus-android-chat-restore-ux"
        val kokoro = pull(4341, "2026-12-28T05:33:34Z", "2026-12-28T08:42:43Z", "fix/kokoro-pinned-voice-assets")
        val photo = pull(4336, "2026-12-28T03:45:44Z", "2026-12-28T09:38:30Z", "fix/photo-intent-private-batch-safety", app)
        val main = pull(4296, "2026-12-26T16:43:49Z", "2026-12-28T15:36:52Z", app)
        // The recorded task chose #4341, a voice fix that lacks the code of the installed app.
        assertEquals(4296, latest(app, kokoro, photo, main))
        // A PR stacked on the app's branch contains it, so a newer one takes its place.
        val stacked = pull(4351, "2026-12-28T16:33:00Z", "2026-12-28T16:36:45Z", "feature/chat-plugin-setup", app)
        assertEquals(4351, latest(app, stacked, kokoro, photo, main))
        val unrelated = pull(4400, "2026-12-28T17:00:00Z", "2026-12-28T18:00:00Z", "docs/readme")
        assertEquals(4351, latest(app, unrelated, stacked, kokoro, photo, main))
        assertEquals(4296, latest(app, kokoro, pull(4296, "2026-12-26T16:43:49Z", null, app), stacked))
    }

    @Test fun otherRepositoriesKeepTheCreationOrder() {
        val first = pull(1, "2026-01-01T00:00:00Z", "2026-02-01T00:00:00Z", "a")
        val second = pull(2, "2026-01-02T00:00:00Z", "2026-01-05T00:00:00Z", "b")
        assertEquals(2, latest("", first, second))
        assertEquals(2, latest("missing", first, second))
        assertNull(latest("", first, pull(3, "2026-01-01T00:00:00Z", null, "c")))
    }

    @Test fun issueReportsComeBeforeTheirLinksAndKeepTheirIdentity() {
        val report = "The failure report. ".repeat(40)
        val links = listOf("url", "repository_url", "labels_url", "comments_url", "events_url", "timeline_url").joinToString("") { "\"$it\":\"https://api.github.com/$it\"," }
        val source = json("""{"issue":{$links"html_url":"https://github.com/o/r/issues/7","id":70,"node_id":"I_7","number":7,"title":"Crash","user":{"login":"owner","id":3,"avatar_url":"https://a","gists_url":"https://g"},"labels":[],"state":"open","comments":2,"updated_at":"2026-12-28T00:00:00Z","body":"$report","reactions":{"url":"https://r","total_count":0}},"triage":{"complete":true}}""")
        val view = GitHubResultProjection.project("github_issue", buildJsonObject { put("action", "context") }, source)
        val issue = view.getValue("issue").jsonObject
        assertEquals(listOf("number", "title", "state", "body"), issue.keys.take(4))
        assertEquals(JsonPrimitive(report), issue["body"])
        assertEquals(JsonPrimitive("owner"), issue["author"])
        assertEquals(JsonPrimitive(70), issue["id"])
        assertEquals(JsonPrimitive("2026-12-28T00:00:00Z"), issue["updated_at"])
        assertEquals(JsonPrimitive(2), issue["comments"])
        assertEquals(source["triage"], view["triage"])
        assertFalse(listOf("avatar_url", "gists_url", "labels_url", "timeline_url").any { it in issue.toString() })
        assertTrue(issue.toString().indexOf(report) < 200)
        assertSame(source, GitHubResultProjection.project("github_issue", json("""{"action":"context","response_detail":"full"}"""), source))
    }

    @Test fun aSettledPresetBaselineIsNotOfferedAsAQuestion() {
        val base = "b".repeat(40)
        val chooser = AgentToolDefinition("github_decide", "Choose", json("{}"), capabilities = setOf(AgentToolCapability.USER_DECISION))
        val read = AgentToolDefinition("github_read", "Read", json("{}"))
        val preset = GitHubWorkflowPreset.selected("review_branch").prompt()
        fun receipt(tool: String, arguments: String, result: String) = buildJsonObject {
            put("tool", tool)
            put("trusted", true)
            put("success", true)
            put("repository", "o/r")
            put("binding", "b")
            put("arguments", json(arguments))
            put("result", json(result))
        }
        val observed = mapOf(
            "status" to receipt("github_context", """{"action":"status"}""", """{"branch":"main","commit_sha":"$sha","repository":{"full_name":"o/r","default_branch":"main"}}"""),
            "commit" to receipt("github_context", """{"action":"commit","ref":"$sha"}""", """{"commit_sha":"$sha","parents":[{"sha":"$base"},{"sha":"${"d".repeat(40)}"}]}""")
        )
        assertEquals(listOf(read), GitHubReviewComparison.withoutSettledQuestion(preset, observed, listOf(chooser, read)))
        assertEquals(listOf(chooser, read), GitHubReviewComparison.withoutSettledQuestion(preset, emptyMap(), listOf(chooser, read)))
        assertEquals(listOf(chooser, read), GitHubReviewComparison.withoutSettledQuestion("Review the selected branch against its base.", observed, listOf(chooser, read)))
    }

    private fun session(vararg events: ProviderEvent) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(*events)
    }

    private fun verify(draft: String, code: String): List<ProviderEvent> = runBlocking {
        val saved = mutableMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("diagnosis", "o/r", "main", setOf("github_context"), now = { 1000L }, save = { key, value -> saved[key] = value }, load = { saved[it] })
        book.observe(
            ProviderEvent.ToolCall("read", "github_context", buildJsonObject { put("action", "checks") }),
            AgentToolResult("read", ToolResultContent.Json(buildJsonObject { put("checks", 1) }), false, dispatched = true)
        )
        val id = book.snapshot().first.keys.single()
        GitHubVerifiedSession(
            session(ProviderEvent.TextDelta(draft), ProviderEvent.Failed("The correction was not verified.", errorCode = code, taskOutcome = "PARTIAL")),
            book,
            "Fix the source code",
            { 8192 },
            { session(ProviderEvent.TextDelta("""{"claims":[{"kind":"fact","receipt_id":"$id","pointer":"/checks","value":1}]}"""), ProviderEvent.Completed) },
            {},
            {},
            now = { 1000L }
        ).streamRound(emptyList(), emptyList()).toList()
    }

    @Test fun aFinishedDraftIsShownWhenOnlyItsOwnCheckFailed() {
        val draft = "The upstream archive may have been replaced. Compare the file size with the pinned copy."
        for (code in listOf("ANSWER_REQUEST_UNSATISFIED", "ANSWER_REWRITE_UNAVAILABLE", "VISUAL_REPAIR_REJECTED")) {
            val events = verify(draft, code)
            val message = events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }
            assertTrue("$code: $message", message.contains(draft))
            assertTrue(message, message.contains("## Unverified AI draft"))
            assertTrue(events.last() is ProviderEvent.Failed)
        }
        // A provider outage still belongs to the runner's retry policy; nothing is published early.
        assertEquals("", verify(draft, "CONNECTION_ABORTED").filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
    }
}
