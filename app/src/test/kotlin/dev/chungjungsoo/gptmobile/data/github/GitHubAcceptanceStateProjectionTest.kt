package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubAcceptanceStateProjectionTest {
    private fun criterion(id: String, state: String, vararg dependencies: String) = buildJsonObject {
        put("id", id)
        put("state", state)
        put("required", true)
        put("receipt_ids", JsonArray(listOf(JsonPrimitive("receipt-$id"))))
        put("criterion_contract", buildJsonObject { put("depends_on", JsonArray(dependencies.map(::JsonPrimitive))) })
    }

    private fun report(vararg rows: JsonObject, complete: Boolean = false, decision: JsonObject? = null) = buildJsonObject {
        put("completion_verified", complete)
        put(
            "acceptance_ledger",
            buildJsonObject {
                put("completion_verified", complete)
                put("requirements", JsonArray(rows.toList()))
            }
        )
        decision?.let { put("next_action_decision", it) }
    }

    private fun decision(id: String, mode: String = "ACTIVE", action: String = "ACQUIRE") = buildJsonObject {
        put("schema", "github.next-action.v1")
        put("mode", mode)
        put("action", action)
        put("criterion_digest", GitHubEvidenceBook.digest(id))
    }

    @Test fun terminalProjectionRequiresConsistentCompleteCanonicalCriteria() {
        val completed = criterion("source", "PASS")
        assertTrue(GitHubAcceptanceWork.verifiedComplete(report(completed, complete = true)))
        assertFalse(GitHubAcceptanceWork.verifiedComplete(report(completed)))
        assertFalse(GitHubAcceptanceWork.verifiedComplete(report(complete = true)))
        assertFalse(GitHubAcceptanceWork.verifiedComplete(report(JsonObject(completed + ("required" to JsonPrimitive(false))), complete = true)))
        assertFalse(GitHubAcceptanceWork.verifiedComplete(report(criterion("source", "OUT_OF_SCOPE"), complete = true)))
        assertFalse(GitHubAcceptanceWork.verifiedComplete(report(completed, criterion("test", "NOT_TESTED"), complete = true)))
        assertFalse(GitHubAcceptanceWork.verifiedComplete(report(completed, completed, complete = true)))
        assertFalse(GitHubAcceptanceWork.verifiedComplete(report(JsonObject(completed - "id"), complete = true)))
        val damaged = JsonObject(
            report(completed, complete = true) + (
                "acceptance_ledger" to buildJsonObject {
                    put("completion_verified", true)
                    put("requirements", JsonArray(listOf(JsonPrimitive("not-a-criterion"))))
                }
                )
        )
        assertFalse(GitHubAcceptanceWork.verifiedComplete(damaged))
        assertFalse(GitHubAcceptanceWork.verifiedComplete(JsonObject(report(completed, complete = true) - "acceptance_ledger")))
    }

    @Test fun activeCriterionKeepsItsPassedPrerequisitesWithoutRetainingUnrelatedWorkingSets() {
        val rows = arrayOf(
            criterion("release", "NOT_TESTED", "tests"),
            criterion("tests", "PASS", "source"),
            criterion("source", "PASS"),
            criterion("independent", "NOT_TESTED"),
            criterion("unrelated-past", "PASS")
        )
        val expected = setOf("receipt-release", "receipt-tests", "receipt-source")
        for (action in listOf("ACQUIRE", "REUSE_EVIDENCE")) {
            assertEquals(expected, GitHubAcceptanceWork.replayReceiptIds(report(*rows, decision = decision("release", action = action))))
        }
        for (unselected in listOf(null, decision("missing"), decision("release", mode = "SHADOW"), decision("release", action = "WAIT"))) {
            assertEquals(expected + "receipt-independent", GitHubAcceptanceWork.replayReceiptIds(report(*rows, decision = unselected)))
        }
        assertEquals(setOf("receipt-independent"), GitHubAcceptanceWork.replayReceiptIds(report(*rows, decision = decision("independent"))))
    }

    @Test fun selectedReceiptProjectionCannotCrossAnAuthorizationGate() {
        val denied = JsonObject(criterion("private", "BLOCKED", "private-source") + ("blocker_code" to JsonPrimitive("APPROVAL_REQUIRED")))
        val report = report(denied, criterion("private-source", "PASS"), decision = decision("private"))
        assertTrue(GitHubAcceptanceWork.replayReceiptIds(report).isEmpty())
    }

    @Test fun outputRepairRetainsCompleteWorkWithoutPromotingOverallCompletion() {
        val pending = outputValidationReport()
        assertTrue(GitHubAcceptanceWork.outputValidationPending(pending))
        assertFalse(GitHubAcceptanceWork.verifiedComplete(pending))
        assertEquals(JsonPrimitive(false), pending["completion_verified"])
        val ledger = pending.getValue("acceptance_ledger") as JsonObject
        val execution = pending.getValue("execution_ledger") as JsonObject
        for (recovery in listOf("NONE", "DELIVER_VERIFIED_RESPONSE", "RESUME_UNFINISHED_WORK", "RESUME_VERIFICATION")) {
            assertTrue(recovery, GitHubAcceptanceWork.outputValidationPending(JsonObject(pending + ("execution_ledger" to JsonObject(execution + ("recovery" to JsonPrimitive(recovery)))))))
        }
        for (bad in listOf(
            JsonObject(pending - "final_output"),
            JsonObject(pending - "work_completion_verified"),
            JsonObject(pending + ("final_output" to JsonPrimitive("damaged"))),
            JsonObject(pending + ("acceptance_ledger" to JsonObject(ledger + ("requirements" to JsonArray(emptyList()))))),
            JsonObject(pending + ("acceptance_ledger" to JsonObject(ledger + ("requirements" to JsonArray(listOf(JsonPrimitive("damaged"))))))),
            JsonObject(pending + ("acceptance_ledger" to JsonObject(ledger + ("requirements" to JsonArray(listOf(criterion("unfinished", "NOT_TESTED"))))))),
            JsonObject(pending + ("evidence_retention_complete" to JsonPrimitive(false))),
            JsonObject(pending + ("user_input_required" to JsonPrimitive(true))),
            JsonObject(pending + ("current_head_sha" to JsonPrimitive("b".repeat(40)))),
            JsonObject(pending + ("verification_epoch" to JsonPrimitive(3))),
            JsonObject(pending + ("execution_ledger" to JsonObject(execution - "schema")))
        )) {
            assertFalse(bad.toString(), GitHubAcceptanceWork.outputValidationPending(bad))
        }
    }

    @Test fun staleWrongScopeAndUncertainWorkCannotBecomeOutputOnly() {
        val pending = outputValidationReport()
        val output = pending.getValue("final_output") as JsonObject
        for ((key, wrong) in mapOf(
            "binding" to JsonPrimitive("other-task"),
            "accepted_request_sha256" to JsonPrimitive("f".repeat(64)),
            "source_head_sha" to JsonPrimitive("b".repeat(40)),
            "verification_epoch" to JsonPrimitive(1),
            "status" to JsonPrimitive("SATISFIED"),
            "verified_report_sha256" to JsonPrimitive("unknown")
        )) {
            assertFalse(key, GitHubAcceptanceWork.outputValidationPending(JsonObject(pending + ("final_output" to JsonObject(output + (key to wrong))))))
        }
        val execution = pending.getValue("execution_ledger") as JsonObject
        for (change in listOf(
            buildJsonObject { put("unresolved_remote_outcomes", 1) },
            buildJsonObject { put("unresolved_remote_outcomes", "unknown") },
            buildJsonObject { put("user_input_required", true) },
            buildJsonObject { put("pending_approvals", JsonArray(listOf(JsonPrimitive("pending")))) }
        ) + listOf("RECONCILE_REMOTE_OUTCOME", "WAITING_FOR_APPROVAL", "INSPECT_VERIFICATION_FAILURE", "INSPECT_EXECUTION_FAILURE", "USER_INPUT_REQUIRED", "RECONCILE_FIXTURE_AFTER_APPROVAL_REJECTION", "RESTORE_AUTHORIZED_CONFIGURATION", "AUTHORIZE_NEW_TIME_WINDOW", "UNKNOWN").map { buildJsonObject { put("recovery", it) } }) {
            assertFalse(change.toString(), GitHubAcceptanceWork.outputValidationPending(JsonObject(pending + ("execution_ledger" to JsonObject(execution + change)))))
        }
        val ledger = pending.getValue("acceptance_ledger") as JsonObject
        val row = (ledger.getValue("requirements") as JsonArray).single() as JsonObject
        val invalidated = JsonObject(row + ("evaluation_state" to JsonPrimitive("INVALIDATED")))
        assertFalse(GitHubAcceptanceWork.outputValidationPending(JsonObject(pending + ("acceptance_ledger" to JsonObject(ledger + ("requirements" to JsonArray(listOf(invalidated))))))))
        val revisions = ledger.getValue("revision_evidence") as JsonObject
        val previous = (revisions.getValue("receipts") as JsonArray).single() as JsonObject
        val newer = JsonObject(previous + mapOf("epoch" to JsonPrimitive(3), "receipt_id" to JsonPrimitive("new-observation")))
        val advanced = JsonObject(revisions + ("receipts" to JsonArray(listOf(previous, newer))))
        val advancedLedger = JsonObject(ledger + ("revision_evidence" to advanced))
        assertFalse(GitHubAcceptanceWork.outputValidationPending(JsonObject(pending + ("acceptance_ledger" to advancedLedger))))
    }
}

/** Native-format diagnostic plus the exact completed proof; shared with catalog integration tests. */
internal fun outputValidationReport(): JsonObject = buildJsonObject {
    val request = "d".repeat(64)
    val head = "a".repeat(40)
    put("binding", "accepted-task")
    put("request_digest", request)
    put("completion_verified", false)
    put("work_completion_verified", true)
    put("task_outcome", "PARTIAL")
    put("verification_failure", "FINAL_OUTPUT_JSON_FORMAT")
    put(
        "execution_ledger",
        buildJsonObject {
            put("schema", "github.execution-ledger.v1")
            put("unresolved_remote_outcomes", 0)
            put("recovery", "RESUME_UNFINISHED_WORK")
        }
    )
    put(
        "final_output",
        buildJsonObject {
            put("schema", "github.final-output.v1")
            put("kind", "JSON_OBJECT")
            put("status", "UNRESOLVED")
            put("failure_code", "FINAL_OUTPUT_JSON_FORMAT")
            put("verified_report_sha256", "e".repeat(64))
            put("binding", "accepted-task")
            put("accepted_request_sha256", request)
            put("source_head_sha", head)
            put("verification_epoch", 2)
        }
    )
    put(
        "acceptance_ledger",
        buildJsonObject {
            put("schema", "github.acceptance-ledger.v1")
            put("request_digest", request)
            put("completion_verified", true)
            put(
                "requirements",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", "result")
                            put("required", true)
                            put("state", "PASS")
                            put("receipt_ids", JsonArray(listOf(JsonPrimitive("verified-result"))))
                        }
                    )
                )
            )
            put(
                "revision_evidence",
                buildJsonObject {
                    put("schema", "github.revision-evidence.v1")
                    put(
                        "receipts",
                        JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("receipt_id", "verified-result")
                                    put("source_head_sha", head)
                                    put("epoch", 2)
                                    put("success", true)
                                    put("verification_eligible", true)
                                }
                            )
                        )
                    )
                }
            )
        }
    )
}
