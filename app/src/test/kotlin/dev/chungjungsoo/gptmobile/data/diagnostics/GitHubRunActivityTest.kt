package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubRunActivityTest {
    @Test fun publicFieldsAreClosedTypedAndBounded() {
        val snapshot = GitHubRunActivity().snapshot(GitHubRunActivity.Stop.MISSING_TERMINAL)
        assertEquals(GitHubRunActivity.fields, snapshot.keys)
        for ((field, value) in snapshot) {
            assertEquals(value, GitHubRunActivity.validValue(field, value))
            assertNull(GitHubRunActivity.validValue(field, JsonPrimitive("private operation or exception text")))
        }
        for (field in GitHubRunActivity.countFields) {
            for (invalid in listOf(JsonPrimitive(-1), JsonPrimitive(1_000_001), JsonPrimitive("2"), JsonPrimitive(true))) {
                assertNull(GitHubRunActivity.validValue(field, invalid))
            }
        }
        assertNull(GitHubRunActivity.validValue("dispatched", JsonPrimitive(true)))
    }

    @Test fun emptyCollectionKeepsUnknownActivitySeparateFromMissingTerminal() {
        val observed = GitHubRunActivity().snapshot(GitHubRunActivity.Stop.MISSING_TERMINAL)
        assertEquals(JsonPrimitive("NOT_OBSERVED"), observed["github_run_last_observed_stage"])
        assertEquals(JsonPrimitive("MISSING_TERMINAL"), observed["github_run_stop_observation"])
        assertEquals(JsonPrimitive(0), observed["github_run_tool_started_events"])
        assertFalse(observed.keys.any { it in setOf("dispatched", "retryable", "resume_allowed", "task_completed", "http_status") })
    }

    @Test fun stoppedObservationRetainsTheLastActualEventAndImmutableCounts() {
        val activity = GitHubRunActivity()
        activity.resultsRestored(4)
        activity.providerEvent()
        activity.toolStarted()
        activity.toolFinished()
        activity.toolStarted()
        val stopped = activity.snapshot(GitHubRunActivity.Stop.UPSTREAM_EXCEPTION)
        activity.providerEvent()
        activity.toolFinished()
        assertEquals(JsonPrimitive("TOOL_STARTED"), stopped["github_run_last_observed_stage"])
        assertEquals(JsonPrimitive(2), stopped["github_run_tool_started_events"])
        assertEquals(JsonPrimitive(1), stopped["github_run_tool_finished_events"])
        assertEquals(JsonPrimitive(4), stopped["github_run_restored_result_count"])
        assertEquals(JsonPrimitive("UPSTREAM_EXCEPTION"), stopped["github_run_stop_observation"])
        assertEquals(JsonPrimitive("PROVIDER_EVENT"), activity.apply { providerEvent() }.snapshot(GitHubRunActivity.Stop.FAILED_EVENT)["github_run_last_observed_stage"])
    }

    @Test fun invalidCountsDoNotInventActivityAndLargeCountsRemainExplicitlyBounded() {
        val activity = GitHubRunActivity()
        activity.resultsRestored(-1)
        assertEquals(JsonPrimitive("NOT_OBSERVED"), activity.snapshot(GitHubRunActivity.Stop.FAILED_EVENT)["github_run_last_observed_stage"])
        activity.resultsRestored(Int.MAX_VALUE)
        activity.resultsRestored(Int.MAX_VALUE)
        val observed = activity.snapshot(GitHubRunActivity.Stop.FAILED_EVENT)
        assertEquals(JsonPrimitive(1_000_000), observed["github_run_restored_result_count"])
        assertEquals(JsonPrimitive(true), observed["github_run_activity_counts_capped"])
    }
}
