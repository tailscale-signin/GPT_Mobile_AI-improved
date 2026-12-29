package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.GitHubNextActionPolicy
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubAcceptanceWorkTest {
    @Test fun genericMissingObservationCanOnlyRecoverReadOnlyProof() {
        val missing = JsonObject(
            row("source", producer = "SOURCE_OBSERVATION") + mapOf(
                "acceptance_evaluator_branch" to JsonPrimitive("INFORMATIONAL_CLAIMS"),
                "acceptance_mismatch" to JsonPrimitive("NO_MATCHING_CLAIMS"),
                "eligible_receipt_count" to JsonPrimitive(0),
                "blocker_code" to JsonPrimitive("REQUIRED_OPERATION_BLOCKED")
            )
        )
        assertTrue(GitHubAcceptanceWork.readOnlyGap(missing))
        assertEquals(listOf("github_search", "github_read"), GitHubAcceptanceWork.step(missing)?.tools)
        val report = buildJsonObject { put("requirements", JsonArray(listOf(missing))) }
        val decision = GitHubNextActionPolicy.decide(report) { operation, _ -> operation == "github_read" }
        assertEquals(GitHubNextActionPolicy.Action.ACQUIRE, decision.action)
        assertEquals(listOf("github_read"), decision.focus?.operations)
        val uncertain = JsonObject(report + ("execution_ledger" to buildJsonObject { put("unresolved_remote_outcomes", 1) }))
        val reconcile = GitHubNextActionPolicy.decide(uncertain) { _, _ -> true }
        assertEquals(GitHubNextActionPolicy.Action.RECONCILE, reconcile.action)
        val blocked = listOf(
            "eligible_receipt_count" to JsonPrimitive(1),
            "eligible_receipt_count" to JsonPrimitive("0"),
            "blocker_code" to JsonPrimitive("APPROVAL_REQUIRED"),
            "evaluation_state" to JsonPrimitive("INVALIDATED"),
            "waiting_for_approval" to JsonPrimitive(true),
            "pending_dependencies" to JsonArray(listOf(JsonPrimitive("earlier"))),
            "criterion_contract" to buildJsonObject { put("evidence_producer", "REVISION_AND_TESTS") },
            "proof_obligations" to JsonArray(listOf(buildJsonObject { put("state", "BLOCKED") }))
        )
        for (change in blocked) {
            assertFalse(change.first, GitHubAcceptanceWork.readOnlyGap(JsonObject(missing + change)))
        }
    }

    @Test fun missingCiClaimsWithZeroEligibleReceiptsSelectReadOnlyProofAcquisition() {
        val missing = JsonObject(
            row("ci") + mapOf(
                "acceptance_evaluator_branch" to JsonPrimitive("INFORMATIONAL_CLAIMS"),
                "acceptance_mismatch" to JsonPrimitive("NO_MATCHING_CLAIMS"),
                "eligible_receipt_count" to JsonPrimitive(0),
                "blocker_code" to JsonPrimitive("REQUIRED_OPERATION_BLOCKED")
            )
        )
        val step = requireNotNull(GitHubAcceptanceWork.step(missing))
        assertEquals(listOf("github_ci"), step.tools)
        assertTrue(step.action.contains("do not rerun jobs"))
        val approval = JsonObject(missing + ("blocker_code" to JsonPrimitive("APPROVAL_REQUIRED")))
        assertTrue(GitHubAcceptanceWork.step(approval)?.tools?.isEmpty() == true)
    }

    @Test fun unmatchedRequestSpecificClaimsRequireExplicitMappingWithoutDispatch() {
        val missing = JsonObject(
            row("answer", producer = "REQUEST_SPECIFIC") + mapOf(
                "acceptance_evaluator_branch" to JsonPrimitive("ACCEPTANCE_MAPPING_REQUIRED"),
                "acceptance_mismatch" to JsonPrimitive("NO_MATCHING_CLAIMS"),
                "eligible_receipt_count" to JsonPrimitive(0)
            )
        )
        val step = requireNotNull(GitHubAcceptanceWork.step(missing))
        assertTrue(step.action.contains("exact accepted clause"))
        assertTrue(step.tools.isEmpty())
        val denied = JsonObject(missing + ("blocker_code" to JsonPrimitive("APPROVAL_REQUIRED")))
        assertTrue(GitHubAcceptanceWork.step(denied)?.action?.contains("permission") == true)
    }

    @Test fun unknownOperationBlockerRequiresInspectionBeforeRetry() {
        val blocked = JsonObject(row("operation") + ("blocker_code" to JsonPrimitive("BLOCKER_DETAIL_NOT_RECORDED")))
        val step = requireNotNull(GitHubAcceptanceWork.step(blocked))
        assertTrue(step.action.contains("operation receipts"))
        assertTrue(step.tools.isEmpty())
    }

    @Test fun incompleteMessageNamesBlockedWorkflowPrerequisiteInsteadOfGenericFailure() {
        val blocked = JsonObject(row("ci") + ("blocker_code" to JsonPrimitive("WORKFLOW_RUN_OR_JOB_REQUIRED")))
        val report = buildJsonObject {
            put("task_outcome", "BLOCKED")
            put("requirements", JsonArray(listOf(blocked)))
        }
        val message = GitHubExecutionContinuation.incompleteMessage(report, emptyMap())
        assertTrue(message.contains("workflow run and executed job"))
        val uncertain = JsonObject(report + ("requires_reconciliation" to JsonPrimitive(true)))
        assertTrue(GitHubExecutionContinuation.incompleteMessage(uncertain, emptyMap()).contains("saved remote operation"))
    }

    @Test fun explicitPrerequisitesOverrideGenericProducerWithoutGrantingMutation() {
        fun blocked(code: String) = JsonObject(row("criterion", producer = "REVISION_AND_TESTS") + ("blocker_code" to JsonPrimitive(code)))
        assertEquals(listOf("github_ci"), GitHubAcceptanceWork.step(blocked("WORKFLOW_RUN_OR_JOB_REQUIRED"))?.tools)
        assertEquals(listOf("github_issue"), GitHubAcceptanceWork.step(blocked("MILESTONE_ID_REQUIRED"))?.tools)
        assertEquals(listOf("github_pr"), GitHubAcceptanceWork.step(blocked("PULL_REQUEST_ID_REQUIRED"))?.tools)
        assertEquals(listOf("github_context", "github_read"), GitHubAcceptanceWork.step(blocked("REPOSITORY_INPUT_REQUIRED"))?.tools)
        for (code in listOf("APPROVAL_REQUIRED", "OPERATION_FAILED", "CONTINUATION_REQUIRED", "LIVE_EVIDENCE_REQUIRED", "OPERATION_IDENTITY_REQUIRED")) {
            assertTrue(code, GitHubAcceptanceWork.step(blocked(code))?.tools?.isEmpty() == true)
        }
    }

    @Test fun graphAndReleasePrerequisitesSelectBoundedReadFamilies() {
        fun blocked(code: String) = JsonObject(row("criterion", producer = "REVISION_AND_TESTS") + ("blocker_code" to JsonPrimitive(code)))
        for (code in listOf("GRAPH_INDEX_REQUIRED", "GRAPH_INDEX_UNCONFIRMED")) {
            val step = requireNotNull(GitHubAcceptanceWork.step(blocked(code)))
            assertEquals(listOf("repository_graph"), step.tools)
            assertTrue(step.action.contains("status"))
        }
        assertEquals(listOf("repository_graph", "github_read"), GitHubAcceptanceWork.step(blocked("GRAPH_INPUT_REQUIRED"))?.tools)
        assertEquals(listOf("github_release"), GitHubAcceptanceWork.step(blocked("RELEASE_OR_TAG_REQUIRED"))?.tools)
        assertEquals(listOf("github_ci"), GitHubAcceptanceWork.step(blocked("CHECK_SUBSCRIPTION_REQUIRED"))?.tools)
        assertTrue(GitHubAcceptanceWork.step(blocked("APPROVAL_REQUIRED"))?.tools?.isEmpty() == true)
    }

    private fun row(id: String, state: String = "BLOCKED", producer: String = "VALIDATION_JOBS") = buildJsonObject {
        put("id", id)
        put("state", state)
        put("criterion", "Verify $id")
        put("criterion_contract", buildJsonObject { put("evidence_producer", producer) })
    }

    @Test fun untestedRequirementWithNoLiveToolCanTargetAReadWithoutGrantingPermission() {
        val pending = JsonObject(row("ci", "NOT_TESTED") + ("blocker_code" to JsonPrimitive("MATCHING_EVIDENCE_MISSING")))
        val publication = GitHubAcceptancePublicationEvidence.record(
            GitHubAcceptancePublicationEvidence.Source.CLAIM_EXTRACTION,
            45,
            "draft",
            GitHubAcceptancePublicationEvidence.Extraction.COMPLETED,
            2,
            advertisedToolCount = 0
        )
        val report = buildJsonObject {
            put("verification_failure", "GITHUB_TASK_INCOMPLETE")
            put(GitHubAcceptancePublicationEvidence.KEY, publication)
            put("requirements", JsonArray(listOf(row("done", "PASS"), pending)))
        }
        val target = GitHubAcceptanceWork.outstanding(report).single()
        assertTrue(GitHubAcceptanceWork.readOnlyGap(target))
        assertEquals(listOf("github_ci"), GitHubAcceptanceWork.step(target)?.tools)
        assertFalse(GitHubAcceptanceWork.recoverableProofGap(target))
        val hint = requireNotNull(GitHubAcceptanceWork.readerGuidance(report, target) { false })
        assertTrue(hint.contains("check saved evidence first"))
        assertTrue(GitHubAcceptanceWork.readerGuidance(report, target) { true }!!.contains("out of date"))
        assertFalse("resume_allowed" in report || "completion_verified" in report)
        for (count in listOf(null, JsonPrimitive(1), JsonPrimitive("0"))) {
            val field = "acceptance_advertised_tool_count"
            val changed = JsonObject(if (count == null) publication - field else publication + (field to count))
            val unknown = JsonObject(report + (GitHubAcceptancePublicationEvidence.KEY to changed))
            assertEquals(null, GitHubAcceptanceWork.readerGuidance(unknown, target) { false })
        }
    }

    @Test fun missingSubordinateReadRemainsActionableWithoutOverridingAnApproval() {
        fun target(proof: JsonObject) = JsonObject(
            row("parent", "NOT_TESTED", "REQUEST_SPECIFIC") + buildJsonObject {
                put("acceptance_mismatch", "SUBORDINATE_PROOF_REQUIRED")
                put("blocker_code", "MATCHING_EVIDENCE_MISSING")
                put("proof_obligations", JsonArray(listOf(proof)))
            }
        )
        val proof = buildJsonObject {
            put("acceptance_state", "NOT_TESTED")
            put("evidence_producer", "VALIDATION_JOBS")
        }
        assertTrue(GitHubAcceptanceWork.readOnlyGap(target(proof)))
        assertEquals("VALIDATION_JOBS", GitHubAcceptanceWork.pendingProducer(target(proof)))
        assertEquals(listOf("github_ci"), GitHubAcceptanceWork.step(target(proof))?.tools)
        val denied = target(JsonObject(proof + ("waiting_for_approval" to JsonPrimitive(true))))
        assertFalse(GitHubAcceptanceWork.readOnlyGap(denied))
        assertTrue(GitHubAcceptanceWork.step(denied)?.tools?.isEmpty() == true)
        val edit = target(JsonObject(proof + ("evidence_producer" to JsonPrimitive("REVISION_AND_TESTS"))))
        assertFalse(GitHubAcceptanceWork.readOnlyGap(edit))
    }

    @Test fun lateUnverifiedClauseKeepsItsIdentityAndRequiresEvidenceBeforeAnyNewAction() {
        val task = "Inspect the source and close issue #17"
        val clause = "close issue #17"
        val proof = buildJsonObject {
            put("parent_criterion_id", "parent")
            put("id", "condition")
            put("text", clause)
            put("phase", "ACCEPTED_CONDITIONS")
            put("evidence_producer", "REQUEST_SPECIFIC")
            put("conditional", false)
            put("execution_authority", false)
            put("acceptance_state", "NOT_TESTED")
        }
        val pending = JsonObject(
            row("parent", "NOT_TESTED", "REQUEST_SPECIFIC") + buildJsonObject {
                put("criterion", task)
                put("acceptance_mismatch", "SUBORDINATE_PROOF_REQUIRED")
                put("eligible_receipt_count", 1)
                put("excluded_receipt_count", 0)
                put("proof_obligations", JsonArray(listOf(proof)))
            }
        )
        val report = buildJsonObject {
            put("requirements", JsonArray((1..9).map { row("earlier-$it") } + listOf(pending)))
            put(
                "next_action_decision",
                buildJsonObject {
                    put("schema", "github.next-action.v1")
                    put("mode", "ACTIVE")
                    put("action", "REUSE_EVIDENCE")
                    put("criterion_digest", GitHubEvidenceBook.digest("parent"))
                }
            )
        }
        assertTrue(GitHubAcceptanceWork.reuseLinkedEvidence(pending))
        assertTrue(requireNotNull(GitHubAcceptanceWork.step(pending)).tools.isEmpty())
        val prompt = GitHubExecutionContinuation.prompt(task, task, emptyMap(), report)
        assertTrue(prompt.contains("\"proof_clause\":\"close issue #17\""))
        assertTrue(prompt.contains("\"execution_authority\":false"))
        assertEquals(10, GitHubAcceptanceWork.outstanding(report).size)
        val denied = JsonObject(pending + ("blocker_code" to JsonPrimitive("APPROVAL_REQUIRED")))
        assertFalse(GitHubAcceptanceWork.reuseLinkedEvidence(denied))
        val conditional = JsonObject(proof + ("conditional" to JsonPrimitive(true)))
        assertFalse(GitHubAcceptanceWork.reuseLinkedEvidence(JsonObject(pending + ("proof_obligations" to JsonArray(listOf(conditional))))))
        val forged = JsonObject(proof + ("text" to JsonPrimitive("close issue #19")))
        val changed = JsonObject(pending + ("proof_obligations" to JsonArray(listOf(forged))))
        assertFalse(GitHubAcceptanceWork.projection(listOf(changed), task).toString().contains("close issue #19"))
    }

    @Test fun untestedReadHintsRespectPermissionsPrerequisitesAndMutationBoundaries() {
        val row = row("ci", "NOT_TESTED")
        assertTrue(GitHubAcceptanceWork.readOnlyGap(row))
        for (blocked in listOf(
            row("edit", "NOT_TESTED", "REVISION_AND_TESTS"),
            row("completed", "PASS"),
            JsonObject(row + ("blocker_code" to JsonPrimitive("APPROVAL_REQUIRED"))),
            JsonObject(row + ("pending_dependencies" to JsonArray(listOf(JsonPrimitive("decision"))))),
            JsonObject(row + ("evaluation_state" to JsonPrimitive("INVALIDATED"))),
            JsonObject(row + ("acceptance_mismatch" to JsonPrimitive("UNRESOLVED_USER_DECISION"))),
            JsonObject(row + ("proof_obligations" to JsonArray(listOf(JsonObject(row + ("waiting_for_approval" to JsonPrimitive(true)))))))
        )) {
            assertFalse(blocked.toString(), GitHubAcceptanceWork.readOnlyGap(blocked))
        }
    }

    @Test fun independentWorkLeadsAndVerifiedRowsStayOutOfThePlan() {
        val waiting = JsonObject(row("report") + ("pending_dependencies" to JsonArray(listOf(JsonPrimitive("tests")))))
        val denied = JsonObject(row("denied") + ("blocker_code" to JsonPrimitive("APPROVAL_REQUIRED")))
        val finished = JsonObject(row("done", "PASS") + ("required" to JsonPrimitive(true)))
        val optional = JsonObject(row("optional") + ("required" to JsonPrimitive(false)))
        val report = buildJsonObject { put("acceptance_ledger", buildJsonObject { put("requirements", JsonArray(listOf(waiting, denied, finished, optional, row("tests")))) }) }
        val rows = GitHubAcceptanceWork.outstanding(report)
        assertEquals(listOf("tests", "report", "denied"), rows.map { (it["id"] as JsonPrimitive).content })
        val page = GitHubAcceptanceWork.projection(rows, limit = 2)
        assertEquals(JsonPrimitive(1), page["omitted"])
        val work = (page.getValue("criteria") as JsonArray).map { it.jsonObject }
        assertEquals(JsonArray(listOf(JsonPrimitive("github_ci"))), work.first()["tool_families"])
        assertFalse(work.last().containsKey("tool_families"))
        assertEquals(JsonPrimitive(true), work.last()["deferred"])
        assertTrue(GitHubAcceptanceWork.step(denied)?.tools?.isEmpty() == true)
    }

    @Test fun replayIncludesOnlyActionableCriteriaAndTheirTransitiveDependencies() {
        fun rowWithLinks(id: String, state: String, vararg prerequisites: String) = JsonObject(
            row(id, state) + mapOf(
                "receipt_ids" to JsonArray(listOf(JsonPrimitive("evidence-$id"))),
                "criterion_contract" to buildJsonObject { put("depends_on", JsonArray(prerequisites.map(::JsonPrimitive))) }
            )
        )
        val denied = JsonObject(rowWithLinks("denied", "BLOCKED", "private") + ("blocker_code" to JsonPrimitive("APPROVAL_REQUIRED")))
        val rows = listOf(rowWithLinks("release", "FAIL", "test"), rowWithLinks("test", "PASS", "source"), rowWithLinks("source", "PASS", "test"), denied, rowWithLinks("private", "PASS"), rowWithLinks("other", "PASS"))
        val report = buildJsonObject { put("acceptance_ledger", buildJsonObject { put("requirements", JsonArray(rows)) }) }
        assertEquals(setOf("evidence-release", "evidence-test", "evidence-source"), GitHubAcceptanceWork.replayReceiptIds(report))
    }

    @Test fun restoredFlatVerdictUsesCanonicalRowsForReceiptPriority() {
        fun linked(id: String, state: String) = JsonObject(row(id, state) + ("receipt_ids" to JsonArray(listOf(JsonPrimitive("ev-$id")))))
        val target = JsonObject(linked("answer", "BLOCKED") + ("pending_dependencies" to JsonArray(listOf(JsonPrimitive("source")))))
        val denied = JsonObject(linked("private", "BLOCKED") + ("blocker_code" to JsonPrimitive("APPROVAL_REQUIRED")))
        val full = JsonArray(listOf(target, linked("source", "PASS"), denied, linked("other", "PASS")))
        val projected = JsonArray(listOf(linked("answer", "BLOCKED"), linked("private", "BLOCKED")))
        val flat = buildJsonObject {
            put("requirements", full)
            put("remaining_requirements", projected)
        }
        assertEquals(setOf("ev-answer", "ev-source"), GitHubAcceptanceWork.replayReceiptIds(flat))
        assertEquals(setOf("ev-answer"), GitHubAcceptanceWork.replayReceiptIds(buildJsonObject { put("remaining_requirements", JsonArray(listOf(target, denied))) }))
        assertTrue(GitHubAcceptanceWork.replayReceiptIds(JsonObject(flat + ("acceptance_ledger" to JsonPrimitive("damaged")))).isEmpty())
        val conflicting = JsonObject(flat + ("requirements" to JsonArray(full + target)))
        assertTrue(GitHubAcceptanceWork.replayReceiptIds(conflicting).isEmpty())
    }

    @Test fun canonicalInventoryCannotReviveStaleProjectedCriteria() {
        val stale = JsonArray(listOf(row("completed", "BLOCKED")))
        val canonical = JsonArray(listOf(row("completed", "PASS"), row("pending", "BLOCKED")))
        val flat = buildJsonObject {
            put("requirements", canonical)
            put("remaining_requirements", stale)
        }
        assertEquals(listOf("pending"), GitHubAcceptanceWork.outstanding(flat).map { it.getValue("id").toString().trim('"') })
        val malformed = JsonObject(flat + ("acceptance_ledger" to JsonPrimitive("invalid")))
        assertTrue(GitHubAcceptanceWork.outstanding(malformed).isEmpty())
        val ledgerWithoutRows = JsonObject(flat + ("acceptance_ledger" to JsonObject(emptyMap())))
        assertTrue(GitHubAcceptanceWork.outstanding(ledgerWithoutRows).isEmpty())
    }

    @Test fun invalidInventoryDoesNotSupplyWorkOrReplayReceipts() {
        val linked = JsonObject(row("pending") + ("receipt_ids" to JsonArray(listOf(JsonPrimitive("ev")))))
        val invalid = listOf(
            JsonArray(listOf(linked, linked)),
            JsonArray(listOf(linked, JsonPrimitive("broken"))),
            JsonArray(listOf(linked, row(""))),
            JsonArray(listOf(linked, JsonObject(row("numeric") + ("id" to JsonPrimitive(12)))))
        )
        for (rows in invalid) {
            val report = buildJsonObject { put("requirements", rows) }
            assertTrue(GitHubAcceptanceWork.inventoryMalformed(report))
            assertTrue(GitHubAcceptanceWork.outstanding(report).isEmpty())
            assertTrue(GitHubAcceptanceWork.replayReceiptIds(report).isEmpty())
        }
        val valid = buildJsonObject { put("requirements", JsonArray(listOf(linked))) }
        assertFalse(GitHubAcceptanceWork.inventoryMalformed(valid))
        assertEquals(setOf("ev"), GitHubAcceptanceWork.replayReceiptIds(valid))
        assertFalse(GitHubAcceptanceWork.inventoryMalformed(JsonObject(emptyMap())))
    }

    @Test fun advisoryClausesMustAccountForTheWholeOriginalRequirement() {
        val left = "The parser should log missing symbols"
        val right = "the settings should show the selected profile"
        val task = "$left and $right"
        fun plan(first: String, second: String) = buildJsonObject {
            put("steps", JsonArray(listOf(first, second).map { buildJsonObject { put("criterion", it) } }))
        }
        val proposals = plan(left, right)
        val bound = requireNotNull(GitHubAcceptanceContract.semanticSteps(task, proposals))
        assertEquals(listOf(left, right), GitHubRequestCompletion.requirements(task, null, bound))
        assertEquals(listOf(task), GitHubRequestCompletion.requirements(task, null, JsonObject(bound + ("request_digest" to JsonPrimitive("different")))))
        assertTrue(GitHubAcceptanceContract.semanticSteps("$task only after approval", proposals) == null)
        assertTrue(GitHubAcceptanceContract.semanticSteps("$left after tests and $right", proposals) == null)
        assertTrue(GitHubAcceptanceContract.semanticSteps(task, plan(right, left)) == null)
        assertTrue(GitHubAcceptanceContract.semanticSteps(task, plan(left, "publish the change")) == null)
    }

    @Test fun existingProofIsRemappedBeforeAcquiringMoreEvidence() {
        val uncovered = JsonObject(row("test") + ("acceptance_mismatch" to JsonPrimitive("NO_MATCHING_CLAIMS")))
        val observed = JsonObject(uncovered + ("eligible_receipt_count" to JsonPrimitive(1)))
        assertEquals(listOf("github_ci"), GitHubAcceptanceWork.step(uncovered)?.tools)
        assertTrue(GitHubAcceptanceWork.step(observed)?.tools?.isEmpty() == true)
    }
}
