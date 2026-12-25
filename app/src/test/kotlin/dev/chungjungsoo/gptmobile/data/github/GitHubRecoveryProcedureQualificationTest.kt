package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubRecoveryProcedureQualificationTest {
    private val schema = "1".repeat(64)
    private val authority = "2".repeat(64)
    private val route = "3".repeat(64)
    private val memory = "4".repeat(64)
    private val app = "5".repeat(40)
    private val compatibility = buildJsonObject {
        put("proof_schema", "github.inventory-recovery-proof.v3")
        put("tool", "github_pr")
        put("tool_schema_sha256", schema)
        put("request_shape_sha256", "6".repeat(64))
        put(GitHubPolicyReadRecovery.AUTHORITY, authority)
        put("provider_route_sha256", route)
        put("memory_authority_sha256", memory)
        put("app_source_sha", app)
        put("api_version", "2026-03-10")
    }
    private fun observation(run: String, phase: String, time: Long, predecessor: String = "") = buildJsonObject {
        put("receipt", "$run-$phase")
        put("phase", phase)
        put("observed_at_ms", time)
        put("run", run)
        put("binding", "binding-$run")
        put("head", "7".repeat(40))
        put("comparison", "comparison")
        put("compatibility", compatibility)
        if (predecessor.isNotBlank()) put("predecessor", predecessor)
    }
    private fun success(run: String, time: Long) = listOf(observation(run, "READ_DEADLINE", time), observation(run, "TERMINAL_INVENTORY", time + 1, "$run-READ_DEADLINE"))
    private fun qualified(rows: List<JsonObject>, tool: String = schema, currentApp: String = app, now: Long = 1000) = GitHubReviewRecoveryMemory.replayed(
        rows,
        mapOf("github_pr" to tool),
        "2026-03-10",
        currentApp,
        authority,
        route,
        memory,
        now
    )

    @Test fun twoCompatibleIndependentRecoveriesQualifyOnlyHistoricalAdvice() {
        val result = qualified(success("one", 100) + success("two", 200)).getValue("comparison")
        assertEquals(JsonPrimitive("COMPATIBLE_REPLAY_CONFIRMED"), result["qualification_state"])
        assertEquals(JsonPrimitive(2), result["independent_runs"])
        assertEquals(JsonPrimitive(false), result["execution_authority"])
        assertTrue(qualified(success("one", 100)).isEmpty())
    }

    @Test fun laterUnresolvedFailureRevokesPreviouslyQualifiedProcedure() {
        val successful = success("one", 100) + success("two", 200)
        assertFalse(qualified(successful).isEmpty())
        assertTrue(qualified(successful + observation("three", "READ_DEADLINE", 300)).isEmpty())
    }

    @Test fun exactSuccessfulRecoveryRequalifiesAfterLaterFailure() {
        val rows = success("one", 100) + success("two", 200) + success("three", 300)
        assertEquals(JsonPrimitive(3), qualified(rows).getValue("comparison")["independent_runs"])
        val unrelated = JsonObject(observation("three", "TERMINAL_INVENTORY", 301, "three-READ_DEADLINE") + ("head" to JsonPrimitive("8".repeat(40))))
        assertTrue(qualified(rows.dropLast(1) + unrelated).isEmpty())
    }

    @Test fun changedEnvironmentAndExpiredObservationsRequireRequalification() {
        val rows = success("one", 100) + success("two", 200)
        assertTrue(qualified(rows, tool = "9".repeat(64)).isEmpty())
        assertTrue(qualified(rows, currentApp = "9".repeat(40)).isEmpty())
        assertTrue(qualified(rows, now = GitHubReviewRecoveryMemory.MAXIMUM_AGE_MILLIS + 1000).isEmpty())
    }

    @Test fun unrelatedFailureAndFutureObservationCannotRevokeCompatibleEvidence() {
        val rows = success("one", 100) + success("two", 200)
        val other = JsonObject(observation("other", "READ_DEADLINE", 300) + ("comparison" to JsonPrimitive("other comparison")))
        assertFalse(qualified(rows + other).isEmpty())
        assertFalse(qualified(rows + observation("future", "READ_DEADLINE", 2000)).isEmpty())
    }
}
