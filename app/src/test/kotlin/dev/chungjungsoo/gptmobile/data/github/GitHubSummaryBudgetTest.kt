package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSummaryBudgetTest {
    @Test fun repeatedSummaryProseCannotDisplaceThreeUsefulPaths() {
        val paths = JsonArray(
            listOf("GitHubSelfTestReads", "GitHubPaginationConformance", "GitHubSelfTestPrerequisites").map { name ->
                buildJsonObject {
                    put("path", "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/$name.kt")
                    put("sha", "b".repeat(40))
                    put("pointer", "/data/items/$name")
                }
            }
        )
        val facts = buildJsonObject {
            put("schema", "github.semantic-summary.v1")
            put("operation", "github_search")
            put("commit_sha", "a".repeat(40))
            put("source_result_sha256", "c".repeat(64))
            put(
                "search_identity",
                buildJsonObject {
                    put("mode", "paths")
                    put("query", "GitHub")
                }
            )
            put("search_complete", false)
            put("source_read_verified", false)
            put("paths_observed", 3)
            put("path_preview_complete", true)
            put("path_observations", paths)
        }
        val summary = JsonObject(facts + ("scope" to JsonPrimitive("Captured observations only; task completion and required-check policy are independently verified.")))
        val allowance = JsonObject(facts + ("summary_truncated" to JsonPrimitive(true))).toString().length
        val bounded = GitHubSemanticSummary.bounded(summary, allowance)
        assertTrue(bounded.toString().length <= allowance)
        assertEquals(paths, bounded["path_observations"])
        assertEquals(JsonPrimitive(true), bounded["path_preview_complete"])
        assertEquals(facts["source_result_sha256"], bounded["source_result_sha256"])
        assertEquals(facts["search_identity"], bounded["search_identity"])
        assertEquals(JsonPrimitive(false), bounded["search_complete"])
        assertEquals(JsonPrimitive(false), bounded["source_read_verified"])
    }

    @Test fun smallGraphKeepsThreePathsBeforeRepeatedScopeProse() {
        val source = graphSource(3)
        val summary = RepositoryGraphSummary.from(buildJsonObject { put("action", "symbols") }, source, 1234)
        assertTrue(summary.toString().length <= 1200)
        assertEquals(3, summary.getValue("path_observations").jsonArray.size)
        assertEquals(JsonPrimitive(3), summary["paths_observed"])
        assertEquals(JsonPrimitive(true), summary["path_preview_complete"])
        assertEquals(JsonPrimitive(false), summary["source_read_verified"])
        assertEquals(JsonPrimitive(false), summary["coverage_complete"])
        assertEquals(JsonPrimitive("a".repeat(40)), summary["commit_sha"])
        assertEquals(JsonPrimitive(GitHubEvidenceBook.digest(source.toString())), summary["source_result_sha256"])
    }

    @Test fun metadataOmissionDoesNotMakeAnIntactGraphPathPreviewIncomplete() {
        val summary = RepositoryGraphSummary.from(buildJsonObject { put("action", "symbols") }, graphSource(1), 1234)
        assertTrue(summary.toString().length <= 1200)
        assertEquals(JsonPrimitive(true), summary["summary_truncated"])
        assertEquals(1, summary.getValue("path_observations").jsonArray.size)
        assertEquals(JsonPrimitive(true), summary["path_preview_complete"])
        assertEquals(JsonPrimitive(false), summary["source_read_verified"])
    }

    @Test fun aReducedGraphPreviewCannotClaimAllObservedPathsAreVisible() {
        val summary = RepositoryGraphSummary.from(buildJsonObject { put("action", "symbols") }, graphSource(12), 1234)
        assertTrue(summary.toString().length <= 1200)
        assertEquals(JsonPrimitive(12), summary["paths_observed"])
        assertTrue(summary.getValue("path_observations").jsonArray.size < 12)
        assertEquals(JsonPrimitive(false), summary["path_preview_complete"])
        assertFalse(summary["source_read_verified"] == JsonPrimitive(true))
    }

    private fun graphSource(count: Int) = buildJsonObject {
        put("commit_sha", "a".repeat(40))
        put("repository", "owner/repository")
        put("coverage_complete", false)
        put("has_more", false)
        put("analysis_kind", "retained_structure")
        put("compiler_resolution", "unverified ".repeat(30))
        put("coverage_scope", "incremental ".repeat(25))
        put(
            "nodes",
            JsonArray(
                (1..count).map { index ->
                    buildJsonObject {
                        put("path", "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReader$index.kt")
                        put("blob_sha", "b".repeat(40))
                        put("start_line", 40)
                        put("end_line", 90)
                    }
                }
            )
        )
    }
}
