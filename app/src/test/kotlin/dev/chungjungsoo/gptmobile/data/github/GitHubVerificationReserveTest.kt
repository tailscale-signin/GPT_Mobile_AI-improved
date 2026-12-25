package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubVerificationReserveTest {
    private val sha = "a".repeat(40)
    private val ci = AgentToolDefinition(
        "github_ci__selected",
        "CI",
        buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    for (key in listOf("action", "owner", "repo", "head_sha", "expected_head_sha")) put(key, buildJsonObject { put("type", "string") })
                    for (key in listOf("run_id", "run_attempt", "per_page")) {
                        put(
                            key,
                            buildJsonObject {
                                put("type", "integer")
                                put("minimum", 1)
                            }
                        )
                    }
                    put("verify_live", buildJsonObject { put("type", "boolean") })
                }
            )
            put("additionalProperties", false)
        }
    )

    private fun receipt(id: String, tool: String, arguments: JsonObject, result: JsonObject, success: Boolean = true) = buildJsonObject {
        put("receipt_id", id)
        put("call_id", id)
        put("tool", tool)
        put("arguments", arguments)
        put("result", result)
        put("binding", "accepted")
        put("repository", "owner/repo")
        put("source_head_sha", sha)
        put("trusted", true)
        put("success", success)
        put("dispatched", true)
        put("verification_eligible", true)
    }

    private fun implementation() = receipt(
        "commit",
        "github_commit__selected",
        buildJsonObject { put("action", "commit") },
        buildJsonObject {
            put("sha", sha)
            put("committed", true)
        }
    )
    private fun recorded(call: ProviderEvent.ToolCall, result: JsonObject, success: Boolean = true) = receipt(call.callId, call.name, call.arguments, result, success)
    private fun runs(attempt: Int = 1, status: String = "completed", revision: String = sha) = buildJsonObject {
        put(
            "workflow_runs",
            JsonArray(
                listOf(
                    buildJsonObject {
                        put("id", 7)
                        put("run_attempt", attempt)
                        put("head_sha", revision)
                        put("status", status)
                    }
                )
            )
        )
    }
    private fun jobs(attempt: Int = 1, conclusion: String = "success", revision: String = sha) = buildJsonObject {
        put("run_id", 7)
        put("run_attempt", attempt)
        put("head_sha", revision)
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

    @Test fun twoReservedCallsCollectExactCommitJobsAndCanSatisfyTheExistingAcceptanceGate() {
        val receipts = linkedMapOf("commit" to implementation())
        val first = requireNotNull(GitHubVerificationReserve.next(listOf(ci), receipts, 2, 0))
        assertEquals(JsonPrimitive("runs"), first.arguments["action"])
        assertEquals(JsonPrimitive(sha), first.arguments["head_sha"])
        assertEquals(JsonPrimitive(true), first.arguments["verify_live"])
        receipts[first.callId] = recorded(first, runs())
        val second = requireNotNull(GitHubVerificationReserve.next(listOf(ci), receipts, 1, 0))
        assertEquals(JsonPrimitive("jobs"), second.arguments["action"])
        assertEquals(JsonPrimitive(sha), second.arguments["expected_head_sha"])
        assertEquals(JsonPrimitive(1), second.arguments["run_attempt"])
        receipts[second.callId] = recorded(second, jobs())
        assertNull(GitHubVerificationReserve.next(listOf(ci), receipts, 0, 0))
        val acceptance = buildJsonObject {
            put("implementation_receipts", JsonArray(listOf(JsonPrimitive("commit"))))
            put("test_receipts", JsonArray(listOf(JsonPrimitive(second.callId))))
        }
        assertEquals(GitHubAcceptanceLedger.State.PASS, GitHubRequestCompletion.engineeringAcceptance(acceptance, receipts).state)
        assertNotNull(GitHubVerificationReserve.candidate(receipts))
        assertTrue(requireNotNull(GitHubVerificationReserve.candidate(receipts)).contains("observations alone do not establish"))
    }

    @Test fun knownRunNeedsOnlyOneCallButDiscoveryCannotConsumeTheLastOrCleanupAllowance() {
        val receipts = linkedMapOf("commit" to implementation())
        assertNull(GitHubVerificationReserve.next(listOf(ci), receipts, 1, 0))
        assertNull(GitHubVerificationReserve.next(listOf(ci), receipts, 4, 4))
        val first = requireNotNull(GitHubVerificationReserve.next(listOf(ci), receipts, 2, 0))
        receipts[first.callId] = recorded(first, runs())
        assertEquals(JsonPrimitive("jobs"), GitHubVerificationReserve.next(listOf(ci), receipts, 1, 0)?.arguments?.get("action"))
        assertNull(GitHubVerificationReserve.next(listOf(ci), receipts, 1, 1))
    }

    @Test fun untrustedDifferentOwnerStaleHeadAndUnknownWritesNeverAllocateVerification() {
        val commit = implementation()
        for (changed in listOf(
            JsonObject(commit + ("trusted" to JsonPrimitive(false))),
            JsonObject(commit + ("verification_eligible" to JsonPrimitive(false))),
            JsonObject(commit + ("repository_role" to JsonPrimitive("READ_SOURCE"))),
            JsonObject(commit + ("tool" to JsonPrimitive("github_commit__other")))
        )) {
            assertNull(GitHubVerificationReserve.next(listOf(ci), mapOf("commit" to changed), 2, 0))
        }
        val head = JsonObject(receipt("head", "github_context__selected", buildJsonObject { put("action", "status") }, buildJsonObject {}) + mapOf("head_observation" to JsonPrimitive(true), "source_head_sha" to JsonPrimitive("b".repeat(40))))
        assertNull(GitHubVerificationReserve.next(listOf(ci), mapOf("commit" to commit, "head" to head), 2, 0))
        val uncertain = JsonObject(commit + mapOf("success" to JsonPrimitive(false), "error_code" to JsonPrimitive("DISPATCH_OUTCOME_UNKNOWN")))
        assertNull(GitHubVerificationReserve.next(listOf(ci), mapOf("commit" to commit, "unknown" to uncertain), 2, 0))
        assertNull(GitHubVerificationReserve.next(emptyList(), mapOf("commit" to commit), 2, 0))
    }

    @Test fun exactNativeReconciliationRestoresVerificationReserveWithoutDeletingHistory() {
        val parent = "b".repeat(40)
        val args = buildJsonObject {
            put("action", "commit")
            put("stage_id", "stage")
            put("branch", "feature")
            put("expected_head_sha", parent)
            put("message", "Repair")
        }
        val lost = JsonObject(
            receipt("lost", "github_commit__selected", args, buildJsonObject {}, false) +
                mapOf("branch" to JsonPrimitive("feature"), "error_code" to JsonPrimitive("DISPATCH_OUTCOME_UNKNOWN"))
        )
        val proof = JsonObject(
            receipt(
                "proof",
                "github_commit__selected",
                args,
                buildJsonObject {
                    put("committed", true)
                    put("reconciled", true)
                    put("sha", sha)
                    put("expected_head_sha", sha)
                    put("parent_sha", parent)
                    put("tree_sha", "c".repeat(40))
                    put("branch", "feature")
                    put("stage_id", "stage")
                    put("verification", "REMOTE_REF_PARENT_MESSAGE_AND_COMPLETE_TREE")
                }
            ) + ("branch" to JsonPrimitive("feature"))
        )
        val history = linkedMapOf("lost" to lost, "proof" to proof)
        assertEquals(setOf("lost"), GitHubExecutionLedger.reconciledReceiptIds(history))
        assertEquals(GitHubExecutionLedger.ReceiptState.UNKNOWN_OUTCOME, GitHubExecutionLedger.receiptState(lost))
        val call = requireNotNull(GitHubVerificationReserve.next(listOf(ci), history, 2, 0))
        assertEquals(JsonPrimitive("runs"), call.arguments["action"])
        assertEquals(JsonPrimitive(sha), call.arguments["head_sha"])
        for (restriction in listOf("binding" to JsonPrimitive("foreign"), "branch" to JsonPrimitive("other"), "verification_eligible" to JsonPrimitive(false))) {
            val invalid = history + ("proof" to JsonObject(proof + restriction))
            assertTrue(GitHubExecutionLedger.reconciledReceiptIds(invalid).isEmpty())
            assertNull(GitHubVerificationReserve.next(listOf(ci), invalid, 2, 0))
        }
        val dispatched = JsonObject(
            (lost - "success" - "error_code") + ("execution" to buildJsonObject { put("phase", "DISPATCHED") })
        )
        assertNull(GitHubVerificationReserve.next(listOf(ci), history + ("in-flight" to dispatched), 2, 0))
    }

    @Test fun emptyFailedPendingAndOldAttemptObservationsDoNotCauseUnchangedPolling() {
        for ((result, success) in listOf(runs(status = "in_progress") to true, runs(revision = "b".repeat(40)) to true, buildJsonObject { put("workflow_runs", JsonArray(emptyList())) } to true, buildJsonObject {} to false)) {
            val receipts = linkedMapOf("commit" to implementation())
            val first = requireNotNull(GitHubVerificationReserve.next(listOf(ci), receipts, 2, 0))
            receipts[first.callId] = recorded(first, result, success)
            assertNull(GitHubVerificationReserve.next(listOf(ci), receipts, 2, 0))
        }
        val receipts = linkedMapOf("commit" to implementation())
        val first = requireNotNull(GitHubVerificationReserve.next(listOf(ci), receipts, 2, 0))
        receipts[first.callId] = recorded(first, runs())
        receipts["newer"] = receipt("newer", ci.name, first.arguments, runs(attempt = 2, status = "in_progress"))
        assertNull(GitHubVerificationReserve.next(listOf(ci), receipts, 1, 0))
        receipts["settled"] = receipt("settled", ci.name, first.arguments, runs(attempt = 2))
        assertEquals(JsonPrimitive(2), GitHubVerificationReserve.next(listOf(ci), receipts, 1, 0)?.arguments?.get("run_attempt"))
        receipts["rerun"] = receipt(
            "rerun",
            ci.name,
            buildJsonObject { put("action", "rerun") },
            buildJsonObject {
                put("run_id", 7)
                put("status", "accepted")
                put("previous_run_attempt", 2)
                put("expected_run_attempt", 3)
            }
        )
        assertNull(GitHubVerificationReserve.next(listOf(ci), receipts, 1, 0))
    }

    @Test fun runsFromAnotherBindingRepositoryOrConnectionCannotSupplyVerificationSelectors() {
        val receipts = linkedMapOf("commit" to implementation())
        val first = requireNotNull(GitHubVerificationReserve.next(listOf(ci), receipts, 2, 0))
        val foreign = JsonObject(recorded(first, runs()) + ("call_id" to JsonPrimitive("foreign-run")))
        for ((key, value) in listOf("binding" to "another-task", "repository" to "other/repo", "tool" to "github_ci__other")) {
            val scoped = receipts + ("foreign" to JsonObject(foreign + (key to JsonPrimitive(value))))
            assertNull(GitHubVerificationReserve.next(listOf(ci), scoped, 1, 0))
            assertEquals(JsonPrimitive("runs"), GitHubVerificationReserve.next(listOf(ci), scoped, 2, 0)?.arguments?.get("action"))
            assertNull(GitHubVerificationReserve.candidate(scoped))
        }
    }

    @Test fun contradictoryOrUnstableJobPagesCannotQualifyPublishedImplementation() {
        val first = JsonObject(jobs() + mapOf("has_more" to JsonPrimitive(true), "total_count" to JsonPrimitive(2)))
        val second = JsonObject(
            jobs() + mapOf(
                "page" to JsonPrimitive(2),
                "total_count" to JsonPrimitive(2),
                "jobs" to JsonArray(listOf(JsonObject(((jobs()["jobs"] as JsonArray)[0] as JsonObject) + ("id" to JsonPrimitive(10)))))
            )
        )
        val cases = listOf(
            listOf(first, second) to GitHubAcceptanceLedger.State.PASS,
            listOf(JsonObject(first + ("has_more" to JsonPrimitive(false))), second) to GitHubAcceptanceLedger.State.BLOCKED,
            listOf(first, second, JsonObject(second + mapOf("page" to JsonPrimitive(3), "has_more" to JsonPrimitive(true)))) to GitHubAcceptanceLedger.State.BLOCKED,
            listOf(first, JsonObject(second + ("pagination_inconsistent" to JsonPrimitive(true)))) to GitHubAcceptanceLedger.State.BLOCKED,
            listOf(first, JsonObject(second + ("upstream_changed_during_traversal" to JsonPrimitive(true)))) to GitHubAcceptanceLedger.State.BLOCKED,
            listOf(first, JsonObject(second + ("page" to JsonPrimitive("2")))) to GitHubAcceptanceLedger.State.BLOCKED
        )
        val acceptance = buildJsonObject {
            put("implementation_receipts", JsonArray(listOf(JsonPrimitive("commit"))))
            put("test_receipts", JsonArray(listOf(JsonPrimitive("jobs-0"))))
        }
        for ((pages, expected) in cases) {
            val receipts = linkedMapOf("commit" to implementation())
            pages.forEachIndexed { index, page ->
                val id = "jobs-$index"
                receipts[id] = receipt(id, ci.name, buildJsonObject { put("action", "jobs") }, page)
            }
            assertEquals(expected, GitHubRequestCompletion.engineeringAcceptance(acceptance, receipts).state)
        }
    }

    @Test fun retainedJobPagesCannotDuplicateOrMisbindJobIdentities() {
        val original = jobs()
        val job = (original.getValue("jobs") as JsonArray).single() as JsonObject
        val first = JsonObject(original + mapOf("has_more" to JsonPrimitive(true), "total_count" to JsonPrimitive(2)))
        fun second(child: JsonObject) = JsonObject(
            original + mapOf("page" to JsonPrimitive(2), "total_count" to JsonPrimitive(2), "jobs" to JsonArray(listOf(child)))
        )
        val valid = JsonObject(job + mapOf("id" to JsonPrimitive("10"), "run_id" to JsonPrimitive("7"), "run_attempt" to JsonPrimitive(1), "head_sha" to JsonPrimitive(sha.uppercase())))
        val invalid = listOf(
            JsonObject(valid + ("id" to JsonPrimitive("09"))),
            JsonObject(valid + ("id" to JsonPrimitive(-1))),
            JsonObject(valid + ("id" to JsonPrimitive("not-a-job"))),
            JsonObject(valid + ("id" to JsonPrimitive(true))),
            JsonObject(valid + ("run_id" to JsonPrimitive(8))),
            JsonObject(valid + ("run_attempt" to JsonPrimitive(2))),
            JsonObject(valid + ("head_sha" to JsonPrimitive("b".repeat(40))))
        )
        val acceptance = buildJsonObject {
            put("implementation_receipts", JsonArray(listOf(JsonPrimitive("commit"))))
            put("test_receipts", JsonArray(listOf(JsonPrimitive("first"))))
        }
        fun assess(page: JsonObject): GitHubAcceptanceLedger.State {
            val args = buildJsonObject { put("action", "jobs") }
            val receipts = linkedMapOf("commit" to implementation(), "first" to receipt("first", ci.name, args, first), "second" to receipt("second", ci.name, args, page))
            return GitHubRequestCompletion.engineeringAcceptance(acceptance, receipts).state
        }
        assertEquals(GitHubAcceptanceLedger.State.PASS, assess(second(valid)))
        invalid.forEach { assertEquals(GitHubAcceptanceLedger.State.BLOCKED, assess(second(it))) }
        assertEquals(GitHubAcceptanceLedger.State.BLOCKED, assess(JsonObject(second(valid) + ("truncated" to JsonPrimitive(true)))))
    }

    @Test fun engineeringAcceptanceCannotBorrowOrBeSupersededByForeignEvidence() {
        val local = receipt("local", ci.name, buildJsonObject { put("action", "jobs") }, jobs())
        val acceptance = buildJsonObject {
            put("implementation_receipts", JsonArray(listOf(JsonPrimitive("commit"))))
            put("test_receipts", JsonArray(listOf(JsonPrimitive("local"))))
        }
        for ((key, value) in listOf("binding" to "foreign-task", "repository" to "other/repo", "tool" to "github_ci__other")) {
            val foreign = JsonObject(local + (key to JsonPrimitive(value)))
            assertEquals(
                GitHubAcceptanceLedger.State.NOT_TESTED,
                GitHubRequestCompletion.engineeringAcceptance(acceptance, mapOf("commit" to implementation(), "local" to foreign)).state
            )
            val newer = JsonObject(foreign + ("result" to jobs(attempt = 2)))
            val failure = JsonObject(foreign + ("result" to jobs(conclusion = "failure")))
            val records = linkedMapOf("commit" to implementation(), "local" to local, "foreign-failure" to failure, "foreign-newer" to newer)
            assertEquals(GitHubAcceptanceLedger.State.PASS, GitHubRequestCompletion.engineeringAcceptance(acceptance, records).state)
        }
        val foreignHead = JsonObject(local + mapOf("binding" to JsonPrimitive("other-task"), "head_observation" to JsonPrimitive(true), "source_head_sha" to JsonPrimitive("b".repeat(40))))
        assertEquals(
            GitHubAcceptanceLedger.State.PASS,
            GitHubRequestCompletion.engineeringAcceptance(acceptance, linkedMapOf("commit" to implementation(), "local" to local, "head" to foreignHead)).state
        )
    }

    @Test fun commitInvocationWithoutNativePublicationCannotQualifyPassingTests() {
        val commit = implementation()
        val result = commit.getValue("result") as JsonObject
        val local = receipt("local", ci.name, buildJsonObject { put("action", "jobs") }, jobs())
        val acceptance = buildJsonObject {
            put("implementation_receipts", JsonArray(listOf(JsonPrimitive("commit"))))
            put("test_receipts", JsonArray(listOf(JsonPrimitive("local"))))
        }
        val invalid = listOf(
            JsonObject(commit + ("result" to JsonObject(result - "sha"))),
            JsonObject(commit + ("result" to JsonObject(result + ("sha" to JsonPrimitive("b".repeat(40)))))),
            JsonObject(commit + ("result" to JsonObject(result + mapOf("committed" to JsonPrimitive(false), "status" to JsonPrimitive("AWAITING_APPROVAL"), "engineering_task_id" to JsonPrimitive("pending"))))),
            JsonObject(commit + ("result" to JsonObject(result + ("committed" to JsonPrimitive(false))))),
            JsonObject(commit + ("error_code" to JsonPrimitive("DISPATCH_OUTCOME_UNKNOWN"))),
            JsonObject(commit + ("tool" to JsonPrimitive("unrelated_tool__selected")))
        )
        for (unpublished in invalid) {
            val receipts = mapOf("commit" to unpublished, "local" to local)
            assertEquals(GitHubAcceptanceLedger.State.NOT_TESTED, GitHubRequestCompletion.engineeringAcceptance(acceptance, receipts).state)
            assertNull(GitHubVerificationReserve.candidate(receipts))
        }
        assertEquals(GitHubAcceptanceLedger.State.PASS, GitHubRequestCompletion.engineeringAcceptance(acceptance, mapOf("commit" to commit, "local" to local)).state)
    }

    @Test fun legacyUnqualifiedPublicationCannotBorrowNamedConnectionTests() {
        val legacy = JsonObject(implementation() + ("tool" to JsonPrimitive("github_commit")))
        val named = receipt("local", ci.name, buildJsonObject { put("action", "jobs") }, jobs())
        val unqualified = JsonObject(named + ("tool" to JsonPrimitive("github_ci")))
        val acceptance = buildJsonObject {
            put("implementation_receipts", JsonArray(listOf(JsonPrimitive("commit"))))
            put("test_receipts", JsonArray(listOf(JsonPrimitive("local"))))
        }
        assertEquals(GitHubAcceptanceLedger.State.NOT_TESTED, GitHubRequestCompletion.engineeringAcceptance(acceptance, mapOf("commit" to legacy, "local" to named)).state)
        assertEquals(GitHubAcceptanceLedger.State.PASS, GitHubRequestCompletion.engineeringAcceptance(acceptance, mapOf("commit" to legacy, "local" to unqualified)).state)
    }

    @Test fun ineligibleNewerWorkflowObservationsCannotSupersedeCurrentProof() {
        val local = receipt("local", ci.name, buildJsonObject { put("action", "jobs") }, jobs())
        val newer = receipt("newer", ci.name, buildJsonObject { put("action", "jobs") }, jobs(attempt = 2, conclusion = "failure"))
        val acceptance = buildJsonObject {
            put("implementation_receipts", JsonArray(listOf(JsonPrimitive("commit"))))
            put("test_receipts", JsonArray(listOf(JsonPrimitive("local"))))
        }
        for (restriction in listOf("verification_eligible" to JsonPrimitive(false), "repository_role" to JsonPrimitive("READ_SOURCE"))) {
            val records = linkedMapOf("commit" to implementation(), "local" to local, "newer" to JsonObject(newer + restriction))
            assertEquals(GitHubAcceptanceLedger.State.PASS, GitHubRequestCompletion.engineeringAcceptance(acceptance, records).state)
        }
        val records = linkedMapOf("commit" to implementation(), "local" to local, "newer" to newer)
        assertEquals(GitHubAcceptanceLedger.State.BLOCKED, GitHubRequestCompletion.engineeringAcceptance(acceptance, records).state)
    }

    @Test fun retainedCanonicalRunInventorySupersedesOldGreenJobsEvenAfterProjection() {
        val local = receipt("local", ci.name, buildJsonObject { put("action", "jobs") }, jobs())
        val newer = receipt(
            "newer",
            ci.name,
            buildJsonObject { put("action", "runs") },
            buildJsonObject {
                put("observationTruncated", true)
                put("excerpt", buildJsonObject {})
            }
        )
        val projected = JsonObject(newer + ("inventory_observation" to requireNotNull(GitHubInventoryObservation.capture(runs(attempt = 2, status = "in_progress")))))
        val acceptance = buildJsonObject {
            put("implementation_receipts", JsonArray(listOf(JsonPrimitive("commit"))))
            put("test_receipts", JsonArray(listOf(JsonPrimitive("local"))))
        }
        val records = linkedMapOf("commit" to implementation(), "local" to local)
        assertEquals(GitHubAcceptanceLedger.State.PASS, GitHubRequestCompletion.engineeringAcceptance(acceptance, records).state)
        assertEquals(GitHubAcceptanceLedger.State.BLOCKED, GitHubRequestCompletion.engineeringAcceptance(acceptance, records + ("newer" to projected)).state)
        val foreign = JsonObject(projected + ("binding" to JsonPrimitive("another-task")))
        assertEquals(GitHubAcceptanceLedger.State.PASS, GitHubRequestCompletion.engineeringAcceptance(acceptance, records + ("newer" to foreign)).state)
    }

    @Test fun malformedRunSelectorsAndUnknownCompletedJobConclusionsCannotQualify() {
        val acceptance = buildJsonObject {
            put("implementation_receipts", JsonArray(listOf(JsonPrimitive("commit"))))
            put("test_receipts", JsonArray(listOf(JsonPrimitive("local"))))
        }
        fun assess(result: JsonObject): GitHubAcceptanceLedger.State {
            val local = receipt("local", ci.name, buildJsonObject { put("action", "jobs") }, result)
            return GitHubRequestCompletion.engineeringAcceptance(acceptance, mapOf("commit" to implementation(), "local" to local)).state
        }
        for ((key, value) in listOf("run_id" to JsonPrimitive(0), "run_id" to JsonPrimitive("7"), "run_attempt" to JsonPrimitive("1"))) {
            assertEquals(GitHubAcceptanceLedger.State.BLOCKED, assess(JsonObject(jobs() + (key to value))))
        }
        val base = jobs()
        val testJob = (base.getValue("jobs") as JsonArray).single()
        for (conclusion in listOf("", "unknown", "success", "neutral", "skipped", "failure")) {
            val other = buildJsonObject {
                put("id", 10)
                put("name", "Build")
                put("status", "completed")
                if (conclusion.isNotEmpty()) put("conclusion", conclusion)
            }
            val result = JsonObject(base + mapOf("total_count" to JsonPrimitive(2), "jobs" to JsonArray(listOf(testJob, other))))
            val expected = when (conclusion) {
                "success", "neutral", "skipped" -> GitHubAcceptanceLedger.State.PASS
                "failure" -> GitHubAcceptanceLedger.State.FAIL
                else -> GitHubAcceptanceLedger.State.BLOCKED
            }
            assertEquals(conclusion, expected, assess(result))
        }
    }

    @Test fun failedJobsRemainFailedAndTheirReadCannotBeRepeated() {
        val receipts = linkedMapOf("commit" to implementation())
        val first = requireNotNull(GitHubVerificationReserve.next(listOf(ci), receipts, 2, 0))
        receipts[first.callId] = recorded(first, runs())
        val second = requireNotNull(GitHubVerificationReserve.next(listOf(ci), receipts, 1, 0))
        receipts[second.callId] = recorded(second, jobs(conclusion = "failure"))
        assertNull(GitHubVerificationReserve.next(listOf(ci), receipts, 2, 0))
        val acceptance = buildJsonObject {
            put("implementation_receipts", JsonArray(listOf(JsonPrimitive("commit"))))
            put("test_receipts", JsonArray(listOf(JsonPrimitive(second.callId))))
        }
        assertEquals(GitHubAcceptanceLedger.State.FAIL, GitHubRequestCompletion.engineeringAcceptance(acceptance, receipts).state)
        assertTrue(requireNotNull(GitHubVerificationReserve.candidate(receipts)).contains("observations alone do not establish"))
    }
}
