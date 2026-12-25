package dev.chungjungsoo.gptmobile.data.permissions

import dev.chungjungsoo.gptmobile.data.github.RepositoryGraphOperationCatalog
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RepositoryGraphReplayClassificationTest {
    @Test fun everyGraphActionHasOneReplayMeaningAcrossNativeAndSelectedConnectionForms() {
        for (operation in RepositoryGraphOperationCatalog.operations) {
            val arguments = buildJsonObject { put("action", operation.action) }
            val forms = listOf(
                "repository_graph" to arguments,
                "repository_graph__selected" to arguments,
                "github" to JsonObject(arguments + mapOf("action" to JsonPrimitive("repository_graph"), "graph_action" to JsonPrimitive(operation.action)))
            )
            for ((tool, args) in forms) {
                assertEquals("$tool:${operation.action}", operation.replayableRead, GitHubAuthorizationBoundary.isReplayableRead(tool, args))
                assertEquals(operation.effect == RepositoryGraphOperationCatalog.Effect.INDEX_PREPARATION, GitHubAuthorizationBoundary.isLocalGraphIndexing(tool, args))
            }
        }
        assertFalse(GitHubAuthorizationBoundary.isReplayableRead("repository_graph", buildJsonObject { put("action", "task_context_bundle_extra") }))
        assertFalse(GitHubAuthorizationBoundary.isReplayableRead("repository_graph", buildJsonObject { put("action", true) }))
    }
}
