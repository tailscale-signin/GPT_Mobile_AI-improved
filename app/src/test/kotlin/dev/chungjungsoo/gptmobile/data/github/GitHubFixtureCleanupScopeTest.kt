package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubFixtureCleanupScopeTest {
    private val task = "Test GitHub integration\n${GitHubIntegrationTestMode.FIXTURE.marker}"
    private val child = Json.parseToJsonElement("""{"kind":"workflow","creation_attempted":true,"ownership_verified":true,"ownership_read_verified":true,"final_state_verified":true,"workflow_succeeded":true,"exercised":true,"cleanup_status":"TERMINAL_RETAINED","run_status":"completed","run_conclusion":"success","run_id":2147483648,"run_attempt":1,"verification_receipt":"verified-run"}""").jsonObject
    private val parent = Json.parseToJsonElement("""{"ownership_verified":true,"final_state_verified":true,"cleanup_status":"CLEANED","lifecycle_state":"REMOVED_VERIFIED"}""").jsonObject
    private fun fixture(children: List<JsonObject>, state: JsonObject = parent) = JsonObject(state + ("resource_fixtures" to JsonArray(children)))

    @Test fun onlySuccessfulOwnedAndRemovedFixtureLifecyclesCanExcludeUnneededCancellation() {
        assertTrue(GitHubFixtureCleanupScope.cancellationNotNeeded(task, listOf(fixture(listOf(child)))))
        assertFalse(GitHubFixtureCleanupScope.cancellationNotNeeded(task, emptyList()))
        assertFalse(GitHubFixtureCleanupScope.cancellationNotNeeded(task, listOf(fixture(emptyList()))))
        for (mode in listOf(GitHubIntegrationTestMode.READ_ONLY, GitHubIntegrationTestMode.MUTATION, GitHubIntegrationTestMode.PROTECTED_RESOURCE)) {
            assertFalse(GitHubFixtureCleanupScope.cancellationNotNeeded("Test GitHub integration\n${mode.marker}", listOf(fixture(listOf(child)))))
        }
        for (field in listOf("ownership_verified", "final_state_verified", "cleanup_status", "lifecycle_state")) {
            assertFalse(GitHubFixtureCleanupScope.cancellationNotNeeded(task, listOf(fixture(listOf(child), JsonObject(parent + (field to JsonPrimitive(false)))))))
        }
    }

    @Test fun pendingUnknownFailedAndPreviouslyCancelledChildrenRemainRequired() {
        val invalid = listOf(
            JsonObject(child + ("final_state_verified" to JsonPrimitive(false))),
            JsonObject(child + ("ownership_read_verified" to JsonPrimitive(false))),
            JsonObject(child + ("workflow_succeeded" to JsonPrimitive(false))),
            JsonObject(child + ("run_status" to JsonPrimitive("in_progress"))),
            JsonObject(child + ("run_conclusion" to JsonPrimitive("failure"))),
            JsonObject(child + ("run_id" to JsonPrimitive("2147483648"))),
            JsonObject(child - "verification_receipt"),
            JsonObject(child + ("cleanup_receipt" to JsonPrimitive("cancel-attempt")))
        )
        for (other in invalid) {
            assertFalse(other.toString(), GitHubFixtureCleanupScope.cancellationNotNeeded(task, listOf(fixture(listOf(child, other)))))
            assertFalse(other.toString(), GitHubFixtureCleanupScope.cancellationNotNeeded(task, listOf(fixture(listOf(child)), fixture(listOf(other)))))
        }
    }
}
