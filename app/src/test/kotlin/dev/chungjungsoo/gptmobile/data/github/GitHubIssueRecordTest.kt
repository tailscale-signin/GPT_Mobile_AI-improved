package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class GitHubIssueRecordTest {
    private val raw = Json.parseToJsonElement(
        """{"url":"https://api.github.com/repos/o/r/issues/7","repository_url":"https://api.github.com/repos/o/r","labels_url":"https://api.github.com/x{/name}",
        "html_url":"https://github.com/o/r/issues/7","id":70,"node_id":"I_x","number":7,"title":"Crash on start",
        "user":{"login":"reporter","id":5,"type":"User","avatar_url":"https://avatars","followers_url":"https://api.github.com/f"},
        "labels":[{"id":1,"node_id":"L","url":"https://api.github.com/l","name":"bug","color":"red","description":null}],
        "state":"open","locked":false,"assignee":null,"assignees":[{"login":"dev","id":6,"type":"User","url":"https://api.github.com/u"}],
        "milestone":null,"comments":2,"updated_at":"2026-12-30T10:00:00Z","closed_at":null,"type":{"id":3,"name":"Bug","node_id":"T"},
        "body":"Error code: CHAT_FAILED","reactions":{"total_count":0},"state_reason":null,"sub_issues_summary":{"total":1}}"""
    ).jsonObject

    @Test fun theReportComesFirstAndNoFactIsLost() {
        val issue = GitHubIssueRecord.compact(raw)
        assertEquals(listOf("number", "title", "state", "state_reason", "body"), issue.keys.take(5))
        assertEquals(JsonPrimitive("Error code: CHAT_FAILED"), issue["body"])
        assertEquals(setOf("id", "login", "type"), issue.getValue("user").jsonObject.keys)
        assertEquals(JsonPrimitive("bug"), issue.getValue("labels").jsonArray.single().jsonObject["name"])
        assertEquals(JsonPrimitive("Bug"), issue.getValue("type").jsonObject["name"])
        for (kept in listOf("id", "html_url", "comments", "updated_at", "locked", "assignees", "sub_issues_summary")) assertEquals(kept, true, kept in issue)
        assertFalse(issue.toString(), issue.toString().contains("api.github.com") || issue.toString().contains("avatars"))
    }

    @Test fun anEmptyBodyAndAPullRequestStayRecognizable() {
        val issue = GitHubIssueRecord.compact(Json.parseToJsonElement("""{"number":7,"body":null,"pull_request":{"url":"https://api.github.com/p"}}""").jsonObject)
        assertEquals(JsonNull, issue["body"])
        assertEquals(true, "pull_request" in issue)
    }
}
