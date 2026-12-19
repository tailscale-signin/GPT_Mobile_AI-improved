package dev.chungjungsoo.gptmobile.data.github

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
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubPinnedCheckInventoryTest {
    private val head = "a".repeat(40)

    private fun page(number: Int, total: Int, sha: String = head, duplicate: Boolean = false): JsonObject = buildJsonObject {
        put("total_count", total)
        put(
            "check_runs",
            JsonArray(
                ((number - 1) * 100 until minOf(number * 100, total)).map { index ->
                    buildJsonObject {
                        put("id", if (duplicate && number > 1) 1 else index + 1)
                        put("head_sha", sha)
                        put("status", "completed")
                        put("conclusion", "skipped")
                    }
                }
            )
        )
    }

    @Test fun traversesAllPagesWithoutPromotingSkippedRuns() = runBlocking {
        val pages = mutableListOf<Int>()
        val result = GitHubPinnedCheckInventory.collect(head, 2) { number ->
            pages += number
            page(number, 1001)
        }
        assertEquals((1..11).toList(), pages)
        assertEquals(JsonPrimitive(true), result.evidence["complete"])
        assertEquals(JsonPrimitive(1001), result.evidence["observed"])
        assertEquals(JsonPrimitive(1001), result.evidence.getValue("outcomes").jsonObject["skipped"])
        assertEquals(JsonPrimitive(100), result.requestedPage?.get("check_runs")?.let { (it as JsonArray).size }?.let(::JsonPrimitive))
    }

    @Test fun changedDuplicateWrongHeadAndUnavailablePagesNeverComplete() = runBlocking {
        val changed = GitHubPinnedCheckInventory.collect(head, 1) { number -> page(number, if (number == 1) 101 else 102) }
        val duplicate = GitHubPinnedCheckInventory.collect(head, 1) { number -> page(number, 101, duplicate = true) }
        val wrongHead = GitHubPinnedCheckInventory.collect(head, 1) { number -> page(number, 101, if (number == 1) head else "b".repeat(40)) }
        val unavailable = GitHubPinnedCheckInventory.collect(head, 1) { number -> if (number == 1) page(number, 101) else error("unavailable") }
        for (result in listOf(changed, duplicate, wrongHead, unavailable)) {
            assertEquals(JsonPrimitive(false), result.evidence["complete"])
        }
        assertEquals(JsonPrimitive("TOTAL_CHANGED"), changed.evidence["state"])
        assertEquals(JsonPrimitive("READ_UNAVAILABLE"), unavailable.evidence["state"])
    }

    @Test fun aRejectedPageCannotInflateAnOtherwiseValidPartialInventory() = runBlocking {
        val result = GitHubPinnedCheckInventory.collect(head, 2) { number ->
            val data = page(number, 102)
            if (number == 1) {
                data
            } else {
                val rows = data.getValue("check_runs") as JsonArray
                JsonObject(data + ("check_runs" to JsonArray(listOf(rows.first(), rows.first()))))
            }
        }
        assertEquals(JsonPrimitive(false), result.evidence["complete"])
        assertEquals(JsonPrimitive(100), result.evidence["observed"])
        assertEquals(JsonPrimitive(100), result.evidence.getValue("outcomes").jsonObject["skipped"])
        assertEquals(null, result.requestedPage)
    }

    @Test fun malformedClassicProtectionCannotEstablishNoRequirements() {
        fun protection(data: String) = buildJsonObject {
            put("available", true)
            put("data", Json.parseToJsonElement(data))
        }
        assertFalse(GitHubStatusPolicyEvidence.completeClassicProtection(protection("{}")))
        assertFalse(GitHubStatusPolicyEvidence.completeClassicProtection(protection("""{"required_status_checks":{"contexts":[null]}}""")))
        assertFalse(GitHubStatusPolicyEvidence.completeClassicProtection(protection("""{"required_status_checks":{"checks":[{}]}}""")))
        assertTrue(GitHubStatusPolicyEvidence.completeClassicProtection(protection("""{"required_status_checks":null}""")))
        assertTrue(GitHubStatusPolicyEvidence.completeClassicProtection(protection("""{"required_status_checks":{"contexts":["build"]}}""")))
    }

    @Test fun branchPolicyDiscardsObservationsWhenTheHeadKeepsMoving() = runBlocking {
        var reads = 0
        val inspection = GitHubInspection { path ->
            when {
                path.endsWith("/protection") -> Json.parseToJsonElement("""{"required_status_checks":null}""")
                path.contains("/rules/branches/") -> JsonArray(emptyList())
                else -> {
                    reads++
                    buildJsonObject {
                        put("name", "main")
                        put("commit", buildJsonObject { put("sha", ('a'.code + reads - 1).toChar().toString().repeat(40)) })
                    }
                }
            }
        }
        val result = inspection.execute("branch_context", "/repos/o/r", buildJsonObject { put("branch", "main") }, 1)
        assertEquals(JsonPrimitive("CHANGED_DURING_COLLECTION"), result["revision_state"])
        assertEquals(JsonPrimitive(false), result.getValue("policy").jsonObject["required_checks_complete"])
        assertFalse("protection" in result)
        assertFalse("rules" in result)
    }
}
