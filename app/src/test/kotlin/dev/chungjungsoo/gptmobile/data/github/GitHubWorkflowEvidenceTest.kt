package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubWorkflowEvidenceTest {
    private val sha = "a".repeat(40)
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    @Test fun runAndJobValidationAcceptsBothSupportedIdEncodings() {
        for (runId in listOf("7", "\"7\"")) {
            for (jobId in listOf("9", "\"9\"")) {
                val args = json("""{"run_id":$runId,"job_id":$jobId,"expected_head_sha":"${sha.uppercase()}"}""")
                GitHubWorkflowEvidence.validateRun(json("""{"id":7,"head_sha":"$sha"}"""), args)
                GitHubWorkflowEvidence.validateJob(json("""{"id":9,"run_id":7,"head_sha":"$sha"}"""), args)
            }
        }
    }

    @Test fun unexpectedIdOrRevisionCannotBecomeSuccessfulCiEvidence() {
        val args = json("""{"job_id":9,"run_id":7,"expected_head_sha":"$sha"}""")
        val observations = listOf(
            """{"id":10,"run_id":7,"head_sha":"$sha"}""",
            """{"id":9,"run_id":8,"head_sha":"$sha"}""",
            """{"id":9,"run_id":7,"head_sha":"${"b".repeat(40)}"}"""
        )
        for (text in observations) {
            val failure = runCatching { GitHubWorkflowEvidence.validateJob(json(text), args) }.exceptionOrNull() as GitHubReadValidation
            assertEquals("GITHUB_CI_RESOURCE_MISMATCH", failure.code)
            assertEquals(args, failure.details["requested"])
        }
    }

    @Test fun malformedResponseShapeIsAnUpstreamFailure() {
        val failure = runCatching { GitHubWorkflowEvidence.objectPayload("[]") }.exceptionOrNull() as GitHubReadValidation
        assertEquals("GITHUB_UNEXPECTED_RESPONSE", failure.code)
        assertTrue(GitHubWorkflowEvidence.objectPayload("{}").isEmpty())
    }

    @Test fun suppliedWorkflowAndAttemptLeasesAreCheckedBeforeAcceptingARun() {
        val observed = json("""{"id":7,"head_sha":"$sha","workflow_id":42,"path":".github/workflows/integration-test.yml","run_attempt":1}""")
        for (selector in listOf("42", "\"integration-test.yml\"")) {
            val expected = json("""{"run_id":7,"workflow_id":$selector,"run_attempt":1,"expected_head_sha":"$sha"}""")
            GitHubWorkflowEvidence.validateRun(observed, expected)
            assertTrue(runCatching { GitHubWorkflowEvidence.validateRun(json(observed.toString().replace("\"run_attempt\":1", "\"run_attempt\":2")), expected) }.isFailure)
            assertTrue(runCatching { GitHubWorkflowEvidence.validateRun(json(observed.toString().replace("\"workflow_id\":42", "\"workflow_id\":43").replace("integration-test.yml", "release.yml")), expected) }.isFailure)
        }
    }

    @Test fun anOwnedFixtureRunReadRejectsAnotherBranchBeforeJobsAreFetched() {
        val branch = "codex-self-test/" + "b".repeat(20)
        val arguments = json("""{"run_id":7,"run_attempt":1,"workflow_id":42,"expected_head_sha":"$sha","ref":"$branch"}""")
        val run = json("""{"id":7,"run_attempt":1,"workflow_id":42,"head_sha":"$sha","head_branch":"$branch"}""")
        GitHubWorkflowEvidence.validateRun(run, arguments)
        val rejected = runCatching { GitHubWorkflowEvidence.validateRun(json(run.toString().replace(branch, "main")), arguments) }.exceptionOrNull() as GitHubReadValidation
        assertEquals("GITHUB_CI_RESOURCE_MISMATCH", rejected.code)
        assertEquals(arguments["ref"], rejected.details.getValue("requested").let { (it as JsonObject)["ref"] })
    }

    @Test fun jobsEnvelopeRetainsTheIndependentlyValidatedRunIdentity() {
        val branch = "codex-self-test/" + "b".repeat(20)
        val arguments = json("""{"run_id":7,"run_attempt":1,"workflow_id":42,"expected_head_sha":"$sha","ref":"$branch"}""")
        val run = json("""{"id":7,"run_attempt":1,"workflow_id":42,"head_sha":"$sha","head_branch":"$branch","event":"workflow_dispatch","path":".github/workflows/integration-test.yml"}""")
        val page = json("""{"jobs":[{"id":91}],"page":1,"per_page":100,"total_count":1,"has_more":false,"run_id":99,"head_sha":"incorrect"}""")
        val scoped = GitHubWorkflowEvidence.scopedJobs(page, run, arguments)
        for (field in listOf("run_attempt", "workflow_id", "head_sha", "head_branch", "event", "path")) assertEquals(run[field], scoped[field])
        assertEquals(run["id"], scoped["run_id"])
        for (field in listOf("jobs", "page", "per_page", "total_count", "has_more")) assertEquals(page[field], scoped[field])
        assertTrue(runCatching { GitHubWorkflowEvidence.scopedJobs(page, json(run.toString().replace("\"run_attempt\":1", "\"run_attempt\":2")), arguments) }.isFailure)
    }

    @Test fun jobAttemptMismatchIsNotAcceptedAsCurrentFailureEvidence() {
        val arguments = json("""{"run_id":7,"job_id":9,"run_attempt":2,"expected_head_sha":"$sha"}""")
        for (attempt in listOf("1", "0", "\"invalid\"")) {
            val job = json("""{"id":9,"run_id":7,"run_attempt":$attempt,"head_sha":"$sha"}""")
            val failure = runCatching { GitHubWorkflowEvidence.validateJob(job, arguments) }.exceptionOrNull() as GitHubReadValidation
            assertEquals("GITHUB_CI_RESOURCE_MISMATCH", failure.code)
        }
        GitHubWorkflowEvidence.validateJob(json("""{"id":9,"run_id":7,"run_attempt":2,"head_sha":"$sha"}"""), arguments)
    }

    @Test fun jobsEnvelopeCannotHideContradictoryChildIdentity() {
        val arguments = json("""{"run_id":7,"run_attempt":2,"expected_head_sha":"$sha"}""")
        val run = json("""{"id":7,"run_attempt":2,"head_sha":"$sha"}""")
        for (jobs in listOf(
            """[{"id":9,"run_id":8}]""",
            """[{"id":9,"run_attempt":1}]""",
            """[{"id":9,"head_sha":"${"b".repeat(40)}"}]""",
            """[{"id":9},{"id":"9"}]""",
            """[{"id":0}]""",
            """[null]"""
        )) {
            val failure = runCatching {
                GitHubWorkflowEvidence.scopedJobs(json("""{"jobs":$jobs}"""), run, arguments)
            }.exceptionOrNull() as GitHubReadValidation
            assertEquals("GITHUB_CI_RESOURCE_MISMATCH", failure.code)
        }
        val jobs = json("""{"jobs":[{"id":9,"run_id":7,"run_attempt":2,"head_sha":"$sha"}]}""")
        assertEquals(jobs["jobs"], GitHubWorkflowEvidence.scopedJobs(jobs, run, arguments)["jobs"])
    }

    @Test fun workflowSelectorsRejectInvalidNumericOrEscapingResources() {
        for (selector in listOf("0", "-1", "999999999999999999999999", "../test.yml", ".github/workflows/../test.yml", "")) {
            assertTrue(selector, runCatching { normalizeGitHubWorkflowSelector(selector) }.isFailure)
        }
        assertEquals("ci.yml", normalizeGitHubWorkflowSelector(".github/workflows/ci.yml"))
        assertEquals("123", normalizeGitHubWorkflowSelector("123"))
    }

    @Test fun latestDefinitionIsComputedByTimestampAndNeverPromotedToBuildEvidence() {
        val rows = kotlinx.serialization.json.JsonArray(
            listOf(
                json("""{"id":1,"updated_at":"2026-10-05T12:00:00Z"}"""),
                json("""{"id":2,"updated_at":"2026-10-13T12:00:00Z"}""")
            )
        )
        val evidence = GitHubWorkflowEvidence.definitionPageEvidence(rows, 54, 1, 30)
        assertEquals(kotlinx.serialization.json.JsonPrimitive("2026-10-13T12:00:00Z"), evidence["latest_observed_updated_at"])
        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), evidence["latest_global_established"])
        assertEquals(kotlinx.serialization.json.JsonPrimitive("PARSED_TIMESTAMPS_IN_CAPTURED_PAGE"), evidence["latest_scope"])
        for (key in listOf("branch_head_verified", "workflow_run_verified", "build_status_verified")) assertEquals(kotlinx.serialization.json.JsonPrimitive(false), evidence[key])
        val complete = GitHubWorkflowEvidence.definitionPageEvidence(rows, 2, 1, 30)
        assertEquals(kotlinx.serialization.json.JsonPrimitive(true), complete["latest_global_established"])
        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), complete["build_status_verified"])
    }

    @Test fun invalidTimestampsOrLaterPagesCannotEstablishGlobalLatest() {
        val rows = kotlinx.serialization.json.JsonArray(listOf(json("""{"id":1,"updated_at":"invalid"}"""), json("""{"id":2,"updated_at":"2026-10-13T11:00:00-01:00"}""")))
        val invalid = GitHubWorkflowEvidence.definitionPageEvidence(rows, 2, 1, 30)
        assertEquals(kotlinx.serialization.json.JsonPrimitive("2026-10-13T12:00:00Z"), invalid["latest_observed_updated_at"])
        assertEquals(kotlinx.serialization.json.JsonPrimitive(1), invalid["unusable_timestamp_count"])
        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), invalid["latest_global_established"])
        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), GitHubWorkflowEvidence.definitionPageEvidence(rows, 32, 2, 30)["collection_coverage_complete"])
    }

    @Test fun onlyAffectedJobsFromTheObservedCompletedAttemptAreSuggested() {
        val args = json("""{"run_id":7,"run_attempt":3,"expected_head_sha":"$sha"}""")
        val run = json("""{"id":7,"head_sha":"$sha","run_attempt":3,"status":"completed","conclusion":"failure"}""")
        val jobs = listOf("success", "failure", "timed_out", "cancelled", "skipped", "action_required").mapIndexed { index, result ->
            """{"id":${index + 1},"run_id":7,"head_sha":"$sha","run_attempt":3,"status":"completed","conclusion":"$result"}"""
        } + """{"id":8,"run_id":7,"head_sha":"$sha","status":"completed","conclusion":"failure"}"""
        val page = json("""{"jobs":[${jobs.joinToString()}],"page":2,"has_more":true}""")
        val key = "eligible_failed_job_ids_on_page"
        assertEquals("[2,3]", GitHubWorkflowEvidence.scopedJobs(page, run, args)[key].toString())
        for (unavailable in listOf(run.toString().replace("completed", "queued"), run.toString().replace("failure", "success"))) {
            assertEquals("[]", GitHubWorkflowEvidence.scopedJobs(page, json(unavailable), args)[key].toString())
        }
    }
}
