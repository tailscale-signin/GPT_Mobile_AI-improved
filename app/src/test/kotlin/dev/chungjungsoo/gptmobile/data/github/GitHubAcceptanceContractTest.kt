package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubAcceptanceContractTest {
    @Test fun diagnoseCurrentCiDoesNotRequireSourceAnalysisOrReruns() {
        assertEquals(GitHubAcceptanceContract.Producer.REQUEST_SPECIFIC, GitHubAcceptanceContract.producer("Diagnose CI failures on the selected revision."))
        assertEquals(GitHubAcceptanceContract.Producer.DEFECT_ANALYSIS, GitHubAcceptanceContract.producer("Diagnose source code failures"))
        assertEquals(GitHubAcceptanceContract.Producer.REVISION_AND_TESTS, GitHubAcceptanceContract.producer("Fix CI failures"))
    }

    @Test fun legacyAcceptanceAddsExactIntentWithoutRenewingLimitsAndNeverReplacesAnAlteredContract() {
        val request = "Inspect source and plan the fix. Do not commit or push."
        val requirements = GitHubRequestCompletion.requirements(request)
        val current = GitHubAcceptanceContract.json(request, requirements)
        val legacy = buildJsonObject {
            put("requested_actions", request)
            put("request_digest", GitHubEvidenceBook.digest(request))
            put("acceptance_criteria", JsonArray(requirements.map(::JsonPrimitive)))
            put("acceptance_contract", JsonObject(current - "intent_contract"))
            put("accepted_at_ms", 1000)
            put("deadline_at_ms", 61000)
            put("tool_call_limit", 48)
        }
        val restored = GitHubAcceptanceContract.refineRetained(legacy)
        assertEquals(JsonObject(legacy - "acceptance_contract"), JsonObject(restored - "acceptance_contract"))
        assertEquals(current, restored["acceptance_contract"])
        val changed = JsonObject(current + ("intent_contract" to GitHubTaskIntent.compile("Commit and push the fix.")))
        val corrupted = JsonObject(legacy + ("acceptance_contract" to changed))
        assertEquals(corrupted, GitHubAcceptanceContract.refineRetained(corrupted))
    }

    @Test fun headingsWithOrWithoutMarkdownNeverBecomeObligationsIncludingAfterRestore() {
        for (heading in listOf("Acceptance criteria", "Acceptance criteria:", "## Acceptance Criteria", "**Acceptance criteria:**")) {
            val prompt = "Inspect the repository instructions\n$heading\n- Fix all issues"
            // Bulk repair still requires a complete, independently observed issue inventory.
            // Removing presentation headings must not discard that derived proof obligation.
            val expected = listOf(
                "Inspect the repository instructions",
                "Fix all issues",
                GitHubIssueRemediation.INVENTORY_REQUIREMENT
            )
            assertEquals(expected, GitHubRequestCompletion.requirements(prompt))
            val old = listOf(expected.first(), heading) + expected.drop(1)
            val contract = buildJsonObject {
                put("requested_actions", prompt)
                put("request_digest", GitHubEvidenceBook.digest(prompt))
                put("acceptance_criteria", JsonArray(old.map(::JsonPrimitive)))
                put("acceptance_contract", GitHubAcceptanceContract.json(prompt, old))
                put("deadline_at_ms", 12345)
            }
            val restored = GitHubAcceptanceContract.refineRetained(contract)
            assertEquals(JsonArray(expected.map(::JsonPrimitive)), restored["acceptance_criteria"])
            assertEquals(contract["deadline_at_ms"], restored["deadline_at_ms"])
            assertEquals(GitHubAcceptanceContract.json(prompt, expected), restored["acceptance_contract"])
            assertEquals(restored, GitHubAcceptanceContract.refineRetained(restored))
        }
        assertEquals(listOf("Document the acceptance criteria"), GitHubRequestCompletion.requirements("Document the acceptance criteria"))
    }

    @Test fun restoringContractsPreservesBulletDeliverablesEvenWhenTheirNamesAlsoAppearAsHeadings() {
        val requests = listOf(
            "Prepare these deliverables:\n- Acceptance criteria\n- Request details\n- Test plan",
            "Acceptance criteria\n- Acceptance criteria\n- Request details\n- Implement the repository fix",
            "# Request details\n- Request details\n- Acceptance criteria\n- Review the repository diff"
        )
        for (prompt in requests) {
            val requirements = GitHubRequestCompletion.requirements(prompt)
            assertTrue(requirements.containsAll(listOf("Acceptance criteria", "Request details")))
            val compiled = GitHubAcceptanceContract.json(prompt, requirements)
            for (hasCompiledContract in listOf(false, true)) {
                val contract = buildJsonObject {
                    put("requested_actions", prompt)
                    put("request_digest", GitHubEvidenceBook.digest(prompt))
                    put("acceptance_criteria", JsonArray(requirements.map(::JsonPrimitive)))
                    if (hasCompiledContract) put("acceptance_contract", compiled)
                    put("binding", "accepted-task")
                    put("source_message_id", 19)
                    put("tool_call_limit", 512)
                    put("effective_tool_call_limit", 48)
                    put("accepted_at_ms", 1000)
                    put("deadline_at_ms", 61000)
                }
                val restored = GitHubAcceptanceContract.refineRetained(contract)
                assertEquals(JsonObject(contract - "acceptance_contract"), JsonObject(restored - "acceptance_contract"))
                assertEquals(compiled, restored["acceptance_contract"])
                assertEquals(restored, GitHubAcceptanceContract.refineRetained(restored))
            }
        }
    }

    private val request = "Inspect the repository instructions and relevant tests, identify the highest-confidence actionable correctness issue, and implement its complete fix on a new feature branch. Add a behavior regression, run relevant validation, review the diff and prepare a draft pull request. Report the exact changes and any validation that could not run."

    @Test fun capturedCompoundRequestHasStableAtomicCriteriaAndExactSourceSpans() {
        val requirements = GitHubRequestCompletion.requirements(request)
        val criteria = GitHubAcceptanceContract.criteria(request, requirements)
        assertEquals(8, criteria.size)
        assertEquals(
            listOf(
                GitHubAcceptanceContract.Producer.SOURCE_OBSERVATION,
                GitHubAcceptanceContract.Producer.DEFECT_ANALYSIS,
                GitHubAcceptanceContract.Producer.REVISION_AND_TESTS,
                GitHubAcceptanceContract.Producer.REGRESSION_AND_TESTS,
                GitHubAcceptanceContract.Producer.VALIDATION_JOBS,
                GitHubAcceptanceContract.Producer.DIFF_REVIEW,
                GitHubAcceptanceContract.Producer.DRAFT_PULL_REQUEST,
                GitHubAcceptanceContract.Producer.EVIDENCE_REPORT
            ),
            criteria.map { it.producer }
        )
        for (criterion in criteria) {
            assertEquals(criterion.text, request.substring(requireNotNull(criterion.sourceStart), requireNotNull(criterion.sourceEnd)))
            assertEquals(GitHubRequestCompletion.id(criterion.text), criterion.id)
        }
        assertEquals(listOf(criteria.first().id), criteria[1].dependencies)
        assertEquals(criteria.dropLast(1).map { it.id }, criteria.last().dependencies)
        assertEquals(criteria, GitHubAcceptanceContract.criteria(request, GitHubRequestCompletion.requirements(request)))
    }

    @Test fun politeCompoundCriteriaKeepTheirWordingSpansAndEvidenceProducers() {
        val original = GitHubRequestCompletion.requirements(request)
        val producers = GitHubAcceptanceContract.criteria(request, original).map { it.producer }
        for (prefix in listOf("Please", "PLEASE")) {
            val expected = original.map { "$prefix $it" }
            val polite = expected.joinToString(". ")
            val requirements = GitHubRequestCompletion.requirements(polite)
            val criteria = GitHubAcceptanceContract.criteria(polite, requirements)
            assertEquals(expected, requirements)
            assertEquals(producers, criteria.map { it.producer })
            for (criterion in criteria) {
                assertEquals(criterion.text, polite.substring(requireNotNull(criterion.sourceStart), requireNotNull(criterion.sourceEnd)))
                assertEquals(GitHubRequestCompletion.id(criterion.text), criterion.id)
            }
            assertEquals(listOf(criteria.first().id), criteria[1].dependencies)
            assertEquals(criteria.dropLast(1).map { it.id }, criteria.last().dependencies)
        }
    }

    @Test fun preservedConstraintsAndConditionalOrQuotedCommandsDoNotAcquireIndependentAuthority() {
        val task = "$request\nBudget: 48 tool calls. Do not merge or publish."
        val contract = GitHubAcceptanceContract.json(task, GitHubRequestCompletion.requirements(task))
        assertEquals(JsonPrimitive(task), contract["original_request"])
        assertEquals(JsonPrimitive(GitHubEvidenceBook.digest(task)), contract["request_digest"])
        assertEquals(8, contract.getValue("criteria").jsonArray.size)
        for (text in listOf("Inspect the source and, only if approved, publish the release", "Review this example: `implement the fix and run tests`", "Do not merge or publish the branch", "Explain how to create a branch and run tests")) {
            assertEquals(listOf(text), GitHubAcceptanceContract.split(text))
        }
        assertEquals(GitHubAcceptanceContract.Producer.REQUEST_SPECIFIC, GitHubAcceptanceContract.producer("Inspect the files and delete the branch"))
        for (text in listOf("Please inspect the source and, only if approved, publish the release", "Please review this example: `implement the fix and run tests`", "Please do not merge or publish the branch")) {
            assertEquals(listOf(text), GitHubAcceptanceContract.split(text))
            assertEquals(GitHubAcceptanceContract.Producer.REQUEST_SPECIFIC, GitHubAcceptanceContract.producer(text))
        }
    }

    @Test fun compiledProofRoutesKeepUnknownClausesUnmappedAndCarryNoAuthority() {
        val text = "Inspect the source and, only if approved, publish the release"
        val unknown = GitHubAcceptanceContract.criteria(text, listOf(text)).single()
        val route = unknown.json().getValue("proof_route").jsonObject
        assertEquals("NEEDS_INTERPRETATION", route.getValue("mapping").jsonPrimitive.content)
        assertFalse("predicate" in route)
        assertTrue(route.getValue("observation_types").jsonArray.isEmpty())
        val row = buildJsonObject {
            put("id", unknown.id)
            put("acceptance_evaluator_branch", "ACCEPTANCE_MAPPING_REQUIRED")
            put("criterion_contract", unknown.json())
        }
        assertTrue(requireNotNull(GitHubAcceptanceWork.step(row)).tools.isEmpty())
        val handled = JsonObject(row + ("acceptance_evaluator_branch" to JsonPrimitive("OPERATION_ACCEPTANCE")))
        assertEquals(null, GitHubAcceptanceWork.step(handled))
        val clause = "Run validation tests"
        val validation = GitHubAcceptanceContract.criteria(clause, listOf(clause)).single()
        val compiled = validation.json().getValue("proof_route").jsonObject
        assertEquals("EXECUTED_VALIDATION_AT_REVISION", compiled.getValue("predicate").jsonPrimitive.content)
        assertEquals(listOf(JsonPrimitive("TEST_EXECUTION")), compiled.getValue("observation_types").jsonArray.toList())
        assertEquals(GitHubRequestCompletion.id(clause), validation.id)
    }

    @Test fun legacyContractRefinementPreservesOriginalAuthorityBudgetAndDeadline() {
        val retained = buildJsonObject {
            put("requested_actions", request)
            put("request_digest", GitHubEvidenceBook.digest(request))
            put("acceptance_criteria", JsonArray(listOf(JsonPrimitive(request))))
            put("tool_call_limit", 48)
            put("accepted_at_ms", 1000)
            put("deadline_at_ms", 61000)
            put("binding", "retained-task")
        }
        val refined = GitHubAcceptanceContract.refineRetained(retained)
        assertEquals(retained, JsonObject(refined - "acceptance_contract"))
        assertEquals(8, refined.getValue("acceptance_contract").jsonObject.getValue("criteria").jsonArray.size)
        assertEquals(refined, GitHubAcceptanceContract.refineRetained(refined))
        val changed = JsonObject(retained + ("requested_actions" to JsonPrimitive("Publish a different repository")))
        assertEquals(changed, GitHubAcceptanceContract.refineRetained(changed))
    }

    @Test fun patchAndDraftClaimsCannotPassMissingRegressionValidationOrDiffReview() {
        val requirements = GitHubRequestCompletion.requirements(request)
        val receipts = mapOf(
            "source" to sourceReceipt(),
            "patch" to receipt("github_commit", buildJsonObject { put("action", "commit") }),
            "draft" to receipt(
                "github_pr",
                buildJsonObject {
                    put("action", "create")
                    put("draft", true)
                }
            )
        )
        val claims = listOf(
            buildJsonObject {
                put("kind", "fact")
                put("status", "VERIFIED")
                put("receipt_id", "source")
            }
        )
        val answer = buildJsonObject {
            put("completion_verified", true)
            put("requirement_claims", buildJsonObject { requirements.forEach { put(GitHubRequestCompletion.id(it), JsonArray(listOf(JsonPrimitive(0)))) } })
            put(
                "acceptance",
                buildJsonObject {
                    requirements.forEach {
                        put(
                            GitHubRequestCompletion.id(it),
                            buildJsonObject {
                                put("implementation_receipts", JsonArray(listOf(JsonPrimitive("patch"))))
                                put("operation_receipts", JsonArray(listOf(JsonPrimitive("draft"))))
                            }
                        )
                    }
                }
            )
        }
        val result = GitHubRequestCompletion.evaluate(request, claims, answer, receipts)
        val rows = result.getValue("requirements").jsonArray.map { it.jsonObject }
        assertEquals(JsonPrimitive(false), result["completion_verified"])
        assertEquals(JsonPrimitive("PARTIAL"), result["task_outcome"])
        assertEquals(2, rows.count { it["status"] == JsonPrimitive("PASSED") })
        for (row in rows.drop(2)) assertFalse(row.toString(), row["status"] == JsonPrimitive("PASSED"))
        assertEquals(JsonPrimitive("DEPENDENCIES_INCOMPLETE"), rows.last()["acceptance_mismatch"])
        val ledger = GitHubAcceptanceLedger.attach(result).getValue("acceptance_ledger").jsonObject
        assertEquals(JsonPrimitive(false), ledger["completion_verified"])
        assertTrue(ledger.getValue("requirements").jsonArray.all { it.jsonObject["criterion_contract"] is JsonObject })
    }

    @Test fun inventoryAndMissingSourceReceiptsDoNotProveInspection() {
        val task = "Inspect repository instructions and implement the fix"
        val requirements = GitHubRequestCompletion.requirements(task)
        val answer = buildJsonObject { put("requirement_claims", buildJsonObject { put(GitHubRequestCompletion.id(requirements.first()), JsonArray(listOf(JsonPrimitive(0)))) }) }
        val claim = buildJsonObject {
            put("status", "VERIFIED")
            put("receipt_id", "inventory")
        }
        val inventory = receipt(
            "github_search",
            buildJsonObject {
                put("mode", "path")
                put("query", "instructions")
            }
        )
        for (receipts in listOf(emptyMap(), mapOf("inventory" to inventory))) {
            val result = GitHubRequestCompletion.evaluate(task, listOf(claim), answer, receipts)
            assertFalse(result.getValue("requirements").jsonArray.first().jsonObject["status"] == JsonPrimitive("PASSED"))
        }
    }

    private fun sourceReceipt() = JsonObject(
        receipt("github_read", JsonObject(emptyMap())) + (
            "result" to buildJsonObject {
                put("commit_sha", "a".repeat(40))
                put(
                    "items",
                    JsonArray(
                        listOf("AGENTS.md", "app/src/test/BehaviorTest.kt").map { path ->
                            buildJsonObject {
                                put("path", path)
                                put("sha", "b".repeat(40))
                                put("expected_blob_sha", "b".repeat(40))
                                put("commit_sha", "a".repeat(40))
                                put("start_line", 1)
                                put("end_line", 1)
                                put("total_lines", 1)
                                put("content", if (path == "AGENTS.md") "Run the relevant regression tests." else "@Test fun preservesTheRequestedBehavior() { assertTrue(actualResult) }")
                                put("range_complete", true)
                                put("complete_file", true)
                            }
                        }
                    )
                )
            }
            )
    )

    private fun receipt(tool: String, arguments: JsonObject) = buildJsonObject {
        put("trusted", true)
        put("success", true)
        put("verification_eligible", true)
        put("tool", tool)
        put("arguments", arguments)
        put("source_head_sha", "a".repeat(40))
        put("result", JsonObject(emptyMap()))
    }
}
