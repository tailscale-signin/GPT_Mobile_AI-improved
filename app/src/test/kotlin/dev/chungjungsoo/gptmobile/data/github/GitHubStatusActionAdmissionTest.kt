package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema
import dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubStatusActionAdmissionTest {
    @Test fun incompleteStatusAdmitsExactReadWithoutSpendingADiscoveryCall() = runBlocking {
        val fixture = fixture()
        val catalog = ProgressiveToolCatalog(fixture.tools, "status", githubMode = true, contextCeilingTokens = 5632)
        requireNotNull(catalog.admitRecoveryAction(fixture.tools.single { it.name == "github_context" }, "status"))
        val (receipts, epoch) = fixture.book.snapshot()
        val before = catalog.selected(fixture.tools + catalog.definition)
        assertEquals(GitHubAuthorizedCatalog.TOOL, GitHubStatusRequest.nextCall(before, receipts, NOW, epoch, acceptedRepository = REPOSITORY)?.name)

        val required = requireNotNull(session(fixture).requiredToolAction { fixture.tools })
        assertEquals(JsonPrimitive("checks"), required.arguments["action"])
        assertEquals(JsonPrimitive(HEAD), required.arguments["commit_sha"])
        assertAdmitted(fixture, catalog, required)
        assertEquals(receipts, fixture.book.snapshot().first)
    }

    @Test fun laterCheckPageRestoresItsDisplacedProjectionWithTheExistingSchemaBudget() = runBlocking {
        val fixture = fixture()
        val checks = buildJsonObject {
            put("commit_sha", HEAD)
            put("page", 1)
            put("per_page", 100)
            put("has_more", true)
            put("checks", 101)
            put("statuses", 0)
            put(
                "check_details",
                buildJsonObject {
                    put("total_count", 101)
                    put(
                        "check_runs",
                        JsonArray(
                            List(100) { index ->
                                buildJsonObject {
                                    put("id", index + 1)
                                    put("head_sha", HEAD)
                                    put("status", "completed")
                                    put("conclusion", "success")
                                }
                            }
                        )
                    )
                }
            )
            put("status_details", json("""{"total_count":0,"statuses":[]}"""))
        }
        observe(fixture.book, "checks", checks, json("""{"commit_sha":"$HEAD","page":1}"""))
        observe(fixture.book, "list", json("""{"pull_requests":[],"has_more":false}"""), json("""{"state":"open"}"""), "github_pr")
        observe(fixture.book, "commits", json("""{"commit_sha":"$HEAD","items":[]}"""), json("""{"commit_sha":"$HEAD","per_page":5}"""))
        val catalog = ProgressiveToolCatalog(fixture.tools, "status", githubMode = true, contextCeilingTokens = 5632)
        val context = fixture.tools.single { it.name == "github_context" }
        requireNotNull(catalog.admitRecoveryAction(context, "commits"))

        val required = requireNotNull(session(fixture).requiredToolAction { fixture.tools })
        assertEquals(JsonPrimitive("checks"), required.arguments["action"])
        assertEquals(JsonPrimitive(2), required.arguments["page"])
        assertEquals(JsonPrimitive(HEAD), required.arguments["commit_sha"])
        assertAdmitted(fixture, catalog, required)
        assertEquals(4, fixture.book.snapshot().first.size)
    }

    @Test fun disabledMissingContractAndExhaustedTasksCannotEnumerateTheCatalog() = runBlocking {
        val fixture = fixture()
        assertNull(session(fixture, disabled = true).requiredToolAction { error("Disabled tools cannot be admitted") })
        assertNull(session(fixture, remaining = 0).requiredToolAction { error("No remaining acquisition allowance") })
        assertNull(session(fixture(accepted = false)).requiredToolAction { error("No accepted status contract") })
        assertNull(session(fixture, verificationOnly = true).requiredToolAction { error("Verification cannot acquire a read") })
    }

    @Test fun removedHiddenAmbiguousAndChangedSchemasCannotRestoreAnOldRead() = runBlocking {
        val fixture = fixture()
        val context = fixture.tools.single { it.name == "github_context" }
        val changed = context.copy(inputSchema = json("""{"type":"object","properties":{"action":{"const":"unavailable"}},"required":["action"],"additionalProperties":false}"""))
        val untrusted = GitHubOperationTool.definition("github_context", "github_context__foreign")
        for (current in listOf(emptyList(), listOf(context.copy(modelVisible = false)), listOf(changed), listOf(context, context), listOf(untrusted))) {
            assertNull(session(fixture).requiredToolAction { current })
        }
    }

    @Test fun anUnsettledWriteBlocksNativeStatusAdmission() = runBlocking {
        val fixture = fixture()
        fixture.book.observe(
            ProviderEvent.ToolCall("unknown-write", "github_write", json("""{"action":"commit"}""")),
            AgentToolResult("unknown-write", ToolResultContent.Text("Response lost"), true, errorCode = "TIMEOUT_OUTCOME_UNKNOWN", dispatched = true)
        )
        assertNull(session(fixture).requiredToolAction { error("Reconcile the existing write before catalog admission") })
    }

    private suspend fun assertAdmitted(fixture: Fixture, catalog: ProgressiveToolCatalog, required: ProviderEvent.ToolCall) {
        assertNotEquals(GitHubAuthorizedCatalog.TOOL, required.name)
        val original = fixture.tools.single { it.name == required.name }
        val action = (required.arguments.getValue("action") as JsonPrimitive).content
        val projected = requireNotNull(catalog.admitRecoveryAction(original, action))
        val fitted = catalog.selected(fixture.tools + catalog.definition)
        assertEquals(projected, fitted.single { it.name == required.name })
        assertEquals(projected, GitHubActionSchema.authorized(original, projected))
        assertTrue(ToolArgumentValidator.errors(required.arguments, projected.inputSchema).isEmpty())
        assertTrue(fitted.filter { it.name != catalog.definition.name }.sumOf { ProgressiveToolCatalog.schemaTokens(it) } <= ProgressiveToolCatalog.SCHEMA_TOKEN_ALLOWANCE)
        val (receipts, epoch) = fixture.book.snapshot()
        assertEquals(required, GitHubStatusRequest.nextCall(fitted, receipts, NOW, epoch, acceptedRepository = REPOSITORY, remainingCalls = 24))
        assertTrue(catalog.selected(listOf(catalog.definition)).none { it.name == required.name })
    }

    private data class Fixture(val book: GitHubEvidenceBook, val tools: List<AgentToolDefinition>)

    private suspend fun fixture(accepted: Boolean = true): Fixture {
        val tools = listOf("github_context", "github_pr", "github_write").map { GitHubOperationTool.definition(it) }
        val book = GitHubEvidenceBook("status-admission", REPOSITORY, "main", tools.mapTo(mutableSetOf()) { it.name }, now = { NOW }, runtimeIdentity = { buildJsonObject {} })
        if (accepted) book.retainTaskContract("status", 1, tools, 32, acceptedHeadSha = HEAD)
        observe(book, "status", json("""{"repository":{"full_name":"$REPOSITORY"},"branch":"main","commit_sha":"$HEAD","latest_workflow":{"head_sha":"$HEAD","head_branch":"main","status":"completed","conclusion":"success"}}"""))
        return Fixture(book, tools)
    }

    private suspend fun observe(book: GitHubEvidenceBook, action: String, data: JsonObject, arguments: JsonObject = JsonObject(emptyMap()), tool: String = "github_context") {
        val call = ProviderEvent.ToolCall(action, tool, JsonObject(arguments + ("action" to JsonPrimitive(action))))
        book.observe(call, AgentToolResult(action, ToolResultContent.Json(buildJsonObject { put("data", data) }), false))
    }

    private fun session(fixture: Fixture, remaining: Int = 24, disabled: Boolean = false, verificationOnly: Boolean = false) = GitHubVerifiedSession(
        object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("Schema admission must not invoke a model")
        },
        fixture.book, "status", { 8192 }, { error("Schema admission must not extract claims") }, {}, {},
        now = { NOW }, authorizedTools = fixture.tools, remainingToolCalls = { remaining }, executionCallLimit = 32,
        verificationOnlyRequested = verificationOnly, toolsExplicitlyDisabled = disabled
    )

    private fun json(value: String) = Json.parseToJsonElement(value) as JsonObject

    private companion object {
        const val NOW = 1_000_000L
        const val REPOSITORY = "owner/repo"
        val HEAD = "a".repeat(40)
    }
}
