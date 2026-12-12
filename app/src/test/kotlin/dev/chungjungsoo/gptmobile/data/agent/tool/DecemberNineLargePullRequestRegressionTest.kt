package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.github.GitHubPullFileInventory
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic reproduction of the December 9 large-PR pagination incidents. */
class DecemberNineLargePullRequestRegressionTest {
    @Test fun restCeilingRetainsObservedFilesWithoutInventingCompleteReview() {
        val inventory = GitHubPullFileInventory()
        val boundary = GitHubPaginationBoundary()
        val base = "a".repeat(40)
        val head = "b".repeat(40)
        val total = 4156
        val pageSize = 100
        for (page in 1..30) {
            val files = JsonArray(
                (1..pageSize).map { row ->
                    buildJsonObject { put("filename", "synthetic/file-${(page - 1) * pageSize + row}.kt") }
                }
            )
            val coverage = inventory.observe("fixture/repository", 2651, base, head, total, pageSize, page, files, false)
            val args = buildJsonObject {
                put("action", "pr_context")
                put("pull_number", 2651)
                put("page", page)
                put("per_page", pageSize)
            }
            val result = buildJsonObject {
                put("base_sha", base)
                put("head_sha", head)
                put("files_included", true)
                put("files_total", total)
                put("files_returned", pageSize)
                put("effective_per_page", pageSize)
                put("files", files)
                put("has_more", coverage.getValue("has_more"))
                put("changed_file_coverage", coverage)
            }
            val assessed = boundary.assessPage("github_pr", args, result)
            assertFalse(GitHubPullFileInventory.provesComplete(result, total))
            if (page < 30) {
                assertNull(assessed.errorCode)
                assertEquals(JsonPrimitive(true), coverage["has_more"])
            } else {
                assertEquals(JsonPrimitive(3000), coverage["observed_unique"])
                assertEquals(JsonPrimitive(1156), coverage["outside_rest_limit"])
                assertEquals(JsonPrimitive("GITHUB_PR_FILE_LIMIT"), coverage["reason"])
                assertEquals("GITHUB_PAGINATION_INCOMPLETE", assessed.errorCode)
                assertEquals(JsonPrimitive(false), assessed.data["complete"])
                assertEquals(JsonPrimitive(false), assessed.data["has_more"])
                assertEquals(files, assessed.data["files"])
                assertFalse(assessed.data.containsKey("files_continuation"))
                assertTrue((assessed.data["message"] as JsonPrimitive).content.contains("Gateway mirror"))
            }
        }
    }

    @Test fun outOfOrderCappedInventoryRecoversReachableGapBeforeReportingRestCeiling() {
        val inventory = GitHubPullFileInventory()
        val boundary = GitHubPaginationBoundary()
        val base = "a".repeat(40)
        val head = "b".repeat(40)
        val total = 4156
        val pageSize = 70
        fun read(page: Int): Pair<JsonObject, GitHubPaginationBoundary.Assessment> {
            val start = (page - 1) * pageSize + 1
            val end = minOf(page * pageSize, GitHubPullFileInventory.REST_LIMIT)
            val files = JsonArray(
                (start..end).map { row ->
                    buildJsonObject { put("filename", "synthetic/file-$row.kt") }
                }
            )
            val coverage = inventory.observe("fixture/repository", 2651, base, head, total, pageSize, page, files, false)
            val args = buildJsonObject {
                put("action", "pr_context")
                put("pull_number", 2651)
                put("page", page)
                put("per_page", pageSize)
            }
            val result = buildJsonObject {
                put("base_sha", base)
                put("head_sha", head)
                put("files_included", true)
                put("files_total", total)
                put("files_returned", files.size)
                put("effective_per_page", pageSize)
                put("files", files)
                put("has_more", coverage.getValue("has_more"))
                put("changed_file_coverage", coverage)
            }
            return coverage to boundary.assessPage("github_pr", args, result)
        }
        for (page in 1..42) {
            if (page != 7) assertNull(read(page).second.errorCode)
        }
        val (partial, assessment) = read(43)
        assertEquals(JsonPrimitive("MISSING_PR_FILE_PAGES"), partial["reason"])
        assertEquals(JsonPrimitive(7), partial["first_unobserved_page"])
        assertEquals(JsonPrimitive(2930), partial["observed_unique"])
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", assessment.errorCode)
        val gap = (assessment.data["pagination_progress"] as JsonObject).getValue("first_unobserved_page")
        val original = buildJsonObject {
            put("action", "context")
            put("pull_number", 2651)
        }
        val repair = requireNotNull(GitHubPullFileInventory.recoveryArguments(original, assessment.data, gap))
        assertEquals(JsonPrimitive(7), repair["page"])
        assertEquals(JsonPrimitive(base), repair["expected_base_sha"])
        assertEquals(JsonPrimitive(head), repair["expected_head_sha"])
        assertNull(GitHubPullFileInventory.recoveryArguments(original, assessment.data, JsonPrimitive(44)))
        val (capped, finalAssessment) = read(7)
        assertEquals(JsonPrimitive("GITHUB_PR_FILE_LIMIT"), capped["reason"])
        assertEquals(JsonPrimitive(3000), capped["observed_unique"])
        assertEquals(JsonPrimitive(1156), capped["outside_rest_limit"])
        assertFalse(capped.containsKey("first_unobserved_page"))
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", finalAssessment.errorCode)
        assertFalse(GitHubPullFileInventory.provesComplete(finalAssessment.data, total))
    }

    @Test fun metadataOnlyContextRemainsUsableWhenFileInventoryIsTooLarge() {
        val args = buildJsonObject {
            put("action", "pr_context")
            put("pull_number", 2651)
            put("include_files", false)
        }
        val result = buildJsonObject {
            put("files_total", 4156)
            put("files_included", false)
            put("files", JsonArray(emptyList()))
            put("has_more", false)
            put("pull_request", buildJsonObject { put("number", 2651) })
        }
        val assessment = GitHubPaginationBoundary().assessPage("github_pr", args, result)
        assertNull(assessment.errorCode)
        assertEquals(result, assessment.data)
        assertFalse(assessment.data.containsKey("pagination_progress"))
        assertFalse(GitHubPullFileInventory.provesComplete(result, 4156))
    }
}
