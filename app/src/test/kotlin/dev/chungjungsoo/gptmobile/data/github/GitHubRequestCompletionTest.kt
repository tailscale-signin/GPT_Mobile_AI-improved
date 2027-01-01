package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubRequestCompletionTest {
    private val sha = "a".repeat(40)
    private val task = "Implement the feature"

    @Test fun implementationCoverageQuestionRequiresPinnedImplementationSourceInsteadOfWorkflowInventory() {
        val question = "Would you say the below has all the implemented changes and if not what would be recommended?"
        val request = "$question\n:\nWorked for 35m 31s\n# Implementation update\nFix the context.\nMerge the PR and publish the release."
        assertEquals(listOf(question), GitHubRequestCompletion.requirements(request))
        val claim = buildJsonObject {
            put("kind", "fact")
            put("status", "VERIFIED")
            put("receipt_id", "evidence")
        }
        val answer = buildJsonObject {
            put("requirement_claims", buildJsonObject { put(GitHubRequestCompletion.id(question), JsonArray(listOf(JsonPrimitive(0)))) })
        }
        fun assess(evidence: JsonObject) = GitHubRequestCompletion.evaluate(request, listOf(claim), answer, mapOf("evidence" to evidence))
        val inventory = receipt("runs", buildJsonObject { put("total_count", 3) })
        val blocked = assess(inventory)
        assertEquals(JsonPrimitive("READ_ONLY"), blocked["task_kind"])
        assertEquals(JsonPrimitive(false), blocked["completion_verified"])
        val row = blocked.getValue("requirements").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("CRITERION_SPECIFIC_ACCEPTANCE"), row["acceptance_evaluator_branch"])
        assertEquals(JsonPrimitive("PINNED_SOURCE_ASSESSMENT_REQUIRED"), row["acceptance_mismatch"])
        assertTrue(row.getValue("acceptance").toString().contains("source windows"))

        fun source(path: String) = buildJsonObject {
            put("trusted", true)
            put("success", true)
            put("verification_eligible", true)
            put("tool", "github_read")
            put("arguments", JsonObject(emptyMap()))
            put("source_head_sha", sha)
            put(
                "result",
                buildJsonObject {
                    put("commit_sha", sha)
                    put(
                        "items",
                        JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("path", path)
                                    put("sha", "b".repeat(40))
                                    put("expected_blob_sha", "b".repeat(40))
                                    put("commit_sha", sha)
                                    put("start_line", 1)
                                    put("end_line", 1)
                                    put("total_lines", 1)
                                    put("content", "fun implementedBehavior() = verifyPinnedContext()")
                                    put("range_complete", true)
                                }
                            )
                        )
                    )
                }
            )
        }
        assertEquals(JsonPrimitive(false), assess(source("AGENTS.md"))["completion_verified"])
        assertEquals(JsonPrimitive(false), assess(JsonObject(source("Feature.kt") + ("source_head_sha" to JsonPrimitive("c".repeat(40)))))["completion_verified"])
        val supported = assess(source("Feature.kt"))
        assertEquals(JsonPrimitive("READ_ONLY"), supported["task_kind"])
        assertEquals(JsonPrimitive(true), supported["completion_verified"])
        assertFalse(supported.toString().contains("implementation_receipts"))
        assertFalse(supported.toString().contains("test_receipts"))
    }

    @Test fun reviewingAWrittenImplementationPlanDoesNotRequireExecutingOrPublishingIt() {
        val request = "Review this written implementation plan."
        val claim = buildJsonObject {
            put("kind", "recommendation")
            put("status", "INFERRED")
        }
        val result = GitHubRequestCompletion.evaluate(request, listOf(claim), JsonObject(emptyMap()), emptyMap())
        assertEquals(JsonPrimitive("READ_ONLY"), result["task_kind"])
        assertEquals(JsonPrimitive(true), result["completion_verified"])
        assertEquals(JsonPrimitive("INFORMATIONAL_CLAIMS"), result.getValue("requirements").jsonArray.single().jsonObject["acceptance_evaluator_branch"])
    }

    @Test fun anInformationalAnswerWithoutCollectedEvidenceRequestsAReadAndRemainsUnverified() {
        val request = "Explain the selected repository implementation"
        val claims = List(2) {
            buildJsonObject {
                put("kind", "not_measured")
                put("status", "NOT_MEASURED")
                put("subject", "Repository source was not observed")
            }
        }
        val result = GitHubRequestCompletion.evaluate(request, claims, JsonObject(emptyMap()), emptyMap())
        val row = result.getValue("requirements").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("READ_ONLY"), result["task_kind"])
        assertEquals(JsonPrimitive("INFORMATIONAL_CLAIMS"), row["acceptance_evaluator_branch"])
        assertEquals(JsonPrimitive("ACCEPTANCE_EVIDENCE_MISSING"), row["acceptance_mismatch"])
        assertEquals(JsonPrimitive("NOT_TESTED"), row["acceptance_state"])
        assertEquals(JsonPrimitive("PARTIAL"), result["task_outcome"])
        assertEquals(JsonPrimitive(false), result["completion_verified"])
        assertTrue(row.getValue("acceptance").toString().contains("No repository observations were collected"))
        assertTrue(row.getValue("acceptance").toString().contains("authorized source read"))
    }

    @Test fun unmappedAcceptanceRecordsItsActualEvaluatorWithoutInventingExecutionEvidence() {
        val claims = listOf(buildJsonObject { put("status", "VERIFIED") })
        val result = GitHubRequestCompletion.evaluate(task, claims, JsonObject(emptyMap()), mapOf("read" to receipt("status", JsonObject(emptyMap()))))
        val row = result.getValue("requirements").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(false), result["completion_verified"])
        assertEquals(JsonPrimitive("SUBORDINATE_PROOF_ACCEPTANCE"), row["acceptance_evaluator_branch"])
        assertEquals(JsonPrimitive("SUBORDINATE_PROOF_REQUIRED"), row["acceptance_mismatch"])
        assertEquals(JsonPrimitive(0), row["eligible_receipt_count"])
        assertEquals(JsonPrimitive(0), row["excluded_receipt_count"])
        assertEquals(JsonPrimitive("LINKED_CRITERION_EVIDENCE"), row["receipt_count_scope"])
        assertFalse(row.containsKey("expected_operation"))
        val retained = GitHubAcceptanceLedger.attach(result).getValue("acceptance_ledger").jsonObject.getValue("requirements").jsonArray.single().jsonObject
        for (key in listOf("acceptance_evaluator_branch", "acceptance_mismatch", "eligible_receipt_count", "excluded_receipt_count", "receipt_count_scope", "receipt_exclusion_reasons")) assertEquals(row[key], retained[key])
    }

    @Test fun acceptanceDistinguishesMissingClaimsFromIneligibleLinkedReceipts() {
        val request = "Review this saved GitHub session"
        val noClaims = GitHubRequestCompletion.evaluate(request, emptyList(), JsonObject(emptyMap()), emptyMap())
        val absent = noClaims.getValue("requirements").jsonArray.first().jsonObject
        assertEquals(JsonPrimitive("INFORMATIONAL_CLAIMS"), absent["acceptance_evaluator_branch"])
        assertEquals(JsonPrimitive("NO_MATCHING_CLAIMS"), absent["acceptance_mismatch"])
        val claims = listOf("missing", "untrusted", "failed").map { id ->
            buildJsonObject {
                put("kind", "fact")
                put("status", "VERIFIED")
                put("receipt_id", id)
            }
        }
        val receipts = mapOf(
            "untrusted" to receipt("status", JsonObject(emptyMap()), trusted = false),
            "failed" to JsonObject(receipt("status", JsonObject(emptyMap())) + ("success" to JsonPrimitive(false)))
        )
        val result = GitHubRequestCompletion.evaluate(request, claims, JsonObject(emptyMap()), receipts)
        val rejected = result.getValue("requirements").jsonArray.first().jsonObject
        assertEquals(JsonPrimitive(false), result["completion_verified"])
        assertEquals(JsonPrimitive("LINKED_RECEIPT_INELIGIBLE"), rejected["acceptance_mismatch"])
        assertEquals(JsonPrimitive(0), rejected["eligible_receipt_count"])
        assertEquals(JsonPrimitive(3), rejected["excluded_receipt_count"])
        assertEquals(setOf(JsonPrimitive("MISSING_IDENTITY"), JsonPrimitive("UNVERIFIED"), JsonPrimitive("NOT_SUCCESSFUL")), rejected.getValue("receipt_exclusion_reasons").jsonArray.toSet())
        assertTrue(rejected.getValue("receipt_ids").jsonArray.isEmpty())
    }

    @Test fun ciDiagnosisRequiresMappedClaimEvidenceWithoutRequestingAPublishedImplementation() {
        val request = GitHubWorkflowPreset.selected("diagnose_ci").prompt()
        val ids = GitHubRequestCompletion.requirements(request).map(GitHubRequestCompletion::id)
        val disputedClaim = buildJsonObject {
            put("kind", "fact")
            put("receipt_id", "ci")
            put("pointer", "/conclusion")
            put("value", "success")
        }
        val diagnosis = buildJsonObject {
            put("claims", JsonArray(listOf(disputedClaim)))
            put("requirement_claims", buildJsonObject { ids.forEach { put(it, JsonArray(listOf(JsonPrimitive(0)))) } })
            put("acceptance", buildJsonObject { ids.forEach { put(it, buildJsonObject { put("implementation_receipts", JsonArray(listOf(JsonPrimitive("other")))) }) } })
        }
        val ci = receipt("status", buildJsonObject { put("conclusion", "failure") })
        val (text, report) = GitHubEvidencePolicy.render(diagnosis, mapOf("ci" to ci, "other" to ci), 1000, 0, request)
        val rows = report.getValue("remaining_requirements").jsonArray.map { it.jsonObject }
        assertEquals(4, rows.size)
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        for (row in rows) {
            assertEquals(JsonPrimitive("BLOCKED"), row["acceptance_state"])
            assertEquals(JsonPrimitive("INFORMATIONAL_CLAIMS"), row["acceptance_evaluator_branch"])
            assertEquals(JsonPrimitive("UNSUPPORTED_CLAIMS"), row["acceptance_mismatch"])
            assertEquals(JsonArray(listOf(JsonPrimitive("ci"))), row["receipt_ids"])
            assertFalse("implementation_receipts" in row)
        }
        assertTrue("Check the claims mapped to this requirement against their cited observations" in text)
        assertFalse("published implementation" in text)
    }

    @Test fun compoundChangeRequestsCannotCompleteFromAnUnrelatedReadFact() {
        for (request in listOf("Review the repository and implement feature X", "Can you inspect this repository and then fix the bug?", "Read README.md; update the repository docs", "What changed? Please fix the bug", "Explain the architecture and implement the feature")) {
            assertFalse(request, GitHubRequestCompletion.informational(request))
            assertTrue(request, GitHubRequestCompletion.requiresRepositoryEvidence(request))
            val claims = listOf(buildJsonObject { put("status", "VERIFIED") })
            val result = GitHubRequestCompletion.evaluate(request, claims, JsonObject(emptyMap()), mapOf("read" to receipt("status", JsonObject(emptyMap()))))
            assertFalse(request, result["completion_verified"] == JsonPrimitive(true))
        }
    }

    @Test fun knowledgeQuestionsAndQuotedCommandsDoNotRequestRepositoryWork() {
        for (request in listOf("Explain how to create a branch and push commits", "Review this log: \"then deploy the branch\"", "Review this comment: 'fix the repository and run tests'", "Review this example:\n```text\nimplement the feature\n```", "Review this excerpt:\n> Update the repository and run tests")) {
            assertTrue(request, GitHubRequestCompletion.informational(request))
            assertFalse(request, GitHubRequestCompletion.requiresRepositoryEvidence(request))
        }
    }

    @Test fun sessionReviewRequiresEvidenceLinkedFindingsAndLabeledRecommendations() {
        val task = "Review this saved GitHub session and give recommendations."
        assertTrue(GitHubRequestCompletion.informational(task))
        val requirements = GitHubRequestCompletion.requirements(task)
        val taskId = GitHubRequestCompletion.id(requirements.first())
        val findingId = GitHubRequestCompletion.id(requirements.single { it.startsWith("Evidence-backed findings") })
        val recommendationId = GitHubRequestCompletion.id(requirements.single { it.startsWith("Recommendations are clearly labeled") })
        val claims = listOf(
            buildJsonObject {
                put("kind", "fact")
                put("status", "VERIFIED")
                put("receipt_id", "live-read")
            },
            buildJsonObject {
                put("kind", "recommendation")
                put("status", "INFERRED")
                put("sources", JsonArray(listOf(buildJsonObject { put("receipt_id", "live-read") })))
            }
        )
        val answer = buildJsonObject {
            put(
                "requirement_claims",
                buildJsonObject {
                    put(taskId, JsonArray(listOf(JsonPrimitive(0), JsonPrimitive(1))))
                    put(findingId, JsonArray(listOf(JsonPrimitive(0))))
                    put(recommendationId, JsonArray(listOf(JsonPrimitive(1))))
                }
            )
        }
        val result = GitHubRequestCompletion.evaluate(task, claims, answer, mapOf("live-read" to receipt("status", JsonObject(emptyMap()))))
        assertTrue(result["completion_verified"] == JsonPrimitive(true))
        val rows = (result["requirements"] as JsonArray).filterIsInstance<JsonObject>()
        assertEquals(JsonArray(listOf(JsonPrimitive("live-read"))), rows.single { it["id"] == JsonPrimitive(findingId) }["receipt_ids"])
        val unlinked = GitHubRequestCompletion.evaluate(task, claims, answer, emptyMap())
        assertFalse(unlinked["completion_verified"] == JsonPrimitive(true))
        assertTrue(unlinked.toString().contains("missing_evidence_ids"))
    }

    private fun receipt(action: String, data: JsonObject, trusted: Boolean = true) = buildJsonObject {
        put("trusted", trusted)
        put("success", true)
        put("tool", if (action == "commit") "github_write" else "github_ci")
        put("source_head_sha", sha)
        put("arguments", buildJsonObject { put("action", action) })
        put("result", data)
    }

    private fun jobs(attempt: Int, conclusion: String = "success", run: Int = 7) = buildJsonObject {
        put("run_id", run)
        put("run_attempt", attempt)
        put("head_sha", sha)
        put("page", 1)
        put("has_more", false)
        put("total_count", 1)
        put(
            "jobs",
            JsonArray(
                listOf(
                    buildJsonObject {
                        put("id", 9)
                        put("name", "Unit tests")
                        put("status", "completed")
                        put("conclusion", conclusion)
                    }
                )
            )
        )
    }

    private fun completed(extra: JsonObject? = null, selectedAttempt: Int = 1, requirement: String = task): Boolean {
        val records = linkedMapOf(
            "commit" to receipt(
                "commit",
                buildJsonObject {
                    put("sha", sha)
                    put("committed", true)
                }
            ),
            "tests" to receipt("jobs", jobs(selectedAttempt))
        )
        extra?.let { records["newer"] = it }
        val answer = buildJsonObject {
            put(
                "acceptance",
                buildJsonObject {
                    put(
                        GitHubRequestCompletion.id(requirement),
                        buildJsonObject {
                            put("implementation_receipts", JsonArray(listOf(JsonPrimitive("commit"))))
                            put("test_receipts", JsonArray(listOf(JsonPrimitive("tests"))))
                        }
                    )
                }
            )
        }
        val claims = listOf(buildJsonObject { put("status", "VERIFIED") })
        return GitHubRequestCompletion.evaluate(requirement, claims, answer, records)["completion_verified"] == JsonPrimitive(true)
    }

    @Test fun passingCodeAndTestReceiptsDoNotProveAnUnmappedHandsetCondition() {
        assertTrue(completed())
        assertFalse(completed(requirement = "Implement the feature only after the handset caption trial passes"))
    }

    @Test fun newerFailedJobAttemptInvalidatesSelectedEarlierSuccess() {
        assertFalse(completed(receipt("jobs", jobs(2, "failure"))))
    }

    @Test fun newerRunObservationInvalidatesSelectedEarlierSuccess() {
        assertFalse(
            completed(
                receipt(
                    "status",
                    buildJsonObject {
                        put("id", 7)
                        put("head_sha", sha)
                        put("run_attempt", 2)
                        put("status", "in_progress")
                    }
                )
            )
        )
    }

    @Test fun acceptedRerunInvalidatesEarlierSuccessBeforeNewJobsExist() {
        assertFalse(
            completed(
                receipt(
                    "rerun",
                    buildJsonObject {
                        put("run_id", 7)
                        put("status", "accepted")
                        put("previous_run_attempt", 1)
                        put("expected_run_attempt", 2)
                    }
                )
            )
        )
    }

    @Test fun runListObservationInvalidatesEarlierSuccess() {
        assertFalse(
            completed(
                receipt(
                    "runs",
                    buildJsonObject {
                        put(
                            "workflow_runs",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("id", 7)
                                        put("run_attempt", 2)
                                    }
                                )
                            )
                        )
                    }
                )
            )
        )
    }

    @Test fun unrelatedAndUntrustedAttemptsDoNotInvalidateCurrentSuccess() {
        assertTrue(completed(receipt("jobs", jobs(2, run = 8))))
        assertTrue(completed(receipt("jobs", jobs(2), trusted = false)))
        assertTrue(completed())
    }

    @Test fun latestAttemptSuccessfulJobsCanEstablishAcceptance() {
        assertTrue(
            completed(
                receipt(
                    "status",
                    buildJsonObject {
                        put("id", 7)
                        put("run_attempt", 2)
                    }
                ),
                selectedAttempt = 2
            )
        )
    }

    @Test fun aGoodLinkCannotMaskAnAbsentClaimOrAnUnresolvedReceipt() {
        val request = "Explain the selected repository implementation"
        val claim = buildJsonObject {
            put("kind", "fact")
            put("status", "VERIFIED")
            put("receipt_id", "current")
        }
        fun report(claims: List<JsonObject>, vararg references: Int): JsonObject {
            val answer = buildJsonObject {
                put("requirement_claims", buildJsonObject { put(GitHubRequestCompletion.id(request), JsonArray(references.map(::JsonPrimitive))) })
            }
            val current = receipt("status", JsonObject(emptyMap()))
            val unsettled = JsonObject(current + ("requires_reconciliation" to JsonPrimitive(true)))
            return GitHubRequestCompletion.evaluate(request, claims, answer, mapOf("current" to current, "unsettled" to unsettled))
        }
        assertEquals(JsonPrimitive(true), report(listOf(claim), 0)["completion_verified"])
        assertEquals(JsonPrimitive(false), report(listOf(claim), 0, 2)["completion_verified"])
        for (id in listOf("missing", "unsettled")) {
            val result = report(listOf(claim, JsonObject(claim + ("receipt_id" to JsonPrimitive(id)))), 0, 1)
            assertEquals(JsonPrimitive(false), result["completion_verified"])
            val requirement = result.getValue("requirements").jsonArray.single().jsonObject
            assertEquals(JsonPrimitive("LINKED_RECEIPT_INELIGIBLE"), requirement["acceptance_mismatch"])
            assertEquals(JsonPrimitive(1), requirement["eligible_receipt_count"])
            assertEquals(JsonPrimitive(1), requirement["excluded_receipt_count"])
        }
    }

    @Test fun onlyARequestForTheGapItselfIsAnsweredByNamingTheGap() {
        for (text in listOf("Report validation observed and remaining uncertainty.", "List the untested parts", "State what is not yet verified")) assertTrue(text, GitHubRequestCompletion.reportsRemainingGaps(text))
        for (text in listOf("Fix the missing permission", "Run every untested module", "Report the CI result")) assertFalse(text, GitHubRequestCompletion.reportsRemainingGaps(text))
    }
}
