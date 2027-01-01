package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubLatestPullSelectionTest {
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject

    private fun pull(number: Int, created: String, updated: String = created, branch: String = "installed-app", base: String = "main") =
        json("""{"number":$number,"state":"open","created_at":"$created","updated_at":"$updated","head":{"ref":"$branch"},"base":{"ref":"$base"}}""")

    private val older = pull(4398, "2026-12-30T06:20:18Z", "2027-01-01T10:00:00Z")
    private val newer = pull(4432, "2026-12-31T17:21:39Z", "2027-01-01T09:00:00Z", "fix/gateway")

    private fun inventory(vararg rows: JsonObject) = JsonObject(
        mapOf("pull_requests" to JsonArray(rows.toList()), "has_more" to JsonPrimitive(false), "complete" to JsonPrimitive(true), "total_count" to JsonPrimitive(rows.size))
    )

    private fun selected(result: JsonObject): Int? = GitHubReviewComparison.latestOpenPullNumber(result, result["pull_requests"] as JsonArray)

    @Test fun newestCreationWinsEvenWhenTheInstalledBranchWasUpdatedLater() {
        assertEquals(4432, selected(inventory(older, newer)))
        assertEquals(4432, selected(inventory(newer, older)))
    }

    @Test fun newerUnrelatedPrWinsOverAnOlderStackedPr() {
        val stacked = pull(4400, "2026-12-31T12:00:00Z", "2027-01-01T11:00:00Z", "feature/stacked", "installed-app")
        assertEquals(4432, selected(inventory(stacked, newer, older)))
    }

    @Test fun updateTimeIsNotRequiredToSelectTheNewestCreation() {
        assertEquals(4432, selected(inventory(JsonObject(older - "updated_at"), JsonObject(newer - "updated_at"))))
    }

    @Test fun ambiguousOrUnverifiableCreationOrderNeedsAnExplicitTarget() {
        val tie = pull(4500, "2026-12-31T17:21:39Z", branch = "another")
        assertNull(selected(inventory(newer, tie)))
        assertNull(selected(inventory(older, JsonObject(newer - "created_at"))))
        assertNull(selected(inventory(older, JsonObject(newer + ("created_at" to JsonPrimitive("unknown"))))))
        assertNull(selected(inventory(newer, newer)))
    }

    @Test fun partialOrInconsistentInventoriesCannotSelectTheLatestPr() {
        val complete = inventory(older, newer)
        for (change in listOf(
            "has_more" to JsonPrimitive(true),
            "complete" to JsonPrimitive(false),
            "pagination_inconsistent" to JsonPrimitive(true),
            "total_count" to JsonPrimitive(3)
        )) {
            assertNull(change.first, selected(JsonObject(complete + change)))
        }
        assertNull(selected(inventory(older, JsonObject(newer + ("state" to JsonPrimitive("closed"))))))
    }

    @Test fun aSingleLegacyRowRemainsAUsableUnambiguousSelection() {
        assertEquals(4432, selected(inventory(json("""{"number":4432,"state":"open"}"""))))
        assertNull(selected(inventory()))
    }

    @Test fun explanationRetainsWhenTheTargetWasSelected() {
        val reason = GitHubReviewComparison.latestSelectionReason()
        assertTrue(reason, reason.contains("newest created open pull request"))
        assertTrue(reason, reason.contains("when this task selected its target"))
    }
}
