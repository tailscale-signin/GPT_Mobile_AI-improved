package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

class GitHubProofAllocationTest {
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject
    private fun validationReceipt() = json(
        """{"tool":"github_ci","arguments":{"action":"runs"},"trusted":true,"success":true,"source_head_sha":"${"a".repeat(40)}","result":{"workflow_runs":[{"id":7,"head_sha":"${"a".repeat(40)}","status":"in_progress"}]}}"""
    )

    @Test fun diagnosticCriteriaDoNotHoldCallsNeededToReadTheirEvidence() {
        val contract = json("""{"effective_tool_call_limit":12,"acceptance_criteria":["Inspect source files","Identify correctness issues","Report validation results"]}""")
        val budget = GitHubChecklistBudget.checkpoint(emptyMap(), current = 2, acceptedContract = contract)
        assertEquals(3, GitHubChecklistBudget.pendingCriteria(contract, null))
        assertEquals(0, GitHubChecklistBudget.pendingProofCriteria(contract, null))
        assertEquals(JsonPrimitive(0), budget["verification_reserve"])
        assertEquals(JsonPrimitive(0), budget["proof_pending_criteria"])
        assertEquals(JsonPrimitive(true), budget["acquisition_allowed"])
        assertEquals(0, GitHubChecklistBudget.ordinaryVerificationReserve(12))
    }

    @Test fun onlyActionablePendingProofReservesCallsAndCompletedOrDeferredProofReleasesThem() {
        fun report(state: String, deferred: Boolean = false): JsonObject = buildJsonObject {
            put(
                "remaining_requirements",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", "validation")
                            put("state", state)
                            put("criterion_contract", json("""{"evidence_producer":"VALIDATION_JOBS"}"""))
                            if (deferred) put("pending_dependencies", JsonArray(listOf(JsonPrimitive("approved-revision"))))
                        }
                    )
                )
            )
        }
        val contract = json("""{"effective_tool_call_limit":12,"acceptance_criteria":["Run validation tests"]}""")
        assertEquals(1, GitHubChecklistBudget.pendingProofCriteria(contract, null))
        val receipts = mapOf("run" to validationReceipt())
        val pending = GitHubChecklistBudget.checkpoint(receipts, current = 2, acceptedContract = contract, verificationReport = report("NOT_TESTED"))
        assertEquals(JsonPrimitive(1), pending["proof_pending_criteria"])
        assertEquals(JsonPrimitive(1), pending["proof_actionable_criteria"])
        assertEquals(JsonPrimitive(2), pending["verification_reserve"])
        assertEquals(JsonPrimitive(false), pending["acquisition_allowed"])
        for (cleared in listOf(report("PASSED"), report("NOT_TESTED", deferred = true))) {
            val budget = GitHubChecklistBudget.checkpoint(receipts, current = 2, acceptedContract = contract, verificationReport = cleared)
            assertEquals(JsonPrimitive(0), budget["proof_pending_criteria"])
            assertEquals(JsonPrimitive(0), budget["verification_reserve"])
            assertEquals(JsonPrimitive(true), budget["acquisition_allowed"])
        }
    }

    @Test fun readOnlyValidationIntentDoesNotReserveCallsUntilAnActualTargetIsObserved() {
        val task = "Inspect source files and run validation tests and report validation results"
        assertEquals(1, GitHubChecklistBudget.requestedProofCriteria(task))
        val requirements = GitHubRequestCompletion.requirements(task)
        val contract = buildJsonObject {
            put("effective_tool_call_limit", 12)
            put("acceptance_criteria", JsonArray(requirements.map(::JsonPrimitive)))
            put("acceptance_contract", GitHubAcceptanceContract.json(task, requirements))
        }
        assertEquals(3, GitHubChecklistBudget.pendingCriteria(contract, null))
        assertEquals(1, GitHubChecklistBudget.pendingProofCriteria(contract, null))
        val unstarted = GitHubChecklistBudget.checkpoint(emptyMap(), current = 2, acceptedContract = contract)
        assertEquals(JsonPrimitive(0), unstarted["verification_reserve"])
        assertEquals(JsonPrimitive(0), unstarted["proof_actionable_criteria"])
        assertEquals(JsonPrimitive(true), unstarted["acquisition_allowed"])
        val observed = mapOf("run" to validationReceipt())
        assertEquals(1, GitHubChecklistBudget.actionableProofCriteria(observed, contract, null))
        assertEquals(JsonPrimitive(2), GitHubChecklistBudget.checkpoint(observed, current = 2, acceptedContract = contract)["verification_reserve"])
        assertEquals(0, GitHubChecklistBudget.ordinaryVerificationReserve(2, 1))
    }

    @Test fun stagedAndUncertainWritesRestoreTheirReserveButSourceReadsAndWrongRevisionChecksDoNot() {
        val contract = json("""{"effective_tool_call_limit":12,"acceptance_criteria":["Implement the source fix"]}""")
        val staged = json("""{"tool":"github_write","trusted":true,"success":true,"arguments":{},"result":{"status":"STAGED","stage_id":"stage-1","committed":false}}""")
        val unknown = json("""{"tool":"github_commit","trusted":true,"success":false,"dispatched":true,"remote_mutation":true,"execution":{"unknown_mutations":1},"result":{}}""")
        val legacyUnknown = JsonObject(unknown - "execution" + ("error_code" to JsonPrimitive("REMOTE_OUTCOME_UNKNOWN")))
        for (receipt in listOf(staged, unknown, legacyUnknown, JsonObject(unknown + ("verification_eligible" to JsonPrimitive(false))), validationReceipt())) {
            val restored = mapOf("work" to json(receipt.toString()))
            val budget = GitHubChecklistBudget.checkpoint(restored, current = 2, acceptedContract = contract)
            assertEquals(JsonPrimitive(2), budget["verification_reserve"])
            assertEquals(JsonPrimitive(false), budget["acquisition_allowed"])
        }
        val checks = validationReceipt()
        for (receipt in listOf(
            JsonObject(staged + ("trusted" to JsonPrimitive(false))),
            JsonObject(unknown + ("trusted" to JsonPrimitive(false))),
            JsonObject(checks + ("source_head_sha" to JsonPrimitive("b".repeat(40)))),
            JsonObject(checks + ("repository_role" to JsonPrimitive("READ_SOURCE"))),
            JsonObject(checks + ("result" to json("""{"workflow_runs":[]}"""))),
            json("""{"tool":"github_read","trusted":true,"success":true,"result":{"status":"STAGED","stage_id":"untrusted-source-field","committed":false}}"""),
            json("""{"tool":"github_write","trusted":true,"success":false,"dispatched":false,"remote_mutation":true,"result":{}}"""),
            json("""{"tool":"github_write","trusted":true,"success":false,"dispatched":true,"remote_mutation":true,"error_code":"HTTP_403","execution":{"accepted_mutations":0,"rejected_mutations":1,"unknown_mutations":0},"result":{}}""")
        )) {
            val budget = GitHubChecklistBudget.checkpoint(mapOf("read" to receipt), current = 2, acceptedContract = contract)
            assertEquals(JsonPrimitive(0), budget["verification_reserve"])
            assertEquals(JsonPrimitive(true), budget["acquisition_allowed"])
        }
    }

    @Test fun completedChecksAndPriorRevisionObservationsCannotReserveForUnstartedWork() {
        val contract = json("""{"effective_tool_call_limit":12,"acceptance_criteria":["Implement the next fix"]}""")
        val pending = validationReceipt()
        val completed = JsonObject(pending + ("result" to json("""{"workflow_runs":[{"id":7,"head_sha":"${"a".repeat(40)}","status":"completed","conclusion":"success"}]}""")))
        val nextRevision = json("""{"tool":"github_context","trusted":true,"success":true,"head_observation":true,"source_head_sha":"${"b".repeat(40)}","arguments":{"action":"resolve"},"result":{}}""")
        for (receipts in listOf(mapOf("complete" to completed), linkedMapOf("pending" to pending, "complete" to completed), linkedMapOf("pending" to pending, "selection" to nextRevision))) {
            val restored = receipts.mapValues { json(it.value.toString()) }
            assertEquals(JsonPrimitive(0), GitHubChecklistBudget.checkpoint(restored, current = 2, acceptedContract = contract)["verification_reserve"])
        }
        // A different pending target remains actionable when one target finishes.
        val another = JsonObject(pending + ("result" to json("""{"workflow_runs":[{"id":8,"head_sha":"${"a".repeat(40)}","status":"queued"}]}""")))
        assertEquals(JsonPrimitive(2), GitHubChecklistBudget.checkpoint(linkedMapOf("pending" to pending, "another" to another, "complete" to completed), current = 2, acceptedContract = contract)["verification_reserve"])
    }

    private fun compoundContract(task: String): JsonObject = buildJsonObject {
        val requirements = GitHubRequestCompletion.requirements(task)
        put("requested_actions", task)
        put("request_digest", GitHubEvidenceBook.digest(task))
        put("repository", "owner/repo")
        put("binding", "accepted-task")
        put("effective_tool_call_limit", 12)
        put("acceptance_criteria", JsonArray(requirements.map(::JsonPrimitive)))
        put("acceptance_contract", GitHubAcceptanceContract.json(task, requirements))
    }

    @Test fun compoundProofProducersCountTheirParentOnceAfterWorkIsObserved() {
        val task = "Examine correctness bugs, offer solutions and update the intelligence system"
        val contract = compoundContract(task)
        assertEquals(1, GitHubChecklistBudget.requestedProofCriteria(task))
        assertEquals(1, GitHubChecklistBudget.pendingProofCriteria(contract, null))
        assertEquals(1, GitHubChecklistBudget.pendingProofCriteria(JsonObject(contract - "acceptance_contract"), null))
        assertEquals(JsonPrimitive(0), GitHubChecklistBudget.checkpoint(emptyMap(), 2, acceptedContract = contract)["verification_reserve"])
        val observed = mapOf("run" to validationReceipt())
        val budget = GitHubChecklistBudget.checkpoint(observed, 2, acceptedContract = contract)
        assertEquals(JsonPrimitive(1), budget["proof_pending_criteria"])
        assertEquals(JsonPrimitive(1), budget["proof_actionable_criteria"])
        assertEquals(JsonPrimitive(2), budget["verification_reserve"])
        assertEquals(JsonPrimitive(12), budget["effective_call_limit"])
        assertEquals(JsonPrimitive(2), budget["remaining_calls"])
        assertEquals(JsonPrimitive(false), budget["acquisition_allowed"])
    }

    @Test fun completedDeferredOrUnacceptedSubordinateProofCannotHoldTheReserve() {
        val task = "Examine correctness bugs, offer solutions and update the intelligence system"
        val contract = compoundContract(task)
        val criterion = GitHubAcceptanceContract.criteria(task, listOf(task)).single()
        fun report(state: String, deferred: Boolean = false, id: String = criterion.id) = buildJsonObject {
            put(
                "requirements",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", id)
                            put("acceptance_state", "NOT_TESTED")
                            put("criterion_contract", json("""{"evidence_producer":"VALIDATION_JOBS"}"""))
                            put(
                                "proof_obligations",
                                JsonArray(
                                    criterion.proofObligations.map { proof ->
                                        JsonObject(
                                            proof.json() + buildJsonObject {
                                                put("acceptance_state", if (proof.phase == "VALIDATION") state else "PASS")
                                                if (deferred && proof.phase == "VALIDATION") put("pending_dependencies", JsonArray(listOf(JsonPrimitive("original-condition"))))
                                            }
                                        )
                                    }
                                )
                            )
                        }
                    )
                )
            )
        }
        val observed = mapOf("run" to validationReceipt())
        assertEquals(1, GitHubChecklistBudget.pendingProofCriteria(contract, report("NOT_TESTED")))
        for (cleared in listOf(report("PASS"), report("NOT_TESTED", deferred = true), report("NOT_TESTED", id = "unaccepted"))) {
            val budget = GitHubChecklistBudget.checkpoint(observed, 2, acceptedContract = contract, verificationReport = cleared)
            assertEquals(JsonPrimitive(0), budget["proof_pending_criteria"])
            assertEquals(JsonPrimitive(0), budget["verification_reserve"])
            assertEquals(JsonPrimitive(true), budget["acquisition_allowed"])
        }
        val conditional = "Examine correctness bugs and implement the fix only if the diagnosis confirms it is needed"
        val conditionalCriterion = GitHubAcceptanceContract.criteria(conditional, listOf(conditional)).single()
        val deferredProof = GitHubCriterionAcceptance.subordinateProof(conditionalCriterion, null, emptySet(), emptyMap(), 1000)
        val conditionalReport = buildJsonObject {
            put(
                "requirements",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", conditionalCriterion.id)
                            put("acceptance_state", "NOT_TESTED")
                            put("proof_obligations", deferredProof)
                        }
                    )
                )
            )
        }
        assertEquals(0, GitHubChecklistBudget.pendingProofCriteria(compoundContract(conditional), conditionalReport))
    }

    @Test fun taskBoundPrChecksRetainTheirReserveAfterAnExplicitComparisonBaseRead() {
        val task = "Examine bugs based on the latest PR branch and update the intelligence system"
        val contract = compoundContract(task)
        val base = "b".repeat(40)
        val head = "a".repeat(40)
        fun scoped(row: JsonObject) = JsonObject(row + json("""{"binding":"accepted-task","repository":"owner/repo","branch":"main","trusted":true,"success":true,"verification_eligible":true}"""))
        val receipts = linkedMapOf(
            "main-head" to scoped(json("""{"tool":"github_context","head_observation":true,"source_head_sha":"$base","arguments":{"action":"status"},"result":{"branch":"main","commit_sha":"$base"}}""")),
            "selected-pr" to scoped(json("""{"tool":"github_pr","arguments":{"action":"list","state":"open","per_page":100,"page":1,"verify_live":true},"result":{"items":[{"number":12,"state":"open"}],"has_more":false,"complete":true,"total_count":1}}""")),
            "pr-head" to scoped(json("""{"tool":"github_pr","arguments":{"action":"context","pull_number":12,"include_files":false,"include_checks":false,"verify_live":true},"result":{"pull_request":{"number":12,"head":{"ref":"feature/repair","sha":"$head","repo":{"full_name":"owner/repo"}},"base":{"ref":"main","sha":"$base","repo":{"full_name":"owner/repo"}}}}}""")),
            "pending-ci" to scoped(validationReceipt()),
            "read-base" to scoped(json("""{"tool":"github_read","source_head_sha":"$base","arguments":{"commit_sha":"$base"},"result":{"commit_sha":"$base"}}"""))
        )
        val binding = requireNotNull(GitHubReviewComparison.taskSourceBinding(task, receipts, repository = "owner/repo", binding = "accepted-task"))
        assertEquals(JsonPrimitive(head), binding["head_sha"])
        assertEquals(JsonPrimitive(2), GitHubChecklistBudget.checkpoint(receipts, 2, acceptedContract = contract)["verification_reserve"])
        val promptContract = JsonObject(contract - "requested_actions" - "binding")
        assertEquals(JsonPrimitive(2), GitHubChecklistBudget.checkpoint(receipts, 2, acceptedContract = promptContract)["verification_reserve"])
        val forged = JsonObject(contract + mapOf("request_digest" to JsonPrimitive("different-task"), "task_source_binding" to binding))
        assertEquals(JsonPrimitive(0), GitHubChecklistBudget.checkpoint(receipts, 2, acceptedContract = forged)["verification_reserve"])
        val later = scoped(json("""{"tool":"github_context","head_observation":true,"source_head_sha":"${"c".repeat(40)}","arguments":{"action":"resolve","branch":"feature/repair"},"result":{}}"""))
        receipts["pr-moved"] = JsonObject(later + ("branch" to JsonPrimitive("feature/repair")))
        assertEquals(JsonPrimitive(0), GitHubChecklistBudget.checkpoint(receipts, 2, acceptedContract = contract)["verification_reserve"])
    }

    @Test fun aDurablyCancelledProposalDoesNotRecreateItsReserveAfterRestoration() {
        val contract = json("""{"effective_tool_call_limit":12,"acceptance_criteria":["Implement the source fix"]}""")
        val staged = json("""{"tool":"github_write","trusted":true,"success":true,"dispatched":true,"remote_mutation":true,"execution":{"accepted_mutations":0,"unknown_mutations":0},"binding":"task","repository":"owner/repo","arguments":{"branch":"work","expected_head_sha":"${"a".repeat(40)}","commit_immediately":true},"result":{"status":"AWAITING_APPROVAL","engineering_task_id":"task-1","committed":false,"patch_digest":"digest-1"}}""")
        val cancelled = json("""{"tool":"github_context","trusted":true,"success":true,"binding":"task","repository":"owner/repo","evidence_origin":"LOCAL_DURABLE_APPROVAL_EVENT","local_resolution_event":"approval_card_rejected","arguments":{"action":"recovery","engineering_task_id":"task-1"},"result":{"engineering_task_id":"task-1","branch":"work","expected_head_sha":"${"a".repeat(40)}","patch_digest":"digest-1","native_task_state":"CANCELLED","approval_state":"CANCELLED_BEFORE_PUBLICATION","cancellation_confirmed":true,"remote_mutation_performed":false}}""")
        assertEquals(JsonPrimitive(2), GitHubChecklistBudget.checkpoint(mapOf("staged" to staged), current = 2, acceptedContract = contract)["verification_reserve"])
        val restored = linkedMapOf("staged" to json(staged.toString()), "cancelled" to json(cancelled.toString()))
        assertEquals(JsonArray(emptyList()), GitHubPendingApproval.snapshot(restored))
        val budget = GitHubChecklistBudget.checkpoint(restored, current = 2, acceptedContract = contract)
        assertEquals(JsonPrimitive(0), budget["verification_reserve"])
        assertEquals(JsonPrimitive(true), budget["acquisition_allowed"])
    }
}
