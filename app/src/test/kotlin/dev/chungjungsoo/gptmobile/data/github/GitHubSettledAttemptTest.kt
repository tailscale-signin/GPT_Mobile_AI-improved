package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A finished attempt of a workflow job never changes. Everything that describes a moving target still expires. */
class GitHubSettledAttemptTest {
    private val head = "a".repeat(40)
    private val logArguments = """{"action":"logs","job_id":11,"run_id":7,"run_attempt":2,"expected_head_sha":"$head"}"""
    private val log = """{"job_id":11,"run_id":7,"run_attempt":2,"head_sha":"$head","job_status":"completed","log_complete":true,"total_lines":167}"""
    private val jobArguments = """{"action":"jobs","run_id":7,"run_attempt":2,"expected_head_sha":"$head"}"""
    private fun job(status: String = "completed", conclusion: String = "\"failure\"", attempt: Int = 2) = """{"id":11,"run_id":7,"run_attempt":$attempt,"status":"$status","conclusion":$conclusion}"""
    private fun jobs(vararg rows: String, tail: String = "\"has_more\":false,\"complete\":true") = """{"run_id":7,"run_attempt":2,"head_sha":"$head","jobs":[${rows.joinToString()}],$tail}"""

    @Test fun aFinishedJobAndItsLogDoNotExpire() {
        assertTrue(GitHubSettledAttempt.observed(receipt(logArguments, log)))
        assertTrue(GitHubSettledAttempt.observed(receipt(jobArguments, jobs(job(), job(conclusion = "\"success\"")))))
        assertTrue(GitHubSettledAttempt.observed(receipt("""{"action":"job","job_id":11}""", job().dropLast(1) + ",\"head_sha\":\"$head\"}")))
    }

    @Test fun aMovingOrIncompleteSubjectStillExpires() {
        val moving = listOf(
            receipt(logArguments, log.replace("completed", "in_progress")),
            receipt(logArguments, log.replace("\"log_complete\":true", "\"log_complete\":false")),
            receipt(logArguments, log.replace("\"job_id\":11", "\"job_id\":12")),
            receipt(logArguments, log.replace("\"run_attempt\":2", "\"run_attempt\":3")),
            receipt(logArguments, log.replace(head, "main")),
            receipt("""{"view_cursor":"saved"}""", log),
            receipt(jobArguments, jobs(job(), job("in_progress", "null"))),
            receipt(jobArguments, jobs(job(), tail = "\"has_more\":true,\"complete\":false")),
            receipt(jobArguments, jobs()),
            receipt(jobArguments, jobs(job(attempt = 1))),
            // Without an attempt the request asks for the latest one.
            receipt("""{"action":"jobs","run_id":7}""", jobs(job())),
            // A rerun changes what "the run" reports.
            receipt("""{"action":"run","run_id":7}""", """{"id":7,"run_id":7,"run_attempt":2,"head_sha":"$head","status":"completed","conclusion":"failure"}"""),
            receipt("""{"action":"runs"}""", """{"workflow_runs":[],"total_count":0}"""),
            JsonObject(receipt(logArguments, log) + ("success" to JsonPrimitive(false))),
            JsonObject(receipt(logArguments, log) + ("tool" to JsonPrimitive("github_pr__github_api")))
        )
        moving.forEachIndexed { index, receipt -> assertFalse("case $index", GitHubSettledAttempt.observed(receipt)) }
    }

    @Test fun aClaimAboutAFinishedLogStaysVerifiedWhileOneAboutARunListExpires() {
        val receipts = mapOf(
            "log" to receipt(logArguments, log),
            "runs" to receipt("""{"action":"runs","status":"failure"}""", """{"workflow_runs":[],"total_count":3}""")
        )
        fun status(id: String, pointer: String, value: Int, now: Long) = GitHubEvidencePolicy.verify(
            buildJsonObject {
                put("receipt_id", id)
                put("pointer", pointer)
                put("value", value)
            },
            receipts,
            now,
            0
        )["status"]
        val later = 1_000L + GitHubEvidencePolicy.MAX_AGE_MS + 126_000
        assertEquals(JsonPrimitive("VERIFIED"), status("log", "/total_lines", 167, later))
        assertEquals(JsonPrimitive("CONTRADICTED"), status("log", "/total_lines", 168, later))
        assertEquals(JsonPrimitive("VERIFIED"), status("runs", "/total_count", 3, 2_000))
        assertEquals(JsonPrimitive("STALE"), status("runs", "/total_count", 3, later))
    }

    /** The log of a real audit failure. GitHub reported the step as ended at 18:02:41, before its own output. */
    @Test fun theOutputOfTheLastSecondBelongsToTheFailedStep() {
        val lines = listOf(
            "2026-12-21T18:02:39.0360313Z From https://github.com/owner/repo",
            "2026-12-21T18:02:39.4870494Z ##[endgroup]",
            "2026-12-21T18:02:39.5106600Z ##[group]Run python3 scripts/audit.py",
            "2026-12-21T18:02:39.5139583Z ##[endgroup]",
            "2026-12-21T18:02:41.1766319Z npm cross-spawn 6.0.6 — GHSA-ghv9-86vm-4v8m",
            "2026-12-21T18:02:41.1768630Z npm css-what 6.2.2 — GHSA-2xp8-p559-r942",
            "2026-12-21T18:02:41.1769517Z 766 package versions checked, 2 package/advisory matches.",
            "2026-12-21T18:02:41.1881528Z ##[error]Process completed with exit code 1.",
            "2026-12-21T18:02:41.1966157Z Post job cleanup.",
            "2026-12-21T18:02:41.2529241Z git version 2.56.1"
        )
        val job = json("""{"steps":[{"name":"Checkout","conclusion":"success","started_at":"2026-12-21T18:02:35Z","completed_at":"2026-12-21T18:02:39Z"},{"name":"Audit","conclusion":"failure","started_at":"2026-12-21T18:02:39Z","completed_at":"2026-12-21T18:02:41Z"}]}""")
        assertEquals(listOf(3..8), GitHubCiLogPage.failedStepRanges(lines, job))
        assertEquals(5..8, GitHubCiLogPage.failureOutput(lines, 3..8))
        val text = lines.joinToString("\n")
        val page = GitHubCiLogPage.render(GitHubCiLogReader.Log(text, text.encodeToByteArray().size, true), json(logArguments), job = job)
        assertEquals(json("""{"start_line":5,"end_line":8,"basis":"LINES_PRINTED_BY_THE_FAILED_STEP_BEFORE_ITS_ERROR_MARKER"}"""), page["failure_output"])
        val shown = page.getValue("diagnostic_excerpts").jsonArray.map { it.jsonObject.getValue("line").jsonPrimitive.content.toInt() }
        assertTrue(shown.toString(), shown.containsAll((5..8).toList()))
        assertEquals(JsonPrimitive(false), page["failure_cause_verified"])
    }

    @Test fun aStepWithoutAnErrorMarkerNamesNoFailureOutput() {
        val lines = listOf("2026-12-21T18:02:39.1Z ##[group]Run build", "2026-12-21T18:02:40.1Z working", "2026-12-21T18:02:44.1Z next step output")
        val job = json("""{"steps":[{"conclusion":"timed_out","started_at":"2026-12-21T18:02:39Z","completed_at":"2026-12-21T18:02:40Z"}]}""")
        assertEquals(listOf(1..2), GitHubCiLogPage.failedStepRanges(lines, job))
        assertNull(GitHubCiLogPage.failureOutput(lines, 1..2))
        // A long output keeps the lines beside its error marker.
        val long = listOf("##[group]Run build", "##[endgroup]") + (1..100).map { "line $it" } + "##[error]failed"
        assertEquals(63..103, GitHubCiLogPage.failureOutput(long, 1..103))
    }

    /** The recorded matrix step of PR #2651 took a third of a second. Its start and its end are the same whole second. */
    private val quickStep = listOf(
        "2026-12-24T14:50:15.0897979Z Download artifact has finished successfully",
        "2026-12-24T14:50:15.1022305Z ##[group]Run python scripts/validation/qualify.py --aggregate inputs",
        "2026-12-24T14:50:15.1078444Z shell: /usr/bin/bash -e {0}",
        "2026-12-24T14:50:15.1081163Z ##[endgroup]",
        "2026-12-24T14:50:15.3208975Z {\"status\": \"INCOMPLETE\", \"missing\": [{\"system\": \"Darwin\", \"python\": \"3.12\"}]}",
        "2026-12-24T14:50:15.3307254Z ##[error]Process completed with exit code 1.",
        "2026-12-24T14:50:15.3382973Z ##[group]Run actions/upload-artifact@v7",
        "2026-12-24T14:50:15.3384373Z   if-no-files-found: error",
        "2026-12-24T14:50:15.3388346Z ##[endgroup]",
        "2026-12-24T14:50:15.4562972Z With the provided path, there will be 1 file uploaded"
    )
    private val quickJob = """{"steps":[{"name":"Download","conclusion":"success","started_at":"2026-12-24T14:50:13Z","completed_at":"2026-12-24T14:50:15Z"},{"name":"Require","conclusion":"failure","started_at":"2026-12-24T14:50:15Z","completed_at":"2026-12-24T14:50:15Z"},{"name":"Retain","conclusion":"success","started_at":"2026-12-24T14:50:15Z","completed_at":"2026-12-24T14:50:16Z"}]}"""

    @Test fun aStepThatFailsWithinOneSecondStillNamesItsOutput() {
        assertEquals(listOf(2..6), GitHubCiLogPage.failedStepRanges(quickStep, json(quickJob)))
        assertEquals(5..6, GitHubCiLogPage.failureOutput(quickStep, 2..6))
        // Without an error marker in that second nothing ties a line to the step.
        assertEquals(emptyList<IntRange>(), GitHubCiLogPage.failedStepRanges(quickStep.filterNot { "##[error]" in it }, json(quickJob)))
        assertEquals(emptyList<IntRange>(), GitHubCiLogPage.failedStepRanges(quickStep.map { it.replace("T14:50:15", "T14:51:15") }, json(quickJob)))
    }

    @Test fun aSettingInAStepHeaderIsNoOutput() {
        assertEquals(setOf(1, 2, 3, 6, 7, 8), GitHubCiLogPage.stepHeaders(quickStep))
        // A header that never closes could hide a failure, so it hides nothing.
        assertEquals(emptySet<Int>(), GitHubCiLogPage.stepHeaders(listOf("##[group]Run build", "error: broken")))
        assertEquals(emptySet<Int>(), GitHubCiLogPage.stepHeaders(listOf("##[group]Run build", "##[error]broken", "##[endgroup]")))
    }

    private fun receipt(arguments: String, result: String) = buildJsonObject {
        put("receipt_id", "receipt")
        put("binding", "task")
        put("repository", "owner/repo")
        put("trusted", true)
        put("verification_eligible", true)
        put("success", true)
        put("epoch", 0)
        put("observed_at_ms", 1_000)
        put("tool", "github_ci__github_api")
        put("arguments", json(arguments))
        put("result", json(result))
    }

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject
}
