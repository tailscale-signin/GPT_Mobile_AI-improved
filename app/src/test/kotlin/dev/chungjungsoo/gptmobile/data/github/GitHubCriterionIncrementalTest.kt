package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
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

class GitHubCriterionIncrementalTest {
    private val head = "a".repeat(40)
    private val now = 200_000L
    private val context = buildJsonObject {
        put("binding", "accepted")
        put("repository", "owner/repo")
        put("observed_head_sha", head)
    }

    private fun definitions(requirements: List<String>) = GitHubAcceptanceContract.criteria(requirements.joinToString("; "), requirements)

    private fun progress(requirements: List<String>): JsonObject = buildJsonObject {
        put("binding", "accepted")
        put("request_digest", GitHubEvidenceBook.digest(requirements.joinToString("; ")))
        put("completion_verified", false)
        put("response_prepared", false)
        put("response_delivered", false)
        put(
            "requirements",
            JsonArray(
                definitions(requirements).map { criterion ->
                    buildJsonObject {
                        put("id", criterion.id)
                        put("requirement", criterion.text)
                        put("criterion_contract", criterion.json())
                        put("status", "UNTESTED")
                        put("acceptance_state", "NOT_TESTED")
                    }
                }
            )
        )
    }

    private fun evaluate(requirements: List<String>, receipts: Map<String, JsonObject>, input: JsonObject = progress(requirements), source: JsonObject = context): JsonObject =
        GitHubCriterionIncremental.evaluate(requirements.joinToString("; "), input, definitions(requirements), receipts, source, now, 1)

    private fun row(report: JsonObject, index: Int = 0) = report.getValue("requirements").jsonArray[index].jsonObject
    private fun state(report: JsonObject, index: Int = 0) = row(report, index)["acceptance_state"]

    private fun receipt(args: JsonObject, result: JsonObject, time: Long = now - 1, immutable: Boolean = false): JsonObject = buildJsonObject {
        put("binding", "accepted")
        put("repository", "owner/repo")
        put("tool", "github")
        put("arguments", args)
        put("result", result)
        put("source_head_sha", head)
        put("trusted", true)
        put("success", true)
        put("verification_eligible", true)
        put("dispatched", true)
        put("evidence_origin", "LIVE")
        put("observed_at_ms", time)
        put("epoch", 1)
        put("immutable", immutable)
        put("execution", buildJsonObject { put("phase", "COMPLETED") })
    }

    private fun source(path: String = "AGENTS.md", start: Int = 1, end: Int = 4): JsonObject = receipt(
        buildJsonObject {
            put("action", "read_ranges")
            put("commit_sha", head)
        },
        buildJsonObject {
            put("commit_sha", head)
            put(
                "items",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("path", path)
                            put("commit_sha", head)
                            put("sha", "b".repeat(40))
                            put("expected_blob_sha", "b".repeat(40))
                            put("start_line", start)
                            put("end_line", end)
                            put("total_lines", 4)
                            put("content", (start..end).joinToString("\n") { "Observed instruction $it" })
                            put("range_complete", true)
                        }
                    )
                )
            )
        },
        immutable = true
    )

    private fun issueWrite(time: Long = now - 2) = receipt(
        buildJsonObject {
            put("action", "update_issue")
            put("issue_number", 7)
            put("state", "closed")
        },
        buildJsonObject {
            put(
                "issue",
                buildJsonObject {
                    put("number", 7)
                    put("state", "closed")
                }
            )
        },
        time
    )

    private fun issueRead(state: String = "closed", time: Long = now - 1) = receipt(
        buildJsonObject {
            put("action", "issue_context")
            put("issue_number", 7)
            put("verify_live", true)
        },
        buildJsonObject {
            put(
                "issue",
                buildJsonObject {
                    put("number", 7)
                    put("state", state)
                }
            )
        },
        time
    )

    @Test fun arrivingInstructionWindowsAdvanceOnlyTheirCompleteCriterion() {
        val requirements = listOf("Inspect repository instructions", "Identify correctness issues", "Report changes and validation results")
        val first = mapOf("first" to source(end = 2))
        assertEquals(JsonPrimitive("NOT_TESTED"), state(evaluate(requirements, first)))
        val complete = evaluate(requirements, first + ("last" to source(start = 3)))
        assertEquals(JsonPrimitive("PASS"), state(complete))
        assertEquals(JsonPrimitive("NOT_TESTED"), state(complete, 1))
        assertEquals(JsonPrimitive("NOT_TESTED"), state(complete, 2))
        assertEquals(JsonPrimitive(false), complete["completion_verified"])
        assertEquals(JsonPrimitive(false), complete["response_prepared"])
        assertEquals(JsonPrimitive(false), complete["response_delivered"])
        assertEquals(2, complete.getValue("remaining_requirements").jsonArray.size)
        assertEquals(JsonPrimitive(false), complete.getValue("incremental_criterion_evaluation").jsonObject["execution_authority"])
    }

    @Test fun namedPathsAndRequestedTestCategoryCannotBorrowOtherSourceReads() {
        val requirement = listOf("Read source file src/Foo.kt and relevant tests")
        assertEquals(JsonPrimitive("NOT_TESTED"), state(evaluate(requirement, mapOf("wrong" to source("src/Other.kt")))))
        assertEquals(JsonPrimitive("NOT_TESTED"), state(evaluate(requirement, mapOf("source" to source("src/Foo.kt")))))
        val complete = evaluate(requirement, mapOf("source" to source("src/Foo.kt"), "test" to source("src/test/FooTest.kt")))
        assertEquals(JsonPrimitive("PASS"), state(complete))
    }

    @Test fun wrongTaskRepositoryRevisionOrRevokedSourceNeverQualifies() {
        val requirement = listOf("Inspect repository instructions")
        val observation = source()
        val changes = listOf(
            "binding" to JsonPrimitive("another-task"),
            "repository" to JsonPrimitive("owner/another"),
            "source_head_sha" to JsonPrimitive("c".repeat(40)),
            "verification_eligible" to JsonPrimitive(false),
            "trusted" to JsonPrimitive(false),
            "observed_at_ms" to JsonPrimitive(now + 1)
        )
        for (change in changes) {
            val report = evaluate(requirement, mapOf("source" to JsonObject(observation + change)))
            assertFalse(change.first, state(report) == JsonPrimitive("PASS"))
        }
    }

    @Test fun selectedLatestPullSourceCannotFallBackToWorkspaceHead() {
        val requirement = listOf("Inspect repository instructions")
        for (selection in listOf(
            JsonNull,
            buildJsonObject {
                put("binding", "accepted")
                put("repository", "owner/repo")
                put("head_sha", "c".repeat(40))
            }
        )) {
            assertFalse(state(evaluate(requirement, mapOf("source" to source()), source = JsonObject(context + ("latest_pull_source" to selection)))) == JsonPrimitive("PASS"))
        }
        assertEquals(JsonPrimitive("BLOCKED"), state(evaluate(requirement, mapOf("source" to source()), source = JsonObject(context - "observed_head_sha"))))
    }

    @Test fun sourcePreparationDoesNotInventAnalysisOrWholeFileCompletion() {
        for (text in listOf(
            "Identify the correctness issue",
            "Review all implemented features",
            "Report changes and validation results",
            "Inspect all source files",
            "Read the entire source file src/Foo.kt",
            "Inspect repository instructions only after the tests pass",
            "Read source and explain every defect"
        )) {
            val requirements = listOf(text)
            val original = progress(requirements)
            assertEquals(text, original, evaluate(requirements, mapOf("instructions" to source(), "source" to source("src/Foo.kt")), original))
        }
    }

    @Test fun malformedOrChangedCriterionContractsCannotBeReinterpreted() {
        val requirements = listOf("Inspect repository instructions")
        val original = progress(requirements)
        val changed = JsonObject(row(original) + ("requirement" to JsonPrimitive("Read source")))
        val invalid = JsonObject(original + ("requirements" to JsonArray(listOf(changed))))
        assertEquals(invalid, evaluate(requirements, mapOf("source" to source()), invalid))
        val duplicate = JsonObject(original + ("requirements" to JsonArray(listOf(row(original), row(original)))))
        assertEquals(duplicate, evaluate(requirements, mapOf("source" to source()), duplicate))
        val wrongTask = JsonObject(original + ("request_digest" to JsonPrimitive("f".repeat(64))))
        assertEquals(wrongTask, evaluate(requirements, mapOf("source" to source()), wrongTask))
    }

    @Test fun transitiveRevocationInvalidatesIncrementalSourceProof() {
        val requirements = listOf("Inspect repository instructions")
        val parent = source()
        val derived = JsonObject(parent + ("source_observation_receipt_id" to JsonPrimitive("parent")))
        val valid = mapOf("parent" to parent, "derived" to derived)
        assertEquals(JsonPrimitive("PASS"), state(evaluate(requirements, valid)))
        val revoked = mapOf("parent" to JsonObject(parent + ("verification_eligible" to JsonPrimitive(false))), "derived" to derived)
        assertFalse(state(evaluate(requirements, revoked)) == JsonPrimitive("PASS"))
    }

    @Test fun changedAuthorityRuntimeProviderOrSchemaCannotRequalifyOldEvidence() {
        val requirements = listOf("Inspect repository instructions")
        val schema = buildJsonObject { put("type", "object") }
        val runtime = buildJsonObject { put("version", "pinned") }
        val bound = JsonObject(
            source() + buildJsonObject {
                put(GitHubPolicyReadRecovery.AUTHORITY, "policy")
                put("runtime_identity", runtime)
                put("provider_route_sha256", "route")
                put("tool_schema_sha256", GitHubEvidenceBook.digest(schema.toString()))
            }
        )
        val active = JsonObject(
            context + buildJsonObject {
                put("authorization_sha256", "policy")
                put("runtime", runtime)
                put("provider_route_sha256", "route")
                put("tool_contracts", buildJsonObject { put("github", schema) })
            }
        )
        assertEquals(JsonPrimitive("PASS"), state(evaluate(requirements, mapOf("source" to bound), source = active)))
        for ((key, value) in listOf(
            "authorization_sha256" to JsonPrimitive("new-policy"),
            "authorization_sha256" to JsonNull,
            "runtime" to buildJsonObject { put("version", "changed") },
            "provider_route_sha256" to JsonPrimitive("other-route"),
            "provider_route_sha256" to JsonNull,
            "tool_contracts" to buildJsonObject { put("github", buildJsonObject { put("type", "string") }) }
        )) {
            assertFalse(key, state(evaluate(requirements, mapOf("source" to bound), source = JsonObject(active + (key to value)))) == JsonPrimitive("PASS"))
        }
        val oldParent = JsonObject(bound + (GitHubPolicyReadRecovery.AUTHORITY to JsonPrimitive("old-policy")))
        val derived = JsonObject(bound + ("source_observation_receipt_id" to JsonPrimitive("parent")))
        assertFalse(state(evaluate(requirements, mapOf("parent" to oldParent, "derived" to derived), source = active)) == JsonPrimitive("PASS"))
    }

    @Test fun nativeIncrementalPassCanBeRetainedUnderItsExactProofBasis() {
        val requirements = listOf("Inspect repository instructions")
        val receipts = mapOf("source" to source())
        val evaluated = evaluate(requirements, receipts)
        val qualified = GitHubCriterionContinuity.record(evaluated, receipts, context, now, 1)
        assertTrue(GitHubCriterionContinuity.KEY in row(qualified))
        val retained = GitHubCriterionContinuity.preserve(qualified, progress(requirements), receipts, context, now + 1, 1)
        assertEquals(JsonPrimitive("PASS"), state(retained))
        assertEquals(JsonPrimitive("NOT_REEVALUATED"), row(retained)["evaluation_state"])
    }

    @Test fun exactOperationNeedsFreshFinalStateAndLosesPassAfterContradiction() {
        val requirements = listOf("Close issue #7")
        val write = issueWrite()
        assertFalse(state(evaluate(requirements, mapOf("write" to write))) == JsonPrimitive("PASS"))
        val success = linkedMapOf("write" to write, "read" to issueRead())
        assertEquals(JsonPrimitive("PASS"), state(evaluate(requirements, success)))
        val contradiction = success + ("later" to issueRead("open", now))
        assertEquals(JsonPrimitive("BLOCKED"), state(evaluate(requirements, contradiction)))
        assertEquals(JsonPrimitive(false), evaluate(requirements, success)["completion_verified"])
    }

    @Test fun oldCompletedWriteCanAdvanceFromFreshReadWithoutReplayingIt() {
        val requirements = listOf("Close issue #7")
        val old = issueWrite(time = 1000)
        assertEquals(JsonPrimitive("PASS"), state(evaluate(requirements, mapOf("old-write" to old, "fresh-read" to issueRead()))))
        assertFalse(state(evaluate(requirements, mapOf("old-write" to old, "old-read" to issueRead(time = 1001)))) == JsonPrimitive("PASS"))
    }

    @Test fun unknownOperationOutcomeAndUnsupportedSuffixRemainIncomplete() {
        val requirements = listOf("Close issue #7")
        val unknown = JsonObject(
            issueWrite() + (
                "execution" to buildJsonObject {
                    put("phase", "OUTCOME_UNKNOWN")
                    put("unknown_mutations", 1)
                }
                )
        )
        assertEquals(JsonPrimitive("BLOCKED"), state(evaluate(requirements, mapOf("write" to unknown, "read" to issueRead()))))
        for (text in listOf("Close issue #7 after all tests pass", "Close issue #7 and fix the production bug")) {
            assertEquals(progress(listOf(text)), evaluate(listOf(text), mapOf("write" to issueWrite(), "read" to issueRead())))
        }
    }

    @Test fun mutableReadbackFromOldEpochCannotPassNewObservation() {
        val requirements = listOf("Close issue #7")
        val old = JsonObject(issueRead() + ("epoch" to JsonPrimitive(0)))
        assertFalse(state(evaluate(requirements, mapOf("write" to issueWrite(), "read" to old))) == JsonPrimitive("PASS"))
        val fromAnotherTask = JsonObject(issueRead() + ("binding" to JsonPrimitive("different")))
        assertFalse(state(evaluate(requirements, mapOf("write" to issueWrite(), "read" to fromAnotherTask))) == JsonPrimitive("PASS"))
    }
}
