package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class GitHubVerificationCatalogTest {
    @Test fun equallyRelevantReceiptsWithLegacyTimestampsCanBeRankedTogether() {
        val catalog = Json.parseToJsonElement(
            """[
                {"tool":"a","id":"absent","facts":{"/name":"same"}},
                {"tool":"a","id":"recent","facts":{"/name":"same"},"observed_at_ms":1795350030546},
                {"tool":"a","id":"null","facts":{"/name":"same"},"observed_at_ms":null},
                {"tool":"a","id":"invalid","facts":{"/name":"same"},"observed_at_ms":{}},
                {"tool":"a","id":"older","facts":{"/name":"same"},"observed_at_ms":1},
                {"tool":"b","id":"distinct","facts":{},"observed_at_ms":1795350030547}
            ]"""
        ) as JsonArray
        val rows = GitHubVerificationCatalog.select(catalog, "inspect names")
        assertEquals(listOf("recent", "distinct", "older", "absent", "null", "invalid").map(::JsonPrimitive), rows.map { it["id"] })
    }

    private fun receipt(time: Long, refresh: Boolean = false): JsonObject {
        val previous = if (refresh) ""","repeat_reason":"MUTABLE_OBSERVATION_REFRESH","previous_attempt_ids":["old"]""" else ""
        return Json.parseToJsonElement(
            """{
                "tool":"github_pr__github_api","binding":"session","repository":"o/r","repository_role":"WRITE_DESTINATION","epoch":0,
                "arguments":{"action":"list","verify_live":true,"page":1},"observed_at_ms":$time,
                "trusted":true,"success":true,"verification_eligible":true,"immutable":false,
                "result":{"complete":true,"has_more":false,"pull_requests":[{"number":2651,"head":{"sha":"abc"}}]}$previous
            }"""
        ) as JsonObject
    }

    @Test fun explicitRefreshReplacesExpiredListOnlyInExtraction() {
        val ledger = mapOf("fresh" to receipt(208000, true), "old" to receipt(1000))
        assertEquals(setOf("fresh"), GitHubVerificationCatalog.currentReviewReceipts(ledger, 222000).keys)
        assertEquals(2, ledger.size)
        assertEquals(ledger, GitHubVerificationCatalog.currentReviewReceipts(ledger, 207999))
        assertEquals(ledger, GitHubVerificationCatalog.currentReviewReceipts(ledger, 400000))
    }

    @Test fun latestRefreshRetiresTheWholeUnchangedPredecessorChainWithoutRewritingHistory() {
        val old = receipt(1000)
        val middle = receipt(208000, true)
        val fresh = JsonObject(receipt(410000, true) + ("previous_attempt_ids" to JsonArray(listOf(JsonPrimitive("middle")))))
        val ledger = mapOf("old" to old, "middle" to middle, "fresh" to fresh)
        assertEquals(setOf("fresh"), GitHubVerificationCatalog.currentReviewReceipts(ledger, 420000).keys)
        assertEquals(3, ledger.size)
        val changed = Json.parseToJsonElement(middle.toString().replace("abc", "other")) as JsonObject
        val interrupted = ledger + ("middle" to changed)
        assertEquals(interrupted, GitHubVerificationCatalog.currentReviewReceipts(interrupted, 420000))
    }

    @Test fun changedOrIneligibleRefreshCannotDisplaceEvidence() {
        val fresh = receipt(208000, true)
        val variants = listOf(
            receipt(208000),
            JsonObject(fresh + ("epoch" to JsonPrimitive(1))),
            JsonObject(fresh + ("binding" to JsonPrimitive("other"))),
            JsonObject(fresh + ("repository" to JsonPrimitive("o/other"))),
            JsonObject(fresh + ("verification_eligible" to JsonPrimitive(false))),
            JsonObject(fresh + ("trusted" to JsonPrimitive(false))),
            JsonObject(fresh + ("success" to JsonPrimitive(false))),
            JsonObject(fresh + ("dispatched" to JsonPrimitive(false))),
            JsonObject(fresh + ("shared_result" to JsonPrimitive(true))),
            JsonObject(fresh + ("evidence_origin" to JsonPrimitive("CACHED"))),
            Json.parseToJsonElement(fresh.toString().replace("abc", "def")) as JsonObject,
            Json.parseToJsonElement(fresh.toString().replace("\"page\":1", "\"page\":2")) as JsonObject,
            Json.parseToJsonElement(fresh.toString().replace("\"complete\":true", "\"complete\":false")) as JsonObject
        )
        for (row in variants) {
            val ledger = mapOf("old" to receipt(1000), "new" to row)
            assertEquals(ledger, GitHubVerificationCatalog.currentReviewReceipts(ledger, 222000))
        }
    }

    @Test fun savedExtractionInvalidatesOnlyAffectedClaims() {
        fun affected(claim: String): Boolean {
            val batch = Json.parseToJsonElement("""{"claims":[$claim]}""") as JsonObject
            return GitHubVerificationCatalog.citesSuperseded(batch, setOf("old"))
        }
        assertEquals(true, affected("""{"kind":"fact","receipt_id":"old"}"""))
        assertEquals(true, affected("""{"kind":"recommendation","sources":[{"receipt_id":"old"}]}"""))
        assertEquals(false, affected("""{"kind":"fact","receipt_id":"fresh"}"""))
        assertEquals(false, affected("""{"kind":"not_measured","subject":"old"}"""))
    }

    @Test fun recommendationGuidanceIsScopedToItsBatch() {
        val recommendation = GitHubVerificationCatalog.claimSelection(listOf("Recommendations are clearly labeled and distinguish evidence from inference"))
        assertEquals(true, "kind=recommendation" in recommendation)
        assertEquals(false, "kind=recommendation" in GitHubVerificationCatalog.claimSelection(listOf("List pull requests")))
    }
}
