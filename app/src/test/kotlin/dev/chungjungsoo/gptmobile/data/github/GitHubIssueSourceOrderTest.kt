package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubIssueSourceOrderTest {
    @Test fun oneLongBatchCannotStarveAnotherReportOrDuplicateLookupWork() {
        val first = listOf("TOOL_ERROR", "TOOL_ERROR", "SOURCE_UNAVAILABLE", "NETWORK_TIMEOUT")
        val other = listOf("JVM_CRASH", "NETWORK_TIMEOUT")
        val codes = GitHubIssueSourceOrder.interleave(listOf(first, emptyList(), other, first))
        assertEquals(listOf("TOOL_ERROR", "JVM_CRASH", "SOURCE_UNAVAILABLE", "NETWORK_TIMEOUT"), codes.toList())
        assertTrue(GitHubIssueSourceOrder.interleave(emptyList()).isEmpty())
    }

    @Test fun everyIssueRemainsReachableAfterEarlierSignalsAreExhausted() {
        val groups = List(256) { issue -> List(13) { code -> "CODE_${issue}_$code" } }
        val order = GitHubIssueSourceOrder.interleave(groups)
        assertEquals(groups.map { it.first() }, order.take(groups.size))
        assertEquals(256 * 13, order.size)
        assertEquals("CODE_255_12", order.last())
    }

    @Test fun firstLookupsPrecedeEmptyPageContinuationsAndTiesRetainCaseOrder() {
        val order = linkedSetOf("A", "B", "C", "D", "E")
        fun attempts(count: Int) = (1..count).associate { it.toString() to JsonObject(emptyMap()) }
        val pages = mapOf("A" to attempts(3), "C" to attempts(1), "D" to attempts(1))
        assertEquals(listOf("B", "E", "C", "D", "A"), GitHubIssueSourceOrder.lookups(order, pages, allowPaging = true))
        assertEquals(listOf("B", "E"), GitHubIssueSourceOrder.lookups(order, pages, allowPaging = false))
        assertEquals(order.toList(), GitHubIssueSourceOrder.lookups(order, emptyMap(), allowPaging = true))
        assertTrue(GitHubIssueSourceOrder.lookups(pages.keys, pages, allowPaging = false).isEmpty())
    }

    @Test fun onlyAnUnambiguousHistoricalObservationReleasesTheCurrentLookup() {
        val prior = "a".repeat(40)
        val current = "b".repeat(40)
        val row = buildJsonObject {
            put("source_head_sha", prior)
            put("arguments", buildJsonObject { put("commit_sha", prior) })
            put("success", true)
            put("trusted", true)
        }
        assertFalse(GitHubIssueSourceOrder.appliesToRevision(row, current))
        assertTrue(GitHubIssueSourceOrder.appliesToRevision(row, prior.uppercase()))
        for ((key, value) in mapOf(
            "trusted" to JsonPrimitive(false),
            "success" to JsonPrimitive(false),
            "verification_eligible" to JsonPrimitive(false),
            "remote_mutation" to JsonPrimitive(true),
            "requires_reconciliation" to JsonPrimitive(true),
            "source_head_sha" to JsonPrimitive(current),
            "arguments" to JsonPrimitive("invalid")
        )) {
            assertTrue(key, GitHubIssueSourceOrder.appliesToRevision(JsonObject(row + (key to value)), current))
        }
    }
}
