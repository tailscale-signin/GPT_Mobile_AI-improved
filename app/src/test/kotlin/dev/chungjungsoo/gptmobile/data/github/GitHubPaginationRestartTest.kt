package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubPaginationRestartTest {
    private fun json(value: String) = Json.parseToJsonElement(value) as JsonObject
    private val tool = "github_issue__selected"
    private val original = json("""{"action":"list","owner":"owner","repo":"project","state":"closed","sort":"updated","direction":"asc","page":3,"per_page":10,"after":"issue:v1:issued-token"}""")
    private val fresh = JsonObject((original - "after") + mapOf("page" to JsonPrimitive(1), "verify_live" to JsonPrimitive(true)))
    private val correction = json("""{"tool":"$tool","arguments":$fresh}""")
    private val execution = json(
        """{"schema":"github.pagination-restart.v2","call_id":"rejected-page","tool":"$tool","reason":"PAGINATION_CHECKPOINT_EXPIRED","dispatched":false,"source_arguments":$original,"restart_arguments":$fresh,"issued_cursor_sha256":"${GitHubRepositoryStateStore.digest("issue:v1:issued-token")}"}"""
    )
    private val body = json("""{"schema":"github.pagination-recovery.v1","reason":"PAGINATION_CHECKPOINT_EXPIRED","complete":false,"has_more":false,"traversal_state":"INCOMPLETE","correction_call":$correction}""")
    private fun receipt(execution: JsonObject = this.execution, body: JsonObject = this.body) = json(
        """{"trusted":true,"success":false,"dispatched":false,"error_code":"GITHUB_PAGINATION_INCOMPLETE","tool":"$tool","call_id":"rejected-page","binding":"task","repository":"owner/project","arguments":$original,"execution":$execution,"result":$body}"""
    )

    @Test fun expiredIssuedIssueCursorRetainsItsExactFreshQuery() {
        val before = receipt()
        assertEquals(correction, GitHubTestChecklist.remotePageRestart(before))
        assertEquals(original, before["arguments"])
        assertEquals(JsonPrimitive(false), before["success"])
        // An in-memory expiration has the same native proof but no restore schema.
        assertEquals(correction, GitHubTestChecklist.remotePageRestart(receipt(body = JsonObject(body - "schema"))))
    }

    @Test fun opaqueRestartRejectsMissingOrContradictoryNativeProof() {
        for (field in execution.keys) {
            assertNull(field, GitHubTestChecklist.remotePageRestart(receipt(JsonObject(execution - field))))
            assertNull(field, GitHubTestChecklist.remotePageRestart(receipt(JsonObject(execution + (field to JsonPrimitive("different"))))))
        }
        assertNull(GitHubTestChecklist.remotePageRestart(JsonObject(receipt() - "execution")))
        assertNull(GitHubTestChecklist.remotePageRestart(JsonObject(receipt() - "call_id")))
        assertNull(GitHubTestChecklist.remotePageRestart(receipt(body = JsonObject(body + ("reason" to JsonPrimitive("PAGINATION_CHECKPOINT_MALFORMED"))))))
        assertNull(GitHubTestChecklist.remotePageRestart(receipt(body = JsonObject(body + ("has_more" to JsonPrimitive(true))))))
    }

    @Test fun rejectedIssueRestartCannotChangeFiltersConnectionOrScope() {
        for ((key, value) in listOf(
            "owner" to JsonPrimitive("another"),
            "repo" to JsonPrimitive("another"),
            "state" to JsonPrimitive("open"),
            "per_page" to JsonPrimitive(100),
            "page" to JsonPrimitive(2),
            "verify_live" to JsonPrimitive(false),
            "after" to original.getValue("after")
        )) {
            val changed = JsonObject(correction + ("arguments" to JsonObject(fresh + (key to value))))
            assertNull(key, GitHubTestChecklist.remotePageRestart(receipt(body = JsonObject(body + ("correction_call" to changed)))))
        }
        val changedTool = JsonObject(correction + ("tool" to JsonPrimitive("github_issue__another")))
        assertNull(GitHubTestChecklist.remotePageRestart(receipt(body = JsonObject(body + ("correction_call" to changedTool)))))
        for ((key, value) in listOf(
            "trusted" to JsonPrimitive(false),
            "success" to JsonPrimitive(true),
            "dispatched" to JsonPrimitive(true),
            "verification_eligible" to JsonPrimitive(false),
            "repository_role" to JsonPrimitive("READ_SOURCE"),
            "shared_result" to JsonPrimitive(true),
            "source_observation_receipt_id" to JsonPrimitive("old-receipt"),
            "error_code" to JsonPrimitive("PERMISSION_DENIED")
        )) {
            assertNull(key, GitHubTestChecklist.remotePageRestart(JsonObject(receipt() + (key to value))))
        }
    }

    @Test fun numberedBranchAndRunFailuresRetainTheirExactRestart() {
        for ((name, action) in listOf("github_context__selected" to "branches", "github_ci__selected" to "runs")) {
            val request = json("""{"action":"$action","owner":"owner","repo":"project","page":7,"per_page":10}""")
            val args = JsonObject(request + mapOf("page" to JsonPrimitive(1), "verify_live" to JsonPrimitive(true)))
            val repair = json("""{"tool":"$name","arguments":$args}""")
            val failure = json("""{"trusted":true,"success":false,"dispatched":false,"error_code":"GITHUB_PAGINATION_INCOMPLETE","tool":"$name","arguments":$request,"result":{"pagination_complete":false,"last_remote_page":6,"complete":false,"traversal_state":"INCOMPLETE","correction_call":$repair}}""")
            assertEquals(repair, GitHubTestChecklist.remotePageRestart(failure))
            val opaque = JsonObject(failure + ("arguments" to JsonObject(request + ("after" to JsonPrimitive("guessed")))))
            assertNull(GitHubTestChecklist.remotePageRestart(opaque))
        }
    }
}
