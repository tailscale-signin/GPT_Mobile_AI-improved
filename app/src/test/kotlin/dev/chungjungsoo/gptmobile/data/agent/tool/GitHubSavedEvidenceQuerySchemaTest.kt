package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSavedEvidenceQuerySchemaTest {
    @Test fun actionLevelContractsKeepTheQueryWithoutAcceptingRemoteSelectors() {
        val query = json("""{"view_cursor":"issued:0:8192","view_query":{"path":"/items","count_only":true}}""")
        for ((operation, action) in listOf("github_ci" to "runs", "github_pr" to "context", "github_issue" to "list", "github_context" to "checks")) {
            val original = GitHubOperationTool.definition(operation)
            val projected = requireNotNull(GitHubActionSchema.project(original, action))
            assertTrue(operation, ToolArgumentValidator.errors(query, projected.inputSchema).isEmpty())
            assertTrue(operation, ToolArgumentValidator.errors(JsonObject(query + ("action" to JsonPrimitive(action))), projected.inputSchema).isNotEmpty())
            assertTrue(operation, ToolArgumentValidator.errors(query, GitHubActionSchema.compactRead(original).inputSchema).isEmpty())
            assertTrue(operation, GitHubActionSchema.authorized(original, projected) == projected)
        }
    }

    @Test fun everyDeclaredReadFamilyAdmitsCursorWithTypedQueryAndRejectsRemoteMixtures() {
        val valid = json("""{"view_cursor":"issued:0:8192","view_query":{"path":"/items","where":{"/id":8},"select":["/id"],"limit":1}}""")
        for (operation in listOf("github_context", "github_context_inspect", "github_pr", "github_pr_inspect", "github_issue", "github_ci", "github_read", "github_search")) {
            val schema = GitHubOperationTool.definition(operation).inputSchema
            assertTrue(operation, ToolArgumentValidator.errors(valid, schema).isEmpty())
            assertTrue(operation, ToolArgumentValidator.errors(JsonObject(valid + ("page" to JsonPrimitive(2))), schema).isNotEmpty())
            assertTrue(operation, ToolArgumentValidator.errors(JsonObject(valid + ("owner" to JsonPrimitive("owner"))), schema).isNotEmpty())
            assertTrue(operation, ToolArgumentValidator.errors(JsonObject(valid - "view_cursor"), schema).isNotEmpty())
        }
        for (operation in listOf("github_write", "github_commit", "github_release", "github_repository", "github_watch_checks")) {
            assertTrue(operation, ToolArgumentValidator.errors(valid, GitHubOperationTool.definition(operation).inputSchema).isNotEmpty())
        }
    }

    @Test fun schemaRejectsObjectFiltersDuplicatePointersAndWrongScalarTypes() {
        val schema = GitHubOperationTool.definition("github_ci").inputSchema
        for (query in listOf(
            """{"path":"","where":{"/id":{}}}""",
            """{"path":"","where":{"/id":[]}}""",
            """{"path":"","select":["/id","/id"]}""",
            """{"path":"","limit":"1"}""",
            """{"path":"","count_only":"true"}""",
            """{"path":"","count_only":true,"unknown":0}"""
        )) {
            assertTrue(query, ToolArgumentValidator.errors(json("""{"view_cursor":"issued:0:8192","view_query":$query}"""), schema).isNotEmpty())
        }
        assertTrue(ToolArgumentValidator.errors(json("""{"view_cursor":"issued:0:8192","view_query":{"path":"","where":{"/value":null},"count_only":true}}"""), schema).isEmpty())
    }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
}
