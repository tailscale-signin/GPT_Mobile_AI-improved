package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The jobs of run 52573113773, attempt 1. Only the aggregate job failed; the two before it had been stopped. */
class GitHubStoppedJobsTest {
    private val head = "a".repeat(40)

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject
    private fun job(id: Long, name: String, conclusion: String, extra: String) =
        json("""{"id":$id,"name":"$name","status":"completed","conclusion":"$conclusion","run_id":52573113773,"run_attempt":1,"head_sha":"$head",$extra}""")

    private val neverStarted = job(1, "hosts (macos-15)", "cancelled", """"steps":[],"runner_name":"","duration_ms":1001000""")
    private val timeLimit = job(
        2,
        "gateway (windows-latest, 3.13)",
        "cancelled",
        """"runner_name":"GitHub Actions 7","duration_ms":3312000,"steps":[{"name":"Set up job","status":"completed","conclusion":"success"},{"name":"Run Gateway checks","status":"completed","conclusion":"cancelled"},{"name":"Later","status":"completed","conclusion":"skipped"}]"""
    )
    private val aggregate = job(3, "aggregate", "failure", """"runner_name":"GitHub Actions 9","steps":[{"name":"Qualify","status":"completed","conclusion":"failure"}]""")
    private val passed = job(4, "gateway (ubuntu-latest, 3.13)", "success", """"steps":[]""")
    private val arguments = json("""{"action":"jobs","run_id":52573113773,"run_attempt":1,"expected_head_sha":"$head"}""")

    private fun summary(vararg jobs: JsonObject, request: JsonObject = arguments) =
        GitHubSemanticSummary.from("github_ci", request, JsonObject(json("""{"run_id":52573113773,"run_attempt":1,"head_sha":"$head"}""") + ("jobs" to JsonArray(jobs.toList()))))

    @Test fun stoppedJobsAreReportedBesideTheFailureTheyLedTo() {
        val summary = summary(neverStarted, timeLimit, passed, aggregate)
        assertEquals(JsonPrimitive("Qualify"), summary.getValue("failed_job_step").jsonObject["step"])
        val stopped = summary.getValue(GitHubStoppedJobs.KEY).jsonArray.map { it.jsonObject }
        assertEquals(listOf("hosts (macos-15)", "gateway (windows-latest, 3.13)").map(::JsonPrimitive), stopped.map { it["job_name"] })
        assertEquals(listOf(JsonPrimitive(false), JsonPrimitive(false), JsonPrimitive(16L)), listOf("first_step_started", "machine_assigned", "minutes").map { stopped[0][it] })
        assertEquals(listOf(JsonPrimitive(true), JsonPrimitive(true), JsonPrimitive("Run Gateway checks")), listOf("first_step_started", "machine_assigned", "stopped_step").map { stopped[1][it] })

        val text = GitHubPartialReport.render(listOf(JsonObject(summary + ("receipt_id" to JsonPrimitive("jobs")))))
        assertTrue(text, text.contains("without getting a machine or starting a step"))
        assertTrue(text, text.contains("after 55 min during"))
        assertFalse("Why it stopped was not observed", text.contains("time limit"))
    }

    @Test fun rowsOfAnotherRunAttemptOrRevisionNeverCountAsStopped() {
        for (change in listOf("run_id" to JsonPrimitive(7), "run_attempt" to JsonPrimitive(2), "head_sha" to JsonPrimitive("b".repeat(40)), "head_sha" to JsonPrimitive("main"), "status" to JsonPrimitive("in_progress"))) {
            assertNull(change.toString(), summary(JsonObject(neverStarted + change))[GitHubStoppedJobs.KEY])
        }
        assertNull(summary(passed, aggregate)[GitHubStoppedJobs.KEY])
    }

    @Test fun missingFieldsStayUnknownInsteadOfMeaningThatNothingStarted() {
        val sparse = requireNotNull(GitHubStoppedJobs.observe(listOf(JsonObject(neverStarted - "steps" - "runner_name" - "duration_ms")))).single().jsonObject
        assertFalse("first_step_started" in sparse)
        assertFalse("machine_assigned" in sparse)
        assertEquals("Job hosts (macos-15) was stopped. It gave no pass or fail result", GitHubStoppedJobs.describe(sparse) { it })
    }
}
