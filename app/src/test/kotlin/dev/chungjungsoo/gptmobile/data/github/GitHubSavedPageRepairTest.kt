package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubResultViews
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSavedPageRepairTest {
    private val modelName = "github_context__selected_api"
    private val tools = listOf(AgentToolDefinition(modelName, "Selected repository reads", json("""{"properties":{"action":{"const":"branches"},"view_cursor":{"type":"string"}}}""")))
    private val task = "test all tools read only"

    private fun selectedSource() = json("""{"receipt_id":"selected-source","binding":"selected-scope","repository":"team/project","trusted":true,"success":true,"dispatched":true,"evidence_origin":"LIVE","tool":"$modelName","arguments":{"action":"status"},"result":{"branch":"main","commit_sha":"${"a".repeat(40)}"}}""")

    private fun withSelectedSource(records: Map<String, JsonObject>) = linkedMapOf("selected-source" to selectedSource()).apply { putAll(records) }

    @Test fun contextConflictRepairsOnlyTheIssuedLocalReadAndRestoresAfterRestart() {
        val views = GitHubResultViews(pageBytes = 2048)
        val source = views.present(
            "selected-scope",
            "github_context",
            modelName,
            AgentToolResult("source", ToolResultContent.Json(JsonPrimitive("repository evidence ".repeat(400))), false),
            json("""{"action":"branches","owner":"team","repo":"project","commit_sha":"${"a".repeat(40)}"}""")
        )
        val page = result(source)
        val args = (page.getValue("continuation_call") as JsonObject).getValue("arguments") as JsonObject
        val cursor = (args.getValue("view_cursor") as JsonPrimitive).content
        val wrongAlias = views.read("selected-scope", "github_context", "github_context__other_api", cursor, "wrong-alias")
        assertEquals("SAVED_VIEW_WRONG_OPERATION", wrongAlias.errorCode)
        assertEquals(JsonPrimitive(modelName), (result(wrongAlias)["correction_call"] as JsonObject)["tool"])
        assertFalse(wrongAlias.dispatched)
        val rejectedArgs = JsonObject(args + json("""{"action":"resolve","commit_sha":"${"b".repeat(40)}"}"""))
        val rejected = views.read("selected-scope", "github_context", modelName, cursor, "rejected", JsonObject(rejectedArgs - "view_cursor"))
        assertTrue(rejected.isError)
        assertFalse(rejected.dispatched)
        assertEquals(JsonPrimitive("SAVED_VIEW_CONTEXT_MISMATCH"), result(rejected)["reason"])
        assertEquals(json("""{"fields":["action","commit_sha"]}""")["fields"], result(rejected)["conflicting_fields"])
        val records = withSelectedSource(linkedMapOf("source" to receipt(json("""{"action":"branches"}"""), source), "rejected" to receipt(rejectedArgs, rejected)))
        val correction = requireNotNull(GitHubTestChecklist.nextCall(task, tools, records))
        assertEquals(modelName, correction.name)
        assertEquals(args, correction.arguments)
        val snapshot = requireNotNull(views.checkpoint("selected-scope", source)).second
        val resumed = GitHubResultViews(pageBytes = 2048)
        assertTrue(resumed.restore("selected-scope", "github_context", modelName, cursor, snapshot))
        val corrected = resumed.read("selected-scope", "github_context", modelName, cursor, "correction")
        assertFalse(corrected.isError)
        assertFalse(corrected.dispatched)
        assertTrue(corrected.sharedResult)
        assertEquals("SAVED_VIEW_UNAVAILABLE", resumed.read("other-scope", "github_context", modelName, cursor, "foreign").errorCode)
        records["corrected"] = receipt(correction.arguments, corrected)
        assertFalse(GitHubTestChecklist.pendingPages(records).any { it["arguments"] == correction.arguments })
    }

    @Test fun legacyConflictingSelectorReceiptHasOneExactCorrectionAcrossResume() {
        val records = withSelectedSource(linkedMapOf("failure" to legacyFailure()))
        val next = requireNotNull(GitHubTestChecklist.nextCall(task, tools, records))
        assertEquals(json("""{"view_cursor":"saved:1:2048"}"""), next.arguments)
        records["attempt"] = json("""{"trusted":true,"success":false,"dispatched":false,"tool":"$modelName","arguments":${next.arguments},"error_code":"SAVED_VIEW_UNAVAILABLE","result":{}}""")
        assertNoRepair(GitHubTestChecklist.nextCall(task, tools, records.toMap()))
        records["later-offset"] = legacyFailure("saved:2:2048")
        assertNoRepair(GitHubTestChecklist.nextCall(task, tools, records.toMap()))
    }

    @Test fun repairedInventoryDoesNotKeepItsSelectorConflictAsAnUnresolvedFailure() {
        val page = json("""{"trusted":true,"success":true,"dispatched":true,"tool":"$modelName","arguments":{"action":"branches","page":1},"result":{"items":[{"name":"main"}],"has_more":false},"view":{"recovery_call":{"tool":"$modelName","arguments":{"view_cursor":"saved:0:2048"}}}}""")
        val failure = legacyFailure("saved:1:2048")
        val records = linkedMapOf("inventory" to page, "failure" to failure)
        assertEquals(JsonPrimitive("incomplete or pending pagination"), (GitHubTestChecklist.inventoryCoverage(records).single() as JsonObject)["coverage"])
        records["correction"] = json("""{"trusted":true,"success":true,"dispatched":false,"tool":"$modelName","arguments":{"view_cursor":"saved:1:2048"},"result":{"local_page_complete":true}}""")
        assertEquals(JsonPrimitive("retrieval complete at observation"), (GitHubTestChecklist.inventoryCoverage(records).single() as JsonObject)["coverage"])
    }

    @Test fun rejectedArgumentsCannotWidenCursorToolRepositoryOrMutationAuthority() {
        val original = legacyFailure()
        val root = original.getValue("result") as JsonObject
        val corrections = listOf(
            json("""{"tool":"$modelName","arguments":{"view_cursor":"different:1:2048"}}"""),
            json("""{"tool":"github_context__other_api","arguments":{"view_cursor":"saved:1:2048"}}"""),
            json("""{"tool":"$modelName","arguments":{"view_cursor":"saved:1:2048","owner":"other","repo":"repository"}}"""),
            json("""{"tool":"github_commit","arguments":{"action":"branch","branch":"not-authorized"}}""")
        )
        for (correction in corrections) {
            val rejected = JsonObject(original + ("result" to JsonObject(root + ("correction_call" to correction))))
            assertNoRepair(GitHubTestChecklist.nextCall(task, tools, withSelectedSource(mapOf("failure" to rejected))))
        }
        for (replacement in listOf(
            "dispatched" to JsonPrimitive(true),
            "trusted" to JsonPrimitive(false),
            "verification_eligible" to JsonPrimitive(false),
            "error_code" to JsonPrimitive("PERMISSION_REVOKED"),
            "result" to JsonObject(root - "schema")
        )) {
            assertNoRepair(GitHubTestChecklist.nextCall(task, tools, withSelectedSource(mapOf("failure" to JsonObject(original + replacement)))))
        }
    }

    @Test fun missingSelectedToolOrExhaustedBudgetCannotRunTheCorrection() {
        val records = withSelectedSource(mapOf("failure" to legacyFailure()))
        assertNotNull(GitHubTestChecklist.nextCall(task, tools, records))
        assertEquals(null, GitHubTestChecklist.nextCall(task, emptyList(), records))
        assertEquals(null, GitHubTestChecklist.nextCall(task, tools.map { it.copy(modelVisible = false) }, records))
        assertNotNull(GitHubTestChecklist.nextCall(task, tools, records, remainingToolCalls = 2))
        assertEquals(null, GitHubTestChecklist.nextCall(task, tools, records, remainingToolCalls = 0))
        assertEquals(null, GitHubTestChecklist.nextCall(task, tools, records, remainingToolCalls = 2, verificationReserve = 2))
    }

    @Test fun savedPageCorrectionRequiresLiveSelectedRepositoryContext() {
        val records = mapOf("failure" to legacyFailure())
        assertEquals(null, GitHubTestChecklist.nextCall(task, tools, records))
        for (source in listOf(
            JsonObject(selectedSource() + mapOf("evidence_origin" to JsonPrimitive("CACHED"), "dispatched" to JsonPrimitive(false))),
            JsonObject(selectedSource() + ("shared_result" to JsonPrimitive(true))),
            JsonObject(selectedSource() + ("verification_eligible" to JsonPrimitive(false)))
        )) {
            assertEquals(null, GitHubTestChecklist.nextCall(task, tools, mapOf("selected-source" to source) + records))
        }
        assertNotNull(GitHubTestChecklist.nextCall(task, tools, withSelectedSource(records)))
    }

    @Test fun orphanedSavedCursorIndexIsDistinguishedFromMissingViewBody() = runBlocking {
        val state = GitHubRepositoryStateStore()
        val store = GitHubSavedViewStore(state, "test-scope")
        val id = UUID.randomUUID().toString()
        suspend fun reason() = try {
            store.loadWithDiagnostics(id)
            "RESTORED"
        } catch (missing: GitHubSavedViewStore.MissingSavedView) {
            missing.reason
        }
        assertEquals("BODY_MISSING", reason())
        state.write(
            "test-scope",
            "saved-view-access:$id",
            buildJsonObject {
                put("issued_cursors", JsonArray(listOf(JsonPrimitive("$id:0:2048"))))
            }
        )
        assertEquals("BODY_MISSING_INDEX_PRESENT", reason())
        state.write(
            "test-scope",
            "saved-view-body:$id",
            buildJsonObject {
                put("schema", "github.saved-view.v1")
            }
        )
        assertEquals(JsonPrimitive("github.saved-view.v1"), store.loadWithDiagnostics(id)["schema"])
        state.remove("test-scope", "saved-view-body:$id")
        assertEquals("BODY_MISSING_INDEX_PRESENT", reason())
    }

    @Test fun liveScopedBodyRecoversMissingFileAndSurvivesRestart() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("github-saved-view-body-").toFile()
        try {
            val scope = "selected-scope"
            val id = UUID.randomUUID().toString()
            val store = GitHubSavedViewStore(GitHubRepositoryStateStore(directory), scope)
            val snapshot = buildJsonObject {
                put("body", "captured read")
                put("issued_cursors", JsonArray(listOf(JsonPrimitive("$id:0:2048"))))
                put("failed_persistence_cursors", JsonArray(emptyList()))
            }
            store.save(id, snapshot)
            val record = java.io.File(directory, "saved-results/" + GitHubRepositoryStateStore.digest("$scope:saved-view-body:$id") + ".record")
            assertTrue(record.delete())
            assertEquals(snapshot, store.loadWithDiagnostics(id))
            assertTrue(record.isFile)
            val restarted = GitHubRepositoryStateStore(directory)
            assertEquals(snapshot, GitHubSavedViewStore(restarted, scope).loadWithDiagnostics(id))
            assertEquals(null, GitHubSavedViewStore(restarted, "other-scope").load(id))
            record.writeText("corrupt")
            assertEquals("BODY_UNREADABLE", (runCatching { store.loadWithDiagnostics(id) }.exceptionOrNull() as GitHubSavedViewStore.MissingSavedView).reason)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun durableBootstrapRestoresOnlyInitiallyIssuedHandleAfterIndexLoss() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("github-saved-view-test-").toFile()
        try {
            val state = GitHubRepositoryStateStore(directory)
            val scope = "restart-scope"
            val id = UUID.randomUUID().toString()
            val cursor = "$id:0:2048"
            val store = GitHubSavedViewStore(state, scope)
            val original = buildJsonObject {
                put("schema", "github.saved-view.v1")
                put("issued_cursors", JsonArray(listOf(JsonPrimitive(cursor))))
                put("failed_persistence_cursors", JsonArray(emptyList()))
            }
            store.save(id, original)
            state.remove(scope, "saved-view-access:$id")
            val reopened = GitHubSavedViewStore(GitHubRepositoryStateStore(directory), scope)
            val restored = reopened.loadWithDiagnostics(id)
            assertEquals(JsonArray(listOf(JsonPrimitive(cursor))), restored["issued_cursors"])
            assertEquals(JsonArray(emptyList()), restored["failed_persistence_cursors"])
            assertFalse((restored["issued_cursors"] as JsonArray).contains(JsonPrimitive("$id:1:2048")))
            assertFalse("bootstrap_issued_cursors" in restored)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun mutableCursorIndexCannotReplaceTheBodyOrRestoreForeignHandles() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("saved-index-integrity").toFile()
        try {
            val state = GitHubRepositoryStateStore(directory)
            val store = GitHubSavedViewStore(state, "scope")
            val id = UUID.randomUUID().toString()
            val issued = JsonArray(listOf(JsonPrimitive("$id:0:2048")))
            store.save(
                id,
                buildJsonObject {
                    put("issued_cursors", issued)
                    put("schema", "original")
                }
            )
            state.write(
                "scope",
                "saved-view-access:$id",
                buildJsonObject {
                    put("issued_cursors", issued)
                    put("schema", "wrong")
                }
            )
            assertEquals(JsonPrimitive("original"), store.loadWithDiagnostics(id)["schema"])
            state.write("scope", "saved-view-access:$id", buildJsonObject { put("issued_cursors", JsonArray(listOf(JsonPrimitive("other:0:2048")))) })
            val error = runCatching { store.loadWithDiagnostics(id) }.exceptionOrNull()
            assertEquals("CURSOR_INDEX_INVALID", (error as GitHubSavedViewStore.MissingSavedView).reason)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun laterPageSavePreservesInitialHandleWhenMutableIndexWasLost() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("github-saved-bootstrap-recovery-").toFile()
        try {
            val scope = "bootstrap-recovery"
            val id = UUID.randomUUID().toString()
            val first = "$id:0:2048"
            val later = "$id:1:2048"
            val state = GitHubRepositoryStateStore(directory)
            val store = GitHubSavedViewStore(state, scope)
            fun snapshot(cursor: String) = buildJsonObject {
                put("schema", "github.saved-view.v1")
                put("issued_cursors", JsonArray(listOf(JsonPrimitive(cursor))))
                put("failed_persistence_cursors", JsonArray(emptyList()))
            }
            store.save(id, snapshot(first))
            state.remove(scope, "saved-view-access:$id")
            store.save(id, snapshot(later))
            val reopened = GitHubSavedViewStore(GitHubRepositoryStateStore(directory), scope)
            val restored = reopened.loadWithDiagnostics(id)
            assertEquals(
                JsonArray(listOf(JsonPrimitive(first), JsonPrimitive(later))),
                restored["issued_cursors"]
            )
            assertEquals(JsonArray(emptyList()), restored["failed_persistence_cursors"])
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun savingALaterPageAfterFileLossPreservesTheOriginalBootstrapProof() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("github-saved-bootstrap-").toFile()
        try {
            val scope = "scope"
            val id = UUID.randomUUID().toString()
            val first = JsonPrimitive("$id:0:2048")
            val later = JsonPrimitive("$id:1:2048")
            val state = GitHubRepositoryStateStore(directory)
            val store = GitHubSavedViewStore(state, scope)
            fun page(cursor: JsonPrimitive) = buildJsonObject { put("issued_cursors", JsonArray(listOf(cursor))) }
            store.save(id, page(first))
            val path = java.io.File(directory, "saved-results/" + GitHubRepositoryStateStore.digest("$scope:saved-view-body:$id") + ".record")
            assertTrue(path.delete())
            store.save(id, page(later))
            assertEquals(JsonArray(listOf(first, later)), store.loadWithDiagnostics(id)["issued_cursors"])
            assertTrue(runCatching { store.save(id, page(JsonPrimitive("foreign:1:2048"))) }.isFailure)
            state.remove(scope, "saved-view-access:$id")
            val reopened = GitHubSavedViewStore(GitHubRepositoryStateStore(directory), scope)
            assertEquals(JsonArray(listOf(first)), reopened.loadWithDiagnostics(id)["issued_cursors"])
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun temporaryConversationReopensCapturedPagesAcrossToolInstances() = runBlocking {
        val token = UUID.randomUUID().toString()
        val chat = UUID.randomUUID().toString()
        val name = "github_context"
        val scope = GitHubResultViews.scope(GitHubRepositoryStateStore.digest(token), "connection", chat, "task")
        val http = io.ktor.client.HttpClient(io.ktor.client.engine.mock.MockEngine { error("Reopening a saved page must stay local") })
        try {
            fun operation(conversation: String) = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubTool(
                apiToken = token,
                httpClient = http,
                connectionUid = "connection",
                conversationId = conversation,
                taskId = "task",
                persistentState = false
            ).operations().single { it.definition.name == name }
            val views = GitHubResultViews.shared
            val source = AgentToolResult("source", ToolResultContent.Json(JsonPrimitive("captured repository evidence ".repeat(2200))), false)
            val first = views.present(scope, name, name, source)
            val arguments = (result(first).getValue("continuation_call") as JsonObject).getValue("arguments") as JsonObject
            val cursor = (arguments.getValue("view_cursor") as JsonPrimitive).content
            val continued = operation(chat).execute("first-read", arguments)
            assertFalse(continued.isError)
            val checkpoint = requireNotNull(views.checkpoint(scope, continued))
            val continuationOnly = continued.copy(
                content = ToolResultContent.Json(
                    buildJsonObject {
                        put(
                            "continuation_call",
                            buildJsonObject {
                                put("tool", name)
                                put("arguments", arguments)
                            }
                        )
                    }
                )
            )
            assertEquals(checkpoint.first, views.checkpoint(scope, continuationOnly)?.first)
            assertEquals(null, views.checkpoint("another-scope", continuationOnly))
            repeat(34) { index -> views.present("pressure-$index", name, name, source) }
            assertEquals("SAVED_VIEW_UNAVAILABLE", views.read(scope, name, name, cursor, "evicted").errorCode)
            assertTrue(operation("other-$chat").execute("other-chat", arguments).isError)
            val reopened = operation(chat).execute("second-read", arguments)
            assertFalse(reopened.isError)
            assertEquals(result(continued)["fragments"], result(reopened)["fragments"])
        } finally {
            http.close()
        }
    }

    @Test fun savedBodyAndIndexSurviveOrdinaryCachePruningAndRestart() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("github-saved-result-retention-").toFile()
        try {
            val scope = "durable-read"
            val state = GitHubRepositoryStateStore(directory)
            val id = UUID.randomUUID().toString()
            val cursor = "$id:0:2048"
            GitHubSavedViewStore(state, scope).save(
                id,
                buildJsonObject {
                    put("schema", "github.saved-view.v1")
                    put("issued_cursors", JsonArray(listOf(JsonPrimitive(cursor))))
                    put("failed_persistence_cursors", JsonArray(emptyList()))
                }
            )
            val payload = JsonPrimitive("x".repeat(5 * 1024 * 1024))
            repeat(10) { index ->
                state.write(scope, "ordinary-cache-$index", buildJsonObject { put("payload", payload) })
            }
            assertFalse(state.containsRetainedBody(scope, "ordinary-cache-0"))
            val reopened = GitHubSavedViewStore(GitHubRepositoryStateStore(directory), scope)
            val retained = reopened.loadWithDiagnostics(id)
            assertEquals(JsonArray(listOf(JsonPrimitive(cursor))), retained["issued_cursors"])
            assertEquals(JsonPrimitive("github.saved-view.v1"), retained["schema"])
            val records = java.io.File(directory, "saved-results")
            assertEquals(1, records.listFiles { file -> file.extension == "record" }?.size)
            val continuation = JsonPrimitive("$id:1:2048")
            reopened.save(id, buildJsonObject { put("issued_cursors", JsonArray(listOf(continuation))) })
            assertEquals(2, records.listFiles { file -> file.extension == "record" }?.size)
            assertEquals(JsonArray(listOf(JsonPrimitive(cursor), continuation)), reopened.loadWithDiagnostics(id)["issued_cursors"])
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun legacyBodyWithoutInitialHandlesCannotInventRecoveryWhenIndexIsMissing() = runBlocking {
        val state = GitHubRepositoryStateStore()
        val scope = "legacy-scope"
        val id = UUID.randomUUID().toString()
        state.write(scope, "saved-view-body:$id", buildJsonObject { put("schema", "github.saved-view.v1") })
        val reason = try {
            GitHubSavedViewStore(state, scope).loadWithDiagnostics(id)
            "RESTORED"
        } catch (missing: GitHubSavedViewStore.MissingSavedView) {
            missing.reason
        }
        assertEquals("CURSOR_INDEX_MISSING", reason)
    }

    private fun assertNoRepair(call: dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.ToolCall?) {
        assertFalse(call?.arguments?.containsKey("view_cursor") == true)
        if (call != null) {
            assertEquals(modelName, call.name)
            assertEquals(JsonPrimitive("branches"), call.arguments["action"])
        }
    }

    private fun legacyFailure(cursor: String = "saved:1:2048") = json("""{"trusted":true,"success":false,"dispatched":false,"tool":"$modelName","arguments":{"view_cursor":"$cursor","action":"resolve"},"error_code":"INVALID_ARGUMENTS","result":{"schema":"github.arguments.v1","operation":"github_context","correction_call":{"tool":"$modelName","arguments":{"view_cursor":"$cursor"}}}}""")

    private fun receipt(args: JsonObject, result: AgentToolResult) = buildJsonObject {
        put("trusted", true)
        put("success", !result.isError)
        put("dispatched", result.dispatched)
        put("tool", modelName)
        put("arguments", args)
        put("result", result(result))
        result.errorCode?.let { put("error_code", it) }
    }

    private fun result(result: AgentToolResult) = (result.content as ToolResultContent.Json).value as JsonObject
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject
}
