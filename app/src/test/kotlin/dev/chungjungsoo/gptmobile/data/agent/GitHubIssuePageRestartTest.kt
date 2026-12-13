package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubIssuePageRestartTest {
    private val request = Json.parseToJsonElement("""{"action":"list","owner":"selected-owner","repo":"selected-repo","state":"open","sort":"updated","direction":"asc","per_page":50,"page":4,"response_detail":"compact"}""").jsonObject

    @Test fun missingContinuationOffersFreshFirstPageWithExactRepositoryAndFilters() {
        val expected = JsonObject(request + mapOf("page" to JsonPrimitive(1), "verify_live" to JsonPrimitive(true)))
        assertEquals(expected, GitHubIssuePageRestart.proposal(request))
        assertEquals(JsonObject(expected - setOf("owner", "repo")), GitHubIssuePageRestart.proposal(JsonObject(request - setOf("owner", "repo"))))
        assertEquals(expected, GitHubIssuePageRestart.proposal(JsonObject(request + ("verify_live" to JsonPrimitive(false)))))
        assertEquals(JsonPrimitive(4), request["page"])
    }

    @Test fun opaqueContinuationsAndUnknownFieldsAreNeverDiscarded() {
        for (field in listOf("after", "view_cursor", "view_query", "index_cursor", "cursor", "next_cursor", "search_id", "unexpected")) {
            for (value in listOf(JsonNull, JsonPrimitive("issued"))) {
                assertNull(GitHubIssuePageRestart.proposal(JsonObject(request + (field to value))))
            }
        }
    }

    @Test fun partialOrInvalidRepositorySelectorsCannotBecomeCurrentWorkspaceReads() {
        assertNull(GitHubIssuePageRestart.proposal(JsonObject(request - "owner")))
        assertNull(GitHubIssuePageRestart.proposal(JsonObject(request - "repo")))
        for (field in listOf("owner", "repo")) {
            for (value in listOf(JsonNull, JsonPrimitive(2), JsonPrimitive(""), JsonPrimitive(" "))) {
                assertNull(GitHubIssuePageRestart.proposal(JsonObject(request + (field to value))))
            }
        }
    }

    @Test fun onlyLaterIntegerIssueListPagesCanReceiveAProposal() {
        for (page in listOf(JsonPrimitive(1), JsonPrimitive(0), JsonPrimitive(-1), JsonPrimitive("4"), JsonPrimitive(2.5), JsonNull)) {
            assertNull(GitHubIssuePageRestart.proposal(JsonObject(request + ("page" to page))))
        }
        assertNull(GitHubIssuePageRestart.proposal(JsonObject(request - "page")))
        for (action in listOf(JsonPrimitive("update"), JsonPrimitive("comments"), JsonPrimitive("LIST"), JsonNull)) {
            assertNull(GitHubIssuePageRestart.proposal(JsonObject(request + ("action" to action))))
        }
        assertNull(GitHubIssuePageRestart.proposal(JsonObject(request - "action")))
    }
}
