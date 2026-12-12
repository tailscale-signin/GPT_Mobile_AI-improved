package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.PhoneIndexInterruption
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RepositoryGraphSummaryReceiptTest {
    private val scope = GitHubConversationContext("connection", "owner", "repo", "main", "a".repeat(40), "profile")

    @Test fun bothGraphRoutesRetainLocalScopeAndCapturedStructuralFacts() = runTest {
        for (route in listOf("phone", "gateway")) {
            val source = buildJsonObject {
                put(
                    "graph",
                    buildJsonObject {
                        put("repository", "owner/repo")
                        put("commit_sha", scope.commitSha)
                        put("tree_sha", "b".repeat(40))
                        put("coverage_complete", false)
                    }
                )
                put("prepared_through", 12)
                put("has_more", true)
                put("index_cursor", "issued-next-batch")
            }
            val tool = RepositoryGraphTool("repository_graph__selected", repositoryScope = scope, accountIdentity = "current-account", query = { source })
            val result = tool.execute(
                "status-$route",
                buildJsonObject {
                    put("action", "status")
                    put("map_source", route)
                }
            )
            assertFalse(result.isError)
            assertEquals(source, (result.content as ToolResultContent.Json).value)
            val receipt = requireNotNull(result.executionReceipt)
            assertEquals(JsonPrimitive("gptmobile.repository-graph.v1"), receipt["schema"])
            assertEquals(JsonPrimitive("status-$route"), receipt["call_id"])
            assertEquals(JsonPrimitive("COMPLETED"), receipt["phase"])
            assertEquals(JsonPrimitive(scope.commitSha), receipt["source_head_sha"])
            assertEquals(JsonPrimitive("owner/repo"), receipt["repository_scope"])
            assertEquals(JsonPrimitive(PhoneIndexInterruption.scopeHash(scope, "current-account")), receipt["scope_hash"])
            val summary = receipt.getValue("semantic_summary").jsonObject
            assertEquals(JsonPrimitive(scope.commitSha), summary["commit_sha"])
            assertEquals(JsonPrimitive(false), summary["coverage_complete"])
            assertEquals(JsonPrimitive("issued-next-batch"), summary["index_cursor"])
            assertEquals(JsonPrimitive("CAPTURED_OBSERVATION"), summary["freshness"])
            assertTrue(((summary["captured_at_epoch_ms"] as? JsonPrimitive)?.longOrNull ?: 0) > 0)
            assertEquals(JsonPrimitive(false), summary["source_read_verified"])
        }
    }

    @Test fun aSuccessfulStatusDoesNotReclassifyAnEarlierUnknownIndexOutcome() = runTest {
        val tool = RepositoryGraphTool("repository_graph__selected", repositoryScope = scope, accountIdentity = "current-account", query = {
            buildJsonObject {
                put("commit_sha", scope.commitSha)
                put("index_checkpoint", buildJsonObject { put("index_outcome_unknown", true) })
            }
        })
        val result = tool.execute(
            "observe-index",
            buildJsonObject {
                put("action", "status")
                put("map_source", "gateway")
            }
        )
        val receipt = requireNotNull(result.executionReceipt)
        assertEquals(JsonPrimitive(true), receipt["index_outcome_unknown"])
        assertEquals(JsonPrimitive("RECONCILE_OUTCOME"), receipt["recovery_action"])
        assertEquals(JsonPrimitive(true), receipt.getValue("semantic_summary").jsonObject["index_outcome_unknown"])
        assertNull(receipt["confirmed_index_attempt_hash"])
    }

    @Test fun unboundAdaptersCannotMintAnAccountOrRevisionScope() = runTest {
        val tool = RepositoryGraphTool("repository_graph__selected", query = { buildJsonObject { put("status", "READY") } })
        val result = tool.execute("unbound", buildJsonObject { put("action", "status") })
        val receipt: JsonObject = requireNotNull(result.executionReceipt)
        assertNull(receipt["scope_hash"])
        assertNull(receipt["repository_scope"])
        assertNull(receipt["source_head_sha"])
        assertTrue(receipt["semantic_summary"] is JsonObject)
    }
}
