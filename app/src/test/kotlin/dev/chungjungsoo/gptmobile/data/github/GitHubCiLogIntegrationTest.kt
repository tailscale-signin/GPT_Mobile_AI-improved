package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubResultViews
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubTool
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Native HTTP owner -> sanitizer/page -> operation saved view -> evidence book -> verifier input/final rendering. */
class GitHubCiLogIntegrationTest {
    private fun data(result: AgentToolResult, retained: Boolean = false): JsonObject = when (val body = if (retained) result.retainedContent ?: result.content else result.content) {
        is ToolResultContent.Json -> body.value.jsonObject
        is ToolResultContent.Text -> Json.parseToJsonElement(body.text).jsonObject
        else -> error("Expected captured CI JSON")
    }
    private fun cursor(call: JsonObject): String? = call["arguments"]?.jsonObject?.get("view_cursor")?.jsonPrimitive?.content

    @Test fun nativeFailureSurvivesSavedRestorationAndTheActualVerifierProjection() = runTest {
        val head = "a".repeat(40)
        val credential = "fixture-opaque-private-credential"
        val failure = "2026-12-14T10:02:00Z ##[error]Unresolved reference: fixtureSymbol"
        val lines = MutableList(420) { "2026-12-14T10:00:00Z ordinary compile output $it" }
        lines[5] = "2026-12-14T10:00:00Z Worker ID: {fixture-worker}"
        lines[8] = "Authorization: Bearer $credential"
        lines[349] = failure
        lines[350] = "2026-12-14T10:02:01Z failed step ended"
        val raw = lines.joinToString("\n")
        assertTrue(raw.encodeToByteArray().size > 16_384)
        var downloads = 0
        var authorized = true
        var clock = System.currentTimeMillis()
        val viewStore = linkedMapOf<String, JsonObject>()
        val receiptStore = linkedMapOf<String, JsonObject>()
        val request = buildJsonObject {
            put("action", "logs")
            put("owner", "fixture")
            put("repo", "project")
            put("job_id", 17)
            put("run_id", 7)
            put("run_attempt", 2)
            put("expected_head_sha", head)
        }
        HttpClient(
            MockEngine { http ->
                when (http.url.encodedPath) {
                    "/repos/fixture/project/actions/jobs/17" -> respond("""{"id":17,"run_id":7,"run_attempt":2,"head_sha":"$head","head_branch":"topic","status":"completed","conclusion":"failure","steps":[{"number":2,"name":"Compile","status":"completed","conclusion":"failure","started_at":"2026-12-14T10:02:00Z","completed_at":"2026-12-14T10:02:01Z"}]}""")
                    "/repos/fixture/project/actions/jobs/17/logs" -> {
                        downloads++
                        respond(raw)
                    }
                    else -> error("Unexpected fixture request: ${http.url.encodedPath}")
                }
            }
        ).use { http ->
            val backend = GitHubTool(credential, http, persistentState = false)
            fun operation() = GitHubOperationTool(
                "github_ci",
                backend,
                "fixture-account:task",
                views = GitHubResultViews(now = { clock }, pageBytes = 4096),
                loadSavedView = { viewStore[it] },
                saveSavedView = { id, value -> viewStore[id] = value },
                validateSavedViewAccess = { check(authorized) { "Fixture permission revoked" } }
            )
            fun book() = GitHubEvidenceBook(
                "task", "fixture/project", "topic", setOf("github_ci"), now = { clock },
                load = { receiptStore[it] }, save = { id, value -> receiptStore[id] = value },
                retainedIds = { receiptStore.keys.filter { it.startsWith("ev_") } },
                runtimeIdentity = { JsonObject(emptyMap()) }
            )
            val source = operation().execute("native-source", request)
            assertFalse(source.content.toString(), source.isError)
            val sourceBody = data(source, retained = true)
            assertFalse(sourceBody.toString().contains(credential))
            val diagnostics = sourceBody.getValue("diagnostic_excerpts").jsonArray
            val diagnosticIndex = diagnostics.indexOfFirst { it.jsonObject["text"] == JsonPrimitive(failure) }
            assertTrue(diagnosticIndex >= 0)
            val selected = diagnostics[diagnosticIndex].jsonObject
            assertEquals(JsonPrimitive(350), selected["line"])
            assertEquals(JsonPrimitive(raw.indexOf(failure)), selected["source_start_character"])
            assertEquals(JsonPrimitive(true), sourceBody["source_capture_complete"])
            assertEquals(JsonPrimitive(false), sourceBody["model_delivery_complete"])
            assertEquals(JsonPrimitive(false), sourceBody["provider_delivery_confirmed"])
            assertEquals(1, downloads)
            clock = System.currentTimeMillis() + 1
            book().observe(ProviderEvent.ToolCall("native-source", "github_ci", request), source)
            assertTrue(viewStore.isNotEmpty())
            assertFalse(viewStore.values.toString().contains(credential))

            // A fresh operation/view owner must load the saved source, never redownload it.
            val restored = operation()
            val retainedBook = book()
            retainedBook.restore()
            val originalHandle = requireNotNull(cursor(data(source).getValue("recovery_call").jsonObject))
            val queryHandle = requireNotNull(cursor(data(source).getValue("continuation_call").jsonObject))
            val queryArgs = buildJsonObject {
                put("view_cursor", queryHandle)
                put(
                    "view_query",
                    buildJsonObject {
                        put("path", "/diagnostic_excerpts")
                        put("where", buildJsonObject { put("/line", 350) })
                    }
                )
            }
            val exact = restored.execute("saved-diagnostic-query", queryArgs)
            assertFalse(exact.content.toString(), exact.isError)
            assertFalse(exact.dispatched)
            assertEquals(JsonPrimitive("CI_LOG"), exact.executionReceipt?.get("saved_view_evidence_kind"))
            val recovered = data(exact).getValue("query_result").jsonObject.getValue("records").jsonArray.single().jsonObject.getValue("record").jsonObject
            assertEquals(selected, recovered)
            retainedBook.observe(ProviderEvent.ToolCall("saved-diagnostic-query", "github_ci", queryArgs), exact)
            // Exact queries do not consume or restart the fragment continuation.
            var handle = originalHandle
            repeat(2) { index ->
                val args = buildJsonObject { put("view_cursor", handle) }
                val id = "saved-fragment-$index"
                val page = restored.execute(id, args)
                assertFalse(page.content.toString(), page.isError)
                assertFalse(page.dispatched)
                assertEquals(JsonPrimitive("CI_LOG"), page.executionReceipt?.get("saved_view_evidence_kind"))
                retainedBook.observe(ProviderEvent.ToolCall(id, "github_ci", args), page)
                val next = requireNotNull((data(page)["continuation_call"] as? JsonObject)?.let(::cursor))
                assertTrue("Saved cursor must advance", next != handle)
                handle = next
            }
            assertEquals(1, downloads)
            val (receipts, epoch) = retainedBook.snapshot()
            val original = receipts.values.single { it["call_id"] == JsonPrimitive("native-source") }
            val originalId = original.getValue("receipt_id")
            val catalog = GitHubEvidencePolicy.catalog(receipts)
            assertTrue(catalog.filterIsInstance<JsonObject>().all { it["evidence_kind"] == JsonPrimitive("CI_LOG") })
            val reservation = GitHubVerificationCatalog.reserve(
                catalog,
                listOf("Diagnose the failed job from captured log evidence and retain original source locators"),
                review = null
            )
            val selectedLog = reservation.entries.single { it["evidence_kind"] == JsonPrimitive("CI_LOG") }
            assertTrue(selectedLog.toString(), selectedLog.toString().contains(failure))
            assertTrue(selectedLog.toString(), selectedLog.toString().contains(sourceBody.getValue("source_sha256").jsonPrimitive.content))
            assertTrue(reservation.coverage.toString().contains("CI_LOG"))
            val sourceSlot = reservation.coverage.single().jsonObject.getValue("evidence_slots").jsonArray
                .single { it.jsonObject["evidence_kind"] == JsonPrimitive("SOURCE") }.jsonObject
            assertEquals(JsonPrimitive("UNAVAILABLE_IN_RETAINED_EVIDENCE"), sourceSlot["availability"])
            assertFalse(selectedLog.containsKey("execution"))

            val (pointer, projected) = GitHubEvidenceExcerpts.collect(original).entries.single { it.value["value"] == JsonPrimitive(failure) }
            assertEquals(JsonPrimitive(350), projected["start_line"])
            assertEquals(JsonPrimitive(350), projected["end_line"])
            assertEquals(JsonPrimitive(raw.indexOf(failure).toLong()), projected["source_start_character"])
            val citation = buildJsonObject {
                put("receipt_id", originalId)
                put("pointer", pointer)
                put("value", failure)
            }
            assertEquals(JsonPrimitive("VERIFIED"), GitHubEvidencePolicy.verify(citation, receipts, clock, epoch)["status"])
            val claims = buildJsonObject {
                put(
                    "claims",
                    JsonArray(
                        listOf(
                            JsonObject(citation + ("kind" to JsonPrimitive("excerpt"))),
                            buildJsonObject {
                                put("kind", "inferred")
                                put("text", "The captured failure indicates a compilation problem. The responsible source change is not established by this excerpt.")
                                put("sources", JsonArray(listOf(citation)))
                            },
                            buildJsonObject {
                                put("kind", "recommendation")
                                put("text", "Inspect fixtureSymbol and its imports at the selected revision, then confirm a repair with a new workflow attempt.")
                                put("sources", JsonArray(listOf(citation)))
                            }
                        )
                    )
                )
            }
            val (answer, report) = GitHubEvidencePolicy.render(claims, receipts, clock, epoch, "Diagnose the selected CI failure and suggest a repair. Do not claim unexecuted tests passed.")
            assertTrue(answer, answer.contains("fixtureSymbol"))
            assertFalse(answer.contains(credential))
            assertTrue(answer, answer.contains("lines 350–350"))
            assertTrue(answer, answer.contains("responsible source change is not established"))
            // The verified excerpt answers a read-only diagnosis. The cause and the repair stay
            // marked as inference, so the claims themselves are not all verified.
            assertEquals(JsonPrimitive(true), report["completion_verified"])
            assertEquals(JsonPrimitive("COMPLETED"), report["task_outcome"])
            assertEquals(JsonPrimitive(1), report["verified_claim_count"])
            assertEquals(JsonPrimitive(false), report["claims_verified"])
            assertEquals(JsonArray(emptyList()), report["unresolved_claims"])

            authorized = false
            val denied = restored.execute("revoked-read", buildJsonObject { put("view_cursor", originalHandle) })
            assertTrue(denied.isError)
            assertEquals("SAVED_VIEW_AUTHORIZATION_CHANGED", denied.errorCode)
            assertFalse(denied.content.toString().contains(failure))
            assertEquals(1, downloads)
            val mismatched = operation().execute("wrong-revision", JsonObject(request + ("expected_head_sha" to JsonPrimitive("b".repeat(40)))))
            assertTrue(mismatched.isError)
            assertEquals(1, downloads)
        }
    }
}
