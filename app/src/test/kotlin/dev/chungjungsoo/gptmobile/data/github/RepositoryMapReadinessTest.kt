package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RepositoryMapReadinessTest {
    private val sha = "a".repeat(40)
    private fun read(text: String) = Json.parseToJsonElement(text) as JsonObject

    @Test fun savedJobIsSharedOnlyWhileAnIdentifiedJobIsActive() {
        for (state in listOf("QUEUED", "RUNNING", "WAITING_FOR_CAPACITY")) {
            val result = read("""{"commit_sha":"$sha","index_job":{"id":"original","state":"$state"}}""")
            assertTrue(RepositoryMapReadiness.activeJob(result))
            assertEquals(JsonPrimitive("BUILDING"), RepositoryMapReadiness.project(result, sha)["state"])
        }
        for (state in listOf("PAUSED", "FAILED", "CANCELLED", "COMPLETED")) {
            assertFalse(RepositoryMapReadiness.activeJob(read("""{"index_job":{"id":"original","state":"$state"}}""")))
        }
        assertFalse(RepositoryMapReadiness.activeJob(read("""{"index_job":{"state":"RUNNING"}}""")))
    }

    @Test fun missingOrTimedOutIndexRetainsTheIndependentAuthorizedReadRoute() {
        for (result in listOf(
            read("""{"status":"SYNC_TIMEOUT","coverage":"NOT_ESTABLISHED","snapshot":"ABSENT"}"""),
            read("""{"commit_sha":"$sha","index_job":{"id":"saved","state":"WAITING_FOR_CAPACITY"}}"""),
            read("""{"commit_sha":"${"b".repeat(40)}","has_more":false}""")
        )) {
            val readiness = RepositoryMapReadiness.project(result, sha)
            assertEquals(JsonPrimitive(false), readiness["index_required_for_targeted_read"])
            assertEquals(JsonPrimitive("READ_AUTHORIZED_PINNED_SOURCE"), readiness["targeted_read_recovery"])
            assertEquals(JsonPrimitive(sha), readiness["expected_commit_sha"])
            assertFalse(readiness["state"] == JsonPrimitive("READY"))
        }
    }

    @Test fun completenessRequiresAnObservedMatchingRevisionAndIndexEvidence() {
        assertEquals(JsonPrimitive("READY"), RepositoryMapReadiness.project(read("""{"graph":{"commit_sha":"$sha"},"has_more":false}"""), sha)["state"])
        assertEquals(JsonPrimitive("STALE"), RepositoryMapReadiness.project(read("""{"graph":{"commit_sha":"${"b".repeat(40)}"},"has_more":false}"""), sha)["state"])
        assertEquals(JsonPrimitive("DEFERRED"), RepositoryMapReadiness.project(read("""{"has_more":false}"""), sha)["state"])
        assertEquals(JsonPrimitive("NOT_INDEXED"), RepositoryMapReadiness.project(read("""{"status":"NOT_INDEXED","commit_sha":"$sha","has_more":false}"""), sha)["state"])
        assertEquals(JsonPrimitive("DEFERRED"), RepositoryMapReadiness.project(read("""{"commit_sha":"$sha","has_more":false}"""), sha)["state"])
    }
}
