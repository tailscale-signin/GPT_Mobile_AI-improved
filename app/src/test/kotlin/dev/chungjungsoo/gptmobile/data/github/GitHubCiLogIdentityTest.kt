package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCiLogIdentityTest {
    private val head = "a".repeat(40)
    private val arguments = buildJsonObject {
        put("owner", "fixture")
        put("repo", "project")
        put("run_id", 7)
        put("run_attempt", 2)
        put("job_id", 17)
        put("expected_head_sha", head)
    }
    private val job = buildJsonObject {
        put("id", 17)
        put("run_id", 7)
        put("run_attempt", 2)
        put("head_sha", head)
        put("status", "completed")
        put("completed_at", "2027-01-01T00:00:00Z")
    }

    @Test fun directLogAndDiagnosisBindingsShareOnlyTheSameObservedTerminalSource() {
        val direct = GitHubCiLogIdentity.source("Fixture", "Project", job)
        assertEquals(direct, GitHubCiLogIdentity.source("fixture", "project", job, 7, 2, head.uppercase()))
        assertNotEquals(direct, GitHubCiLogIdentity.source("fixture", "other", job))
        assertNotEquals(direct, GitHubCiLogIdentity.source("fixture", "project", JsonObject(job + ("completed_at" to JsonPrimitive("2027-01-01T00:01:00Z")))))
        assertNull(GitHubCiLogIdentity.source("fixture", "project", job, 7, 3, head))
        assertNull(GitHubCiLogIdentity.source("fixture", "project", JsonObject(job - "run_attempt")))
        assertNull(GitHubCiLogIdentity.source("fixture", "project", JsonObject(job + ("status" to JsonPrimitive("in_progress")))))
    }

    @Test fun metadataHasAnOriginalAgeAndCannotSurviveMutationOrCredentialTaskAndSourceChanges() {
        var clock = 1000L
        val cache = GitHubResponseCache(now = { clock })
        fun key(token: String = "credential", task: String = "task", args: JsonObject = arguments) = GitHubCiLogIdentity.metadataKey("https://api.github.com", token, task, args)
        val key = requireNotNull(key())
        cache.putCiLogJob(key, job, arguments)
        clock += 14_999
        assertEquals(job, cache.getCiLogJob(key, arguments, 60_000)?.value)
        clock += 2
        assertNull(cache.getCiLogJob(key, arguments, 60_000))
        cache.putCiLogJob(key, job, arguments, observedAtMillis = 1000L)
        assertNull(cache.getCiLogJob(key, arguments, 60_000))
        cache.putCiLogJob(key, job, arguments)
        val generation = cache.ciLogGeneration()
        cache.invalidateMutable("/repos/fixture/project")
        cache.putCiLogJob(key, job, arguments, generation)
        assertNull(cache.getCiLogJob(key, arguments, 15_000))
        assertNotEquals(key, key(token = "other"))
        assertNotEquals(key, key(task = "other"))
        for (field in listOf("run_id", "run_attempt", "job_id", "expected_head_sha")) assertNull(key(args = JsonObject(arguments - field)))
        cache.putCiLogJob(key, job, arguments)
        clock--
        assertNull(cache.getCiLogJob(key, arguments, 15_000))
    }

    @Test fun incompleteOrUnboundCapturesCannotRelaxTheNativeLiveRead() {
        val data = buildJsonObject {
            listOf("run_id", "run_attempt", "job_id").forEach { put(it, arguments.getValue(it)) }
            put("head_sha", head)
            put("job_status", "completed")
            put("source_capture_complete", true)
            put("transport_complete", true)
            put("log_complete", true)
            put("source_sha256", "d".repeat(64))
        }
        assertTrue(GitHubCiLogIdentity.captured(arguments, data))
        for (field in data.keys) assertFalse(field, GitHubCiLogIdentity.captured(arguments, JsonObject(data - field)))
        assertFalse(GitHubCiLogIdentity.captured(arguments, JsonObject(data + ("run_attempt" to JsonPrimitive(3)))))
        assertFalse(GitHubCiLogIdentity.captured(arguments, JsonObject(data + ("source_capture_complete" to JsonPrimitive(false)))))
    }
}
