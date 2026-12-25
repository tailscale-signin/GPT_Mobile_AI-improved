package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubWorkflowExecutionEvidenceTest {
    private val head = "a".repeat(40)

    private fun row(action: String, at: Int, result: JsonObject, arguments: JsonObject = JsonObject(emptyMap())) = buildJsonObject {
        put("trusted", true)
        put("success", true)
        put("dispatched", true)
        put("evidence_origin", "LIVE")
        put("binding", "task")
        put("repository", "owner/repo")
        put("tool", "github_ci__selected")
        put("receipt_id", "receipt-$at")
        put("observed_at_ms", at)
        put("arguments", JsonObject(arguments + ("action" to JsonPrimitive(action))))
        put("result", result)
    }

    private fun JsonObject.replace(key: String, value: JsonPrimitive) = JsonObject(this + (key to value))

    private fun JsonObject.result(key: String, value: JsonPrimitive) =
        JsonObject(this + ("result" to getValue("result").jsonObject.replace(key, value)))

    private fun job(id: Int, name: String = "unit tests", conclusion: String = "success") = buildJsonObject {
        put("id", id)
        put("name", name)
        put("status", "completed")
        put("conclusion", conclusion)
    }

    private fun page(attempt: Int, vararg jobs: JsonObject) = row(
        "jobs",
        attempt * 10,
        buildJsonObject {
            put("run_attempt", attempt)
            put("run_id", 7)
            put("head_sha", head)
            put("total_count", jobs.size)
            put("has_more", false)
            put("jobs", JsonArray(jobs.toList()))
        }
    )

    private val prior = page(1, job(41, conclusion = "failure"))
    private val retry = row(
        "rerun_failed_jobs",
        15,
        buildJsonObject {
            put("run_id", 7)
            put("job_id", 41)
            put("status", "accepted")
            put("rerun_scope", "SELECTED_JOB_AND_DEPENDENTS")
            put("head_sha", head)
            put("previous_run_attempt", 1)
            put("expected_run_attempt", 2)
        },
        buildJsonObject {
            put("run_id", 7)
            put("job_id", 41)
            put("run_attempt", 1)
            put("expected_head_sha", head)
        }
    )
    private val run = row(
        "run",
        25,
        buildJsonObject {
            put("id", 7)
            put("run_attempt", 2)
            put("head_sha", head)
            put("status", "completed")
            put("conclusion", "success")
        }
    )
    private val next = page(2, job(42), job(43, "package"))

    private fun evaluate(vararg rows: JsonObject) = GitHubWorkflowExecutionEvidence.from(rows.toList()).single().jsonObject

    private fun pending(vararg rows: JsonObject) {
        val item = evaluate(*rows)
        assertEquals(JsonPrimitive(false), item["execution_verified"])
        assertNull(item["test_job_receipts"])
    }

    @Test fun selectedRetryRequiresTheUniqueReplacementAcrossBothCompleteAttempts() {
        val item = evaluate(next, run, retry, prior)
        assertEquals(JsonPrimitive(true), item["execution_verified"])
        assertEquals(JsonPrimitive(41), item["selected_job_id"])
        assertEquals(JsonPrimitive(42), item["replacement_job_id"])
        assertEquals(JsonArray(listOf(JsonPrimitive("receipt-20"))), item["test_job_receipts"])
    }

    @Test fun unrelatedSkippedOrDuplicateNamesDoNotProveExecution() {
        for (jobs in listOf(page(2, job(42, "other tests")), page(2, job(41)), page(2, job(42, conclusion = "skipped")), page(2, job(42), job(43)))) {
            pending(prior, retry, jobs, run)
        }
        pending(page(1, job(41, conclusion = "failure"), job(40)), retry, next, run)
        pending(page(1, job(41)), retry, next, run)
    }

    @Test fun priorAndCurrentInventoriesMustBeCompleteAndOnOppositeSidesOfDispatch() {
        pending(retry, next, run)
        pending(prior.replace("observed_at_ms", JsonPrimitive(16)), retry, next, run)
        pending(prior, retry, next.replace("observed_at_ms", JsonPrimitive(15)), run)
        pending(prior.result("has_more", JsonPrimitive(true)), retry, next, run)
        pending(prior, retry, next.result("total_count", JsonPrimitive(3)), run)
    }

    @Test fun noOtherBindingOrCachedObservationCanFillMissingProof() {
        for ((key, bad) in mapOf("tool" to "github_ci__other", "binding" to "foreign", "repository" to "owner/other", "evidence_origin" to "CACHED")) {
            pending(prior.replace(key, JsonPrimitive(bad)), retry, next, run)
            pending(prior, retry, next.replace(key, JsonPrimitive(bad)), run)
            pending(prior, retry, next, run.replace(key, JsonPrimitive(bad)))
        }
    }

    @Test fun attemptAndJobIdentityAreRecheckedOnReopen() {
        pending(prior, retry.result("job_id", JsonPrimitive(42)), next, run)
        pending(prior, retry.result("previous_run_attempt", JsonPrimitive(2)), next, run)
        pending(prior, retry.result("expected_run_attempt", JsonPrimitive(3)), next, run)
        pending(prior, retry, next.result("head_sha", JsonPrimitive("b".repeat(40))), run)
        pending(prior, retry, next, run.result("run_attempt", JsonPrimitive(1)))
        pending(prior, retry, next, run.result("conclusion", JsonPrimitive("cancelled")))
    }

    @Test fun nondispatchedAndReplayedReceiptsNeverStartNewExecutions() {
        val rows = listOf(
            retry.replace("dispatched", JsonPrimitive(false)),
            retry.replace("shared_result", JsonPrimitive(true)),
            retry.result("status", JsonPrimitive("no_failed_jobs")),
            run,
            next
        )
        assertTrue(GitHubWorkflowExecutionEvidence.from(rows).isEmpty())
    }

    @Test fun explicitDispatchKeepsItsOwnWorkflowIdentity() {
        val start = row(
            "dispatch",
            5,
            buildJsonObject { put("receipt", buildJsonObject { put("workflow_run_id", 7) }) },
            buildJsonObject { put("expected_head_sha", head) }
        )
        val item = evaluate(start, next, run)
        assertEquals(JsonPrimitive(true), item["execution_verified"])
        assertFalse("selected_job_id" in item)
        pending(start, next, run.result("id", JsonPrimitive(8)))
    }

    @Test fun jobStatusCannotMasqueradeAsTheRunAndOldPagesCannotProveANewAttempt() {
        val wrong = buildJsonObject {
            put("job_id", 7)
            put("action", "status")
        }
        pending(prior, retry, next, JsonObject(run + ("arguments" to wrong)))
        pending(prior, retry, next.result("run_attempt", JsonPrimitive(1)), run)
        pending(prior, retry, next.result("run_id", JsonPrimitive(8)), run)
        pending(prior, retry, page(2, job(42), job(43, "package", "failure")), run)
    }

    @Test fun workflowWideRetryRemainsBoundToItsAcceptedSuccessor() {
        val action = row(
            "rerun_all",
            15,
            buildJsonObject {
                put("run_id", 7)
                put("previous_run_attempt", 1)
                put("expected_run_attempt", 2)
                put("status", "accepted")
            },
            buildJsonObject {
                put("run_id", 7)
                put("run_attempt", 1)
                put("expected_head_sha", head)
            }
        )
        assertEquals(JsonPrimitive(true), evaluate(action, next, run)["execution_verified"])
        pending(action.result("run_id", JsonPrimitive(8)), next, run)
        pending(action, next, run.result("run_attempt", JsonPrimitive(3)))
    }

    @Test fun aRefreshedPrefixCannotBorrowThePreviousPassingSuffix() {
        fun page(number: Int, at: Int, generation: Int): JsonObject {
            val row = page(2, job(41 + number, if (number == 1) "unit tests" else "package"))
                .result("page", JsonPrimitive(number))
                .result("per_page", JsonPrimitive(1))
                .result("has_more", JsonPrimitive(number == 1))
                .result("total_count", JsonPrimitive(2))
                .replace("observed_at_ms", JsonPrimitive(at))
            return JsonObject(row + ("execution" to buildJsonObject { put("pagination_generation", buildJsonObject { put("id", generation) }) }))
        }
        val first = page(1, 17, 1)
        val second = page(2, 18, 1)
        val refreshed = page(1, 19, 2)
        assertEquals(JsonPrimitive(true), evaluate(prior, retry, first, second, run)["execution_verified"])
        pending(prior, retry, first, second, refreshed, run)
        pending(prior, retry, first, second, refreshed, page(2, 20, 1), run)
        assertEquals(JsonPrimitive(true), evaluate(prior, retry, first, second, refreshed, page(2, 20, 2), run)["execution_verified"])
    }

    @Test fun supersededAttemptsAndContradictorySelectorsCannotCertifyExecution() {
        pending(prior, retry, next, run, run.result("run_attempt", JsonPrimitive(3)).replace("observed_at_ms", JsonPrimitive(30)))
        pending(prior, retry, next, run, page(3, job(90)))
        for ((field, value) in mapOf(
            "run_id" to JsonPrimitive(8),
            "run_attempt" to JsonPrimitive(1),
            "expected_head_sha" to JsonPrimitive("c".repeat(40)),
            "page" to JsonPrimitive(2)
        )) {
            val altered = JsonObject(next + ("arguments" to JsonObject(next.getValue("arguments").jsonObject + (field to value))))
            pending(prior, retry, altered, run)
        }
        val uncertain = JsonObject(retry + ("requires_reconciliation" to JsonPrimitive(true)))
        assertTrue(GitHubWorkflowExecutionEvidence.from(listOf(prior, uncertain, next, run)).isEmpty())
    }
}
