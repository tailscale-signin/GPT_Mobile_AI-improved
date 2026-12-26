package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentRunTerminalDiagnostics
import dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubRunAcceptanceTest {
    private val response = "The requested state was verified."

    private fun report(unresolved: Int = 0, passed: Boolean = true) = buildJsonObject {
        put("binding", "a".repeat(64))
        put("completion_verified", true)
        put("task_outcome", "COMPLETED")
        put("task_state", "COMPLETED")
        put("response_delivered", true)
        put("response_sha256", GitHubEvidenceBook.digest(response))
        put("evidence_retention_complete", true)
        put(
            "acceptance_ledger",
            buildJsonObject {
                put("completion_verified", passed)
                put(
                    "requirements",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("required", true)
                                put("state", if (passed) "PASS" else "NOT_TESTED")
                            }
                        )
                    )
                )
            }
        )
        put(
            "execution_ledger",
            buildJsonObject {
                put("requested_task", "VERIFIED_COMPLETE")
                put("unresolved_remote_outcomes", unresolved)
                put("receipt_count", 2)
            }
        )
    }

    private fun assess(report: JsonObject = report(), text: String = response): GitHubRunAcceptance.Assessment = requireNotNull(
        GitHubRunAcceptance.assess(GitHubRunAcceptance.capture(report, "run", 7, 1, 2), "run", 7, 1, 2, text)
    )

    @Test fun readableExportIncludesOnlyBoundCountsAndReviewedRevisions() {
        val base = "e".repeat(40)
        val head = "f".repeat(40)
        val input = buildJsonObject {
            report().forEach { (key, value) -> put(key, value) }
            put(
                "review_state",
                buildJsonObject {
                    put("base_sha", base)
                    put("head_sha", head)
                    put("private", "sensitive draft")
                }
            )
        }
        val receipt = GitHubRunAcceptance.capture(input, "run", 7, 1, 2)
        fun export(fence: Long, content: String, completed: Boolean) =
            dev.chungjungsoo.gptmobile.presentation.ui.chat.githubExportVerification(receipt, "run", fence, 1, 2, content, completed)
        val rendered = export(7, response, true)
        assertTrue(rendered.startsWith("Complete · 1 of 1"))
        assertTrue("$base..$head" in rendered)
        assertTrue("sensitive draft" !in rendered)
        assertTrue(export(8, response, true).startsWith("Verification unavailable"))
        assertTrue(export(7, response, false).startsWith("Incomplete"))
        assertTrue(export(7, "replaced", true).startsWith("Incomplete"))
    }

    private fun savedDecision(reconcile: Boolean = false) = GitHubRunAcceptance.capture(
        buildJsonObject {
            report(passed = false).forEach { (key, value) -> put(key, value) }
            put("completion_verified", false)
            put("task_state", "WAITING_FOR_USER")
            put("task_outcome", "BLOCKED")
            put("requires_reconciliation", reconcile)
        },
        "run",
        7,
        1,
        2
    )

    @Test fun readableExportKeepsSavedDecisionsWaitingEvenWithMissingDiagnosticPages() {
        val receipt = savedDecision()
        for (checkpoint in listOf(receipt, JsonObject(receipt - "diagnostic_projection"))) {
            val rendered = dev.chungjungsoo.gptmobile.presentation.ui.chat.githubExportVerification(checkpoint, "run", 7, 1, 2, response, false)
            assertTrue(rendered.startsWith("Waiting for a decision · 0 of 1"))
        }
    }

    @Test fun readableExportPrioritizesReconciliationOverSavedDecisionsEvenWithZeroPendingReceipts() {
        val receipt = savedDecision(reconcile = true)
        assertEquals(JsonPrimitive(0), receipt["unresolved_remote_outcomes"])
        val rendered = dev.chungjungsoo.gptmobile.presentation.ui.chat.githubExportVerification(receipt, "run", 7, 1, 2, response, false)
        assertTrue(rendered.startsWith("Remote result pending · 0 of 1"))
    }

    @Test fun deliveredAcceptanceReachesTerminalDiagnosticsWithExactEvidenceIdentity() {
        val acceptance = assess()
        assertEquals("VERIFIED", acceptance.verification)
        assertEquals(GitHubRunAcceptance.key("run", 7), acceptance.evidenceId)
        assertEquals(1, acceptance.requiredCriteria)
        assertEquals(1, acceptance.verifiedCriteria)
        assertEquals("VERIFIED", AgentRunTerminalDiagnostics.from(AgentRunStatus.COMPLETED, null, acceptance).taskVerification)
    }

    @Test fun aTaskScopedVerdictCannotVerifyAnotherRunFenceOrMessage() {
        val checkpoint = GitHubRunAcceptance.capture(report(), "run", 7, 1, 2)
        assertNull(GitHubRunAcceptance.assess(checkpoint, "other", 7, 1, 2, response))
        assertNull(GitHubRunAcceptance.assess(checkpoint, "run", 8, 1, 2, response))
        assertNull(GitHubRunAcceptance.assess(checkpoint, "run", 7, 9, 2, response))
        assertNull(GitHubRunAcceptance.assess(checkpoint, "run", 7, 1, 3, response))
    }

    @Test fun missingCriteriaRetentionOrDeliveryProofCannotPass() {
        assertEquals("PARTIAL", assess(report(passed = false)).verification)
        for (field in listOf("response_delivered", "evidence_retention_complete")) {
            assertEquals(field, "PARTIAL", assess(JsonObject(report() + (field to JsonPrimitive(false)))).verification)
        }
        assertEquals("PARTIAL", assess(JsonObject(report() - "execution_ledger")).verification)
        assertEquals("PARTIAL", assess(text = "The response was truncated").verification)
    }

    @Test fun zeroCriteriaExplainsMissingContractPlanAndExplicitNonApplicabilityWithoutPassing() {
        val empty = JsonObject(
            report() + (
                "acceptance_ledger" to buildJsonObject {
                    put("requirements", JsonArray(emptyList()))
                    put("completion_verified", true)
                }
                )
        )
        val contract = buildJsonObject {
            put("schema", "github.task-contract.v1")
            put("binding", "a".repeat(64))
            put("acceptance_criteria", JsonArray(emptyList()))
        }
        val notApplicable = JsonObject(
            empty + (
                "acceptance_ledger" to buildJsonObject {
                    put(
                        "requirements",
                        JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("required", false)
                                    put("state", "NOT_APPLICABLE")
                                }
                            )
                        )
                    )
                }
                )
        )
        for ((verdict, expected) in listOf(
            empty to "MISSING_CONTRACT",
            JsonObject(empty + (GitHubAcceptanceExplanation.KEY to GitHubAcceptanceExplanation.record(empty, contract))) to "MISSING_PLAN",
            notApplicable to "NOT_APPLICABLE"
        )) {
            val acceptance = assess(verdict)
            assertEquals(0, acceptance.requiredCriteria)
            assertEquals(0, acceptance.verifiedCriteria)
            assertEquals("PARTIAL", acceptance.verification)
            assertEquals(JsonPrimitive(expected), acceptance.explanation?.get("acceptance_empty_reason"))
            assertTrue(GitHubRunAcceptance.diagnosticLines(acceptance).first().contains(expected))
            assertThrows(IllegalStateException::class.java) { GitHubRunAcceptance.requireCompletion(true, true, acceptance) }
        }
    }

    @Test fun zeroCriteriaSeparatesFailedExtractionFromItsOriginalProviderFailure() {
        val empty = JsonObject(
            report() + mapOf(
                "acceptance_ledger" to buildJsonObject { put("requirements", JsonArray(emptyList())) },
                GitHubAcceptancePublicationEvidence.KEY to GitHubAcceptancePublicationEvidence.record(GitHubAcceptancePublicationEvidence.Source.CLAIM_EXTRACTION, 2, "draft", GitHubAcceptancePublicationEvidence.Extraction.FAILED, 1)
            )
        )
        assertEquals(JsonPrimitive("EXTRACTION_FAILED"), assess(empty).explanation?.get("acceptance_empty_reason"))
        val original = buildJsonObject {
            put("code", "BILLING_UNAVAILABLE")
            put("failed_stage", "response_stream")
        }
        val acceptance = assess(JsonObject(empty + ("original_failure" to original)))
        assertEquals(JsonPrimitive("PRIMARY_FAILURE"), acceptance.explanation?.get("acceptance_empty_reason"))
        assertEquals(JsonPrimitive("FAILED"), acceptance.explanation?.get("acceptance_extraction_state"))
        val failure = ProfileFailureRecord("BILLING_UNAVAILABLE", false, phase = "response_stream", dispatched = true)
        val terminal = AgentRunTerminalDiagnostics.from(AgentRunStatus.PARTIAL, failure, acceptance)
        assertEquals("BILLING_UNAVAILABLE", terminal.reason)
        assertEquals("response_stream", terminal.stage)
        assertEquals("PARTIAL", terminal.taskVerification)
    }

    @Test fun explicitReconciliationFenceSurvivesAnEmptyReceiptCounterAndMissingDiagnosticPages() {
        val source = JsonObject(report() + ("requires_reconciliation" to JsonPrimitive(true)))
        val captured = GitHubRunAcceptance.capture(source, "run", 7, 1, 2)
        val acceptance = requireNotNull(GitHubRunAcceptance.assess(captured, "run", 7, 1, 2, response))
        assertEquals(0, acceptance.unresolvedOutcomes)
        assertEquals("UNKNOWN_OUTCOME", acceptance.verification)
        assertEquals(JsonPrimitive("PARTIAL"), captured["task_state"])
        assertEquals(JsonPrimitive("PARTIAL"), captured["task_outcome"])
        assertEquals("PARTIAL", acceptance.taskState)
        assertEquals("PARTIAL", acceptance.taskOutcome)
        assertEquals("RECONCILIATION_REQUIRED", acceptance.stopCode)
        val terminal = AgentRunTerminalDiagnostics.from(AgentRunStatus.COMPLETED, null, acceptance)
        assertEquals("RECONCILE_TOOL_RECEIPTS", terminal.recoveryAction)
        assertEquals(false, terminal.retryable)
        assertEquals("PARTIAL", terminal.taskOutcome)
        val legacy = JsonObject(
            captured - "diagnostic_projection" + mapOf(
                "task_state" to JsonPrimitive("COMPLETED"),
                "task_outcome" to JsonPrimitive("COMPLETED"),
                "stop_code" to JsonPrimitive("GITHUB_TASK_INCOMPLETE"),
                "approval_state" to JsonPrimitive("WAITING_FOR_APPROVAL")
            )
        )
        val restored = requireNotNull(GitHubRunAcceptance.assess(legacy, "run", 7, 1, 2, response))
        assertEquals("UNKNOWN_OUTCOME", restored.verification)
        assertEquals("PARTIAL", restored.taskState)
        assertEquals("PARTIAL", restored.taskOutcome)
        assertEquals("RECONCILIATION_REQUIRED", restored.stopCode)
        assertEquals("WAITING_FOR_APPROVAL", restored.approvalState)
        assertEquals(false, restored.diagnosticsComplete)
        val failure = assertThrows(IllegalStateException::class.java) {
            GitHubRunAcceptance.requireCompletion(true, true, restored)
        }
        assertTrue(failure.message.orEmpty().startsWith("RECONCILIATION_REQUIRED:"))
    }

    @Test fun causalReconciliationFieldMustBeAnActualBooleanAndCannotRetainPrivatePayloads() {
        val report = buildJsonObject {
            put("failure_code", "GITHUB_TASK_INCOMPLETE")
            put("requires_reconciliation", true)
        }
        val valid = requireNotNull(GitHubCausalFailure.capture(report))
        assertEquals(valid, GitHubCausalFailure.retained(valid))
        assertEquals(JsonPrimitive(true), valid["requires_reconciliation"])
        assertEquals(
            JsonObject(valid - "requires_reconciliation"),
            GitHubCausalFailure.retained(JsonObject(valid - "requires_reconciliation"))
        )
        for (malformed in listOf(
            JsonPrimitive("true"),
            JsonPrimitive(1),
            buildJsonObject { put("private_payload", "must not be retained") },
            JsonArray(listOf(JsonPrimitive("private payload")))
        )) {
            assertNull(GitHubCausalFailure.retained(JsonObject(valid + ("requires_reconciliation" to malformed))))
        }
    }

    @Test fun explicitUnknownMutationCannotBecomeVerifiedFromFlowCompletion() {
        val acceptance = assess(report(unresolved = 1))
        val terminal = AgentRunTerminalDiagnostics.from(AgentRunStatus.COMPLETED, null, acceptance)
        assertEquals("UNKNOWN_OUTCOME", terminal.executionState)
        assertEquals("UNKNOWN_OUTCOME", terminal.taskVerification)
    }

    @Test fun measuredPartialVerificationDoesNotInventUnknownRemoteDispatch() {
        val acceptance = assess(report(passed = false))
        val failure = ProfileFailureRecord.fromProvider("Task incomplete", "GITHUB_TASK_INCOMPLETE")
        val terminal = AgentRunTerminalDiagnostics.from(AgentRunStatus.PARTIAL, failure, acceptance)
        assertEquals("PARTIAL", terminal.taskVerification)
        assertEquals("OBSERVED", terminal.executionState)
        assertEquals("verification", terminal.stage)
        assertEquals("NOT_RECORDED", AgentRunTerminalDiagnostics.from(AgentRunStatus.PARTIAL, failure).executionState)
    }

    @Test fun aMissingOrInvalidPublicationReceiptRejectsTheTerminalCompletionBeforeCommit() {
        GitHubRunAcceptance.requireCompletion(completed = true, acceptanceExpected = false, acceptance = null)
        GitHubRunAcceptance.requireCompletion(completed = false, acceptanceExpected = true, acceptance = null)
        GitHubRunAcceptance.requireCompletion(completed = true, acceptanceExpected = true, acceptance = assess())
        for (acceptance in listOf(null, assess(text = "Truncated after publication"), assess(report(unresolved = 1)))) {
            assertThrows(IllegalStateException::class.java) { GitHubRunAcceptance.requireCompletion(completed = true, acceptanceExpected = true, acceptance = acceptance) }
        }
    }

    @Test fun processRestartCannotTurnAMissingOrUnreadableDurableReceiptIntoUnmeasuredChat() = runTest {
        for (payload in listOf(null, GitHubRunAcceptance.capture(report(), "another-run", 7, 1, 2))) {
            val read = GitHubRunAcceptance.readForCommit("run", 7, 1, 2, response, expectedInMemory = false, recordExists = { true }, load = { payload })
            assertTrue(read.expected)
            assertNull(read.acceptance)
            assertThrows(IllegalStateException::class.java) { GitHubRunAcceptance.requireCompletion(true, read.expected, read.acceptance) }
        }
        val chat = GitHubRunAcceptance.readForCommit("chat", 7, 1, 2, response, expectedInMemory = false, recordExists = { false }, load = { null })
        GitHubRunAcceptance.requireCompletion(true, chat.expected, chat.acceptance)
        val failure = runCatching {
            GitHubRunAcceptance.readForCommit("run", 7, 1, 2, response, expectedInMemory = false, recordExists = { throw java.io.IOException("Storage unavailable") }, load = { null })
        }.exceptionOrNull()
        assertTrue(failure is java.io.IOException)
    }

    @Test fun pendingApprovalRemainsDistinctAndRetainsItsIndependentStopFields() {
        val pending = JsonObject(
            report() + mapOf(
                "task_outcome" to JsonPrimitive("WAITING_FOR_APPROVAL"),
                "task_state" to JsonPrimitive("WAITING_FOR_APPROVAL"),
                "stop_code" to JsonPrimitive("WAITING_FOR_APPROVAL"),
                "approval_state" to JsonPrimitive("WAITING_FOR_APPROVAL"),
                "blocking_condition" to JsonPrimitive("WAITING_FOR_APPROVAL"),
                "execution_ledger" to buildJsonObject {
                    put("requested_task", "WAITING_FOR_APPROVAL")
                    put("unresolved_remote_outcomes", 0)
                    put("receipt_count", 2)
                    put(
                        "pending_approvals",
                        JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("engineering_task_id", "task-123")
                                    put("card_id", "github-approval-task-123")
                                    put("state", "WAITING_FOR_APPROVAL")
                                    put("branch", "codex-self-test/fixture")
                                }
                            )
                        )
                    )
                }
            )
        )
        val captured = GitHubRunAcceptance.capture(pending, "run", 7, 1, 2)
        val acceptance = requireNotNull(GitHubRunAcceptance.assess(captured, "run", 7, 1, 2, response))
        assertEquals("WAITING_FOR_APPROVAL", acceptance.verification)
        assertEquals("WAITING_FOR_APPROVAL", acceptance.taskState)
        assertEquals("WAITING_FOR_APPROVAL", acceptance.stopCode)
        assertEquals("WAITING_FOR_APPROVAL", acceptance.approvalState)
        assertEquals("WAITING_FOR_APPROVAL", acceptance.taskOutcome)
        assertTrue(GitHubRunAcceptance.diagnosticLines(acceptance).first().contains("WAITING_FOR_APPROVAL"))
        val failure = assertThrows(IllegalStateException::class.java) {
            GitHubRunAcceptance.requireCompletion(true, true, acceptance)
        }
        assertTrue(failure.message.orEmpty().contains("WAITING_FOR_APPROVAL"))
    }

    @Test fun explicitRejectionSurvivesCaptureAsASeparateNonSuccessfulOutcome() {
        val requirements = JsonArray(
            (1..65).map { index ->
                buildJsonObject {
                    put("id", "criterion-$index")
                    put("requirement", "Verify criterion $index")
                    put("required", true)
                    put("state", "PASS")
                }
            }
        )
        val incompleteDiagnostics = buildJsonObject {
            put("completion_verified", true)
            put("requirements", requirements)
            put("diagnostic_projection", GitHubAcceptanceDiagnostics.snapshot(GitHubAcceptanceLedger.snapshot(requirements = requirements)))
        }
        val rejected = JsonObject(
            report() + mapOf(
                "task_outcome" to JsonPrimitive("REJECTED"),
                "task_state" to JsonPrimitive("REJECTED"),
                "stop_code" to JsonPrimitive("APPROVAL_REJECTED"),
                "approval_state" to JsonPrimitive("REJECTED"),
                "acceptance_ledger" to incompleteDiagnostics,
                "execution_ledger" to buildJsonObject {
                    put("requested_task", "REJECTED")
                    put("unresolved_remote_outcomes", 0)
                    put("receipt_count", 2)
                    put("pending_approvals", JsonArray(emptyList()))
                    put(
                        "resolved_approvals",
                        JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("task_id", "task-123")
                                    put("branch", "codex-self-test/fixture")
                                    put("expected_head_sha", "a".repeat(40))
                                    put("patch_digest", "b".repeat(64))
                                    put("state", "REJECTED")
                                    put("decision_outcome", "REJECTED")
                                    put("local_resolution_event", "approval_card_rejected")
                                    put("remote_state_verified", false)
                                }
                            )
                        )
                    )
                }
            )
        )
        val acceptance = assess(rejected)
        assertEquals("REJECTED", acceptance.verification)
        assertEquals(false, acceptance.diagnosticsComplete)
        assertEquals("REJECTED", acceptance.taskState)
        assertEquals("APPROVAL_REJECTED", acceptance.stopCode)
        assertEquals("REJECTED", acceptance.approvalState)
        assertEquals("REJECTED", acceptance.taskOutcome)
        val terminal = AgentRunTerminalDiagnostics.from(AgentRunStatus.PARTIAL, null, acceptance)
        assertEquals("REJECTED", terminal.executionState)
        assertEquals("REJECTED", terminal.taskVerification)
        assertEquals("RECONCILE_FIXTURE_AFTER_APPROVAL_REJECTION", terminal.recoveryAction)
        val failure = assertThrows(IllegalStateException::class.java) {
            GitHubRunAcceptance.requireCompletion(true, true, acceptance)
        }
        assertTrue(failure.message.orEmpty().contains("APPROVAL_REJECTED"))
    }

    @Test fun allAcceptancePagesSurviveRunCaptureAssessmentAndExport() {
        val requirements = JsonArray(
            (1..109).map { index ->
                buildJsonObject {
                    put("id", "criterion-$index")
                    put("requirement", "Verify criterion $index")
                    put("status", "UNTESTED")
                    put("acceptance_state", "NOT_TESTED")
                }
            }
        )
        val completeLedger = GitHubAcceptanceLedger.attach(
            buildJsonObject {
                put("requirements", requirements)
                put("capabilities", JsonArray(emptyList()))
            }
        ).getValue("acceptance_ledger").jsonObject
        val source = JsonObject(report(passed = false) + ("acceptance_ledger" to completeLedger))
        val acceptance = requireNotNull(
            GitHubRunAcceptance.assess(
                GitHubRunAcceptance.capture(source, "run", 7, 1, 2),
                "run",
                7,
                1,
                2,
                response
            )
        )
        assertEquals(109, (acceptance.diagnostics?.get("criterion_count") as? JsonPrimitive)?.intOrNull)
        assertEquals(2, acceptance.diagnosticPages.size)
        assertTrue(acceptance.diagnosticsComplete)
        val lines = GitHubRunAcceptance.diagnosticLines(acceptance, "run")
        assertTrue(lines.first().contains("\"total\":109"))
        assertTrue(lines.first().contains("\"omitted\":0"))
        assertEquals(109, lines.count { it.contains("github.acceptance-criterion.v1") })
        val events = GitHubRunAcceptance.diagnosticEvents(acceptance, "run")
        assertEquals(109, events.size)
        assertEquals(109, events.map { it["criterion_id_digest"] }.distinct().size)
        assertTrue(events.all { it["runId"] == "run" && it["criterion_state"] == "NOT_TESTED" })
        assertTrue(events.all { it["criterion_id_digest"].toString().matches(Regex("[a-f0-9]{64}")) })
        assertTrue(events.none { "criterion_label" in it || "requirement" in it || "evidence_receipt_digests" in it })
    }

    @Test fun incompleteDiagnosticPagesProducePartialEvidenceInsteadOfAcceptance() {
        val requirements = JsonArray(
            (1..109).map { index ->
                buildJsonObject {
                    put("id", "criterion-$index")
                    put("requirement", "Verify criterion $index")
                    put("status", "UNTESTED")
                    put("acceptance_state", "NOT_TESTED")
                }
            }
        )
        val ledger = GitHubAcceptanceLedger.snapshot(requirements = requirements)
        val partialAcceptance = buildJsonObject {
            put("completion_verified", true)
            put("requirements", requirements)
            put("diagnostic_projection", GitHubAcceptanceDiagnostics.snapshot(ledger))
        }
        val source = JsonObject(report(passed = false) + ("acceptance_ledger" to partialAcceptance))
        val captured = GitHubRunAcceptance.capture(source, "run", 7, 1, 2)
        val acceptance = requireNotNull(GitHubRunAcceptance.assess(captured, "run", 7, 1, 2, response))
        assertEquals("PARTIAL_EVIDENCE", acceptance.verification)
        assertEquals(false, acceptance.diagnosticsComplete)
        assertTrue(GitHubRunAcceptance.diagnosticLines(acceptance).first().contains("\"omitted\":45"))
        val error = assertThrows(IllegalStateException::class.java) {
            GitHubRunAcceptance.requireCompletion(true, true, acceptance)
        }
        assertTrue(error.message.orEmpty().contains("PARTIAL_EVIDENCE"))
    }
}
