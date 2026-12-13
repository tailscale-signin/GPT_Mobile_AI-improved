package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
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

/** Complete production remediation owner, with deterministic retained remote observations. */
class GitHubIssueRepairOnlyTest {
    private val task = "Fix all issues but do not close them."
    private val binding = "task-issue-repair-only"
    private val repository = "owner/repo"
    private val sha = "a".repeat(40)
    private val now = 10_000L

    private fun repairReceipts() = observations().filterKeys { !it.startsWith("close-") && !it.startsWith("readback-") }
    private fun repairMapping() = JsonObject(acceptance(1).filterKeys { it in setOf("implementation_receipts", "test_receipts") })

    private val actionTask = "Fix all issues and close them after action is taken."

    @Test
    fun actionPolicyKeepsBranchPlacementInTheRestoredTaskIdentity() {
        val accepted = "$actionTask Base it off the latest PR branch if available. " +
            "All new changes and implementations need to be on the latest branch if available."
        val cohort = requireNotNull(GitHubIssueRemediation.freeze(accepted, binding, repository, observations()))
        val restored = Json.parseToJsonElement(cohort.toString()).jsonObject
        assertEquals(JsonPrimitive("ACTION_TAKEN"), restored["closure_policy"])
        assertEquals(JsonPrimitive(GitHubEvidenceBook.digest(accepted)), restored["request_digest"])
        assertTrue(GitHubIssueRemediation.valid(restored, accepted, binding, repository))
        assertFalse(GitHubIssueRemediation.valid(restored, actionTask, binding, repository))
        assertFalse(GitHubIssueRemediation.valid(restored, accepted.replace("latest branch", "main branch"), binding, repository))
        assertFalse(GitHubIssueRemediation.valid(restored, "$accepted Keep them open.", binding, repository))
    }

    @Test
    fun actionDispositionRetainsTestsAndRuntimeWorkAfterGuardedReadback() {
        val receipts = observations().apply {
            put("commit", changeArguments(getValue("commit"), "message", JsonPrimitive("Repair owner/repo#1 and #2")))
        }
        val cohort = requireNotNull(GitHubIssueRemediation.freeze(actionTask, binding, repository, receipts))
        val restored = Json.parseToJsonElement(cohort.toString()).jsonObject
        assertTrue(GitHubIssueRemediation.valid(restored, actionTask, binding, repository))
        val context = GitHubIssueRemediation.Context(restored)
        val pending = assess(1, context, receipts - "readback-1")
        assertEquals(JsonPrimitive("ACTION_VERIFIED_CLOSURE_PENDING"), pending.getValue("issue_resolution").jsonObject["issue_disposition"])
        val result = assess(1, context, receipts - "tests")
        assertEquals(JsonPrimitive("RESOLVED_BY_ACTION"), result.getValue("issue_resolution").jsonObject["issue_disposition"])
        assertFalse(result["acceptance_state"] == JsonPrimitive("PASS"))
        assertEquals(JsonArray(listOf(JsonPrimitive("TEST"), JsonPrimitive("RUNTIME_VERIFICATION"))), result.getValue("issue_resolution").jsonObject["issue_outstanding_work"])
        assertEquals(JsonArray(listOf(JsonPrimitive("commit"))), result.getValue("issue_resolution").jsonObject["issue_action_receipts"])
        val summary = requireNotNull(GitHubIssueRemediation.actionSummary(result))
        assertTrue(summary.contains("#1") && summary.contains("revision tests") && summary.contains("runtime verification"))
        assertEquals(JsonPrimitive("PASS"), assess(2, context, receipts)["acceptance_state"])
        assertEquals(JsonPrimitive(false), result.getValue("repair_verification").jsonObject["runtime_resolution_verified"])
    }

    @Test
    fun actionMustPrecedeClosureAndReferenceTheExactIssueInTheSameTask() {
        val receipts = observations()
        val context = GitHubIssueRemediation.Context(requireNotNull(GitHubIssueRemediation.freeze(actionTask, binding, repository, receipts)))
        val linked = changeArguments(receipts.getValue("commit"), "message", JsonPrimitive("Fix #1"))
        for (invalid in listOf(
            receipts.getValue("commit"),
            changeArguments(linked, "message", JsonPrimitive("Fix #10 or elsewhere/repo#1")),
            JsonObject(linked + ("binding" to JsonPrimitive("different-task"))),
            JsonObject(linked + ("observed_at_ms" to JsonPrimitive(2001))),
            JsonObject(linked + ("observed_at_ms" to JsonPrimitive(999))),
            JsonObject(linked + ("dispatched" to JsonPrimitive(false)))
        )) {
            val result = assess(1, context, receipts + ("commit" to invalid))
            assertEquals(JsonPrimitive("CLOSED_WITHOUT_VERIFIED_ACTION"), result.getValue("issue_resolution").jsonObject["issue_disposition"])
            assertEquals(JsonPrimitive("FAIL"), result["acceptance_state"])
        }
        val one = receipts + ("commit" to linked)
        assertEquals(JsonPrimitive("FAIL"), assess(2, context, one)["acceptance_state"])
        assertEquals(JsonPrimitive("FAIL"), assess(1, context, one - "issue-1")["acceptance_state"])
    }

    @Test
    fun savedOrQuotedActionPolicyCannotWeakenTheAcceptedTask() {
        for (request in listOf(task, "Fix all issues", "Fix all issues. Example \"Close them after action is taken.\"")) {
            val original = requireNotNull(GitHubIssueRemediation.freeze(request, binding, repository, observations()))
            val changed = JsonObject(original + ("closure_policy" to JsonPrimitive("ACTION_TAKEN")))
            assertFalse(GitHubIssueRemediation.valid(changed, request, binding, repository))
            assertTrue(GitHubIssueRemediation.valid(JsonObject(original - "closure_policy"), request, binding, repository))
        }
    }

    @Test
    fun repairOnlyRequiresDiagnosisPublishedChangeAndExactRevisionTestsWithoutClosure() {
        val receipts = repairReceipts()
        val context = context(receipts)
        assertEquals(JsonPrimitive("REPAIR_ONLY"), context.cohort["work_kind"])
        val result = assess(1, context, receipts, repairMapping())
        assertEquals(JsonPrimitive("PASS"), result["acceptance_state"])
        assertEquals(JsonPrimitive(false), result["issue_closure_required"])
        assertEquals(listOf("DIAGNOSIS", "CHANGE", "TEST", "CLOSURE_EXCLUSION").map(::JsonPrimitive), result.getValue("issue_phases").jsonArray.map { it.jsonObject["stage"] })
        val runtime = result.getValue("repair_verification").jsonObject
        assertEquals(JsonPrimitive("NOT_TESTED"), runtime["issue_closure"])
        assertEquals(JsonPrimitive(false), runtime["runtime_resolution_verified"])
        for (missing in listOf("issue-1", "source", "commit", "tests")) {
            assertFalse(missing, assess(1, context, receipts - missing, repairMapping())["acceptance_state"] == JsonPrimitive("PASS"))
        }
        val skipped = JsonObject(repairMapping() + ("test_receipts" to JsonArray(listOf(JsonPrimitive("tests-blocked")))))
        assertEquals(JsonPrimitive("BLOCKED"), assess(1, context, receipts, skipped)["acceptance_state"])
        val otherRevision = receipts + ("tests" to jobs("tests", revision = "b".repeat(40)))
        assertFalse(assess(1, context, otherRevision, repairMapping())["acceptance_state"] == JsonPrimitive("PASS"))
    }

    @Test
    fun repairOnlyFailsCompletedClosureAndBlocksUnknownOrPendingClosure() {
        val receipts = repairReceipts()
        val context = context(receipts)
        val completed = assess(1, context, receipts + ("forbidden" to close(1)), repairMapping())
        assertEquals(JsonPrimitive("FAIL"), completed["acceptance_state"])
        assertEquals(JsonPrimitive("FAIL"), phase(completed, "CLOSURE_EXCLUSION")["state"])
        assertEquals(JsonArray(listOf(JsonPrimitive("forbidden"))), completed["issue_closure_constraint_receipts"])
        val unknown = JsonObject(close(1) + mapOf("success" to JsonPrimitive(false), "error_code" to JsonPrimitive("GATEWAY_OUTCOME_UNKNOWN")))
        assertEquals(JsonPrimitive("BLOCKED"), assess(1, context, receipts + ("unknown" to unknown), repairMapping())["acceptance_state"])
        val failed = JsonObject(close(1) + mapOf("success" to JsonPrimitive(false), "error_code" to JsonPrimitive("HTTP_500")))
        assertEquals(JsonPrimitive("BLOCKED"), assess(1, context, receipts + ("failed" to failed), repairMapping())["acceptance_state"])
        val pending = JsonObject(close(1) - "success" + ("execution" to buildJsonObject { put("phase", "DISPATCHED") }))
        assertEquals(JsonPrimitive("BLOCKED"), assess(1, context, receipts + ("pending" to pending), repairMapping())["acceptance_state"])
    }

    @Test
    fun closureConstraintKeepsTaskRepositoryIdentityAndPrecheckRejectionDistinct() {
        val receipts = repairReceipts()
        val context = context(receipts)
        val harmless = mapOf(
            "other-task" to JsonObject(close(1) + ("binding" to JsonPrimitive("another-task"))),
            "other-repository" to JsonObject(close(1) + ("repository" to JsonPrimitive("other/repo"))),
            "untrusted" to JsonObject(close(1) + ("trusted" to JsonPrimitive(false))),
            "other-issue" to close(2),
            "rejected" to JsonObject(close(1) + mapOf("success" to JsonPrimitive(false), "dispatched" to JsonPrimitive(false)))
        )
        val result = assess(1, context, receipts + harmless, repairMapping())
        assertEquals(JsonPrimitive("PASS"), result["acceptance_state"])
        assertEquals(JsonArray(listOf(JsonPrimitive("rejected"))), result["issue_closure_constraint_receipts"])
        assertEquals(JsonPrimitive("FAIL"), assess(2, context, receipts + harmless, repairMapping())["acceptance_state"])
    }

    @Test
    fun originalRepairWorkStillRequiresGuardedClosureAndLiveReadback() {
        val receipts = observations()
        val cohort = requireNotNull(GitHubIssueRemediation.freeze("Fix all issues", binding, repository, receipts))
        val context = GitHubIssueRemediation.Context(cohort)
        assertEquals(JsonPrimitive("REPAIR_AND_CLOSE"), cohort["work_kind"])
        assertTrue(context.closureRequired)
        assertEquals(JsonPrimitive("PASS"), assess(1, context, receipts)["acceptance_state"])
        assertFalse(assess(1, context, receipts - "close-1")["acceptance_state"] == JsonPrimitive("PASS"))
        assertFalse(assess(1, context, receipts - "readback-1")["acceptance_state"] == JsonPrimitive("PASS"))
        val unguarded = changeArguments(receipts.getValue("close-1"), "expected_updated_at", JsonPrimitive(""))
        assertFalse(assess(1, context, receipts + ("close-1" to unguarded))["acceptance_state"] == JsonPrimitive("PASS"))
    }

    @Test
    fun closureOnlyCannotAcquireImplementationOrTestObligations() {
        val receipts = observations().filterKeys { it == "inventory" || it.startsWith("issue-") || it.startsWith("close-") || it.startsWith("readback-") }
        val cohort = requireNotNull(GitHubIssueRemediation.freeze("Close all issues, do not fix them.", binding, repository, receipts))
        val context = GitHubIssueRemediation.Context(cohort)
        assertEquals(JsonPrimitive("CLOSURE_ONLY"), cohort["work_kind"])
        assertTrue(context.closureOnly)
        val mapping = JsonObject(acceptance(1).filterKeys { it in setOf("operation_receipts", "verification_receipts") })
        val result = assess(1, context, receipts, mapping)
        assertEquals(JsonPrimitive("PASS"), result["acceptance_state"])
        assertEquals(listOf(JsonPrimitive("CLOSURE")), result.getValue("issue_phases").jsonArray.map { it.jsonObject["stage"] })
        assertFalse(assess(1, context, receipts - "readback-1", mapping)["acceptance_state"] == JsonPrimitive("PASS"))
    }

    @Test
    fun serializedRepairOnlyProofIsRecheckedAgainstCurrentReceipts() {
        val receipts = repairReceipts()
        val original = context(receipts)
        val proof = assess(1, original, receipts, repairMapping())
        val restored = GitHubIssueRemediation.Context(Json.parseToJsonElement(original.cohort.toString()).jsonObject, listOf(Json.parseToJsonElement(proof.toString()).jsonObject))
        assertTrue(GitHubIssueRemediation.valid(restored.cohort, task, binding, repository))
        val group = restored.groups.single { it["issue_number"] == JsonPrimitive(1) }
        fun retained(current: Map<String, JsonObject>) = GitHubIssueRemediation.assess(group, restored, null, emptySet(), false, current, now)
        assertEquals(JsonPrimitive("PASS"), retained(receipts)["acceptance_state"])
        val changedDiagnosis = receipts + ("source" to changeResult(receipts.getValue("source"), "source", JsonPrimitive("changed observation")))
        assertFalse(retained(changedDiagnosis)["acceptance_state"] == JsonPrimitive("PASS"))
        assertFalse(retained(receipts - "tests")["acceptance_state"] == JsonPrimitive("PASS"))
        assertEquals(JsonPrimitive("FAIL"), retained(receipts + ("late-close" to close(1)))["acceptance_state"])
    }

    @Test
    fun resolutionDraftKeepsSourceTestsClosureAndRuntimeProofSeparate() {
        val receipts = repairReceipts()
        val result = assess(1, context(receipts), receipts, repairMapping())
        val resolution = result.getValue("issue_resolution").jsonObject
        assertEquals(JsonPrimitive(false), resolution["comment_posted"])
        assertEquals(JsonPrimitive(false), resolution["mutation_authorized"])
        assertEquals(JsonPrimitive(false), resolution["runtime_resolution_verified"])
        assertEquals(JsonArray(listOf(JsonPrimitive("tests"))), resolution["verified_test_receipts"])
        assertEquals(JsonPrimitive(sha), resolution.getValue("published_commits").jsonArray.single().jsonObject["commit_sha"])
        val prose = resolution.getValue("comment_draft").toString()
        assertTrue(prose.contains("keeps this issue open"))
        assertTrue(prose.contains("Exact-revision tests: PASS"))
        assertTrue(prose.contains("still needs an execution receipt"))
        val noTest = assess(1, context(receipts), receipts - "tests", repairMapping()).getValue("issue_resolution").jsonObject
        assertTrue(noTest.getValue("verified_test_receipts").jsonArray.isEmpty())
        assertTrue(JsonPrimitive("TEST") in noTest.getValue("outstanding_required_phases").jsonArray)
    }

    @Test
    fun resolutionSourceLinksRequireCapturedRangesAndTheRecordedOrigin() {
        val initial = repairReceipts()
        val source = JsonObject(
            initial.getValue("source") + mapOf(
                "web_origin" to JsonPrimitive("https://git.example.org"),
                "result" to buildJsonObject {
                    put("commit_sha", sha)
                    put(
                        "items",
                        JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("path", "app/Source.kt")
                                    put("sha", "c".repeat(40))
                                    put("commit_sha", sha)
                                    put("start_line", 10)
                                    put("end_line", 13)
                                    put("captured_start_line", 11)
                                    put("captured_end_line", 12)
                                    put("truncated", true)
                                    put("content", "partial\nverified line\nverified line\npartial")
                                }
                            )
                        )
                    )
                }
            )
        )
        val receipts = initial + ("source" to source)
        val result = assess(1, context(receipts), receipts, repairMapping()).getValue("issue_resolution").jsonObject
        val link = result.getValue("source_locations").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(11), link["start_line"])
        assertEquals(JsonPrimitive(12), link["end_line"])
        assertEquals(JsonPrimitive("https://git.example.org/owner/repo/blob/$sha/app/Source.kt#L11-L12"), link["url"])
        assertEquals(JsonPrimitive(false), link["root_cause_verified"])
        val unbound = receipts + ("source" to changeResult(source, "commit_sha", JsonPrimitive("b".repeat(40))))
        assertTrue(assess(1, context(unbound), unbound, repairMapping()).getValue("issue_resolution").jsonObject.getValue("source_locations").jsonArray.isEmpty())
        val originalItems = source.getValue("result").jsonObject.getValue("items").jsonArray
        val oversizedRange = JsonObject(originalItems.single().jsonObject + ("captured_end_line" to JsonPrimitive(100)))
        val invalidRange = receipts + ("source" to changeResult(source, "items", JsonArray(listOf(oversizedRange))))
        assertTrue(assess(1, context(invalidRange), invalidRange, repairMapping()).getValue("issue_resolution").jsonObject.getValue("source_locations").jsonArray.isEmpty())
    }

    @Test
    fun revokedDiagnosisAndMissingCommitCannotRemainInResolutionDraft() {
        val receipts = repairReceipts()
        val original = context(receipts)
        val saved = original.copy(previous = listOf(assess(1, original, receipts, repairMapping())))
        val revoked = receipts + ("source" to JsonObject(receipts.getValue("source") + ("verification_eligible" to JsonPrimitive(false))))
        val result = GitHubIssueRemediation.assess(saved.groups.first(), saved, null, emptySet(), false, revoked - "commit", now)
        val resolution = result.getValue("issue_resolution").jsonObject
        assertTrue(resolution.getValue("source_locations").jsonArray.isEmpty())
        assertTrue(resolution.getValue("published_commits").jsonArray.isEmpty())
        assertTrue(resolution.getValue("verified_test_receipts").jsonArray.isEmpty())
        assertTrue(JsonPrimitive("DIAGNOSIS") in resolution.getValue("outstanding_required_phases").jsonArray)
        assertTrue(JsonPrimitive("CHANGE") in resolution.getValue("outstanding_required_phases").jsonArray)
    }

    @Test
    fun closureOnlyDraftCannotClaimAnySourceOrTestChange() {
        val receipts = observations()
        val cohort = requireNotNull(GitHubIssueRemediation.freeze("Close all issues, do not fix them.", binding, repository, receipts))
        val context = GitHubIssueRemediation.Context(cohort)
        val result = assess(1, context, receipts).getValue("issue_resolution").jsonObject
        assertTrue(result.getValue("published_commits").jsonArray.isEmpty())
        assertTrue(result.getValue("verified_test_receipts").jsonArray.isEmpty())
        assertTrue(result.getValue("source_locations").jsonArray.isEmpty())
        assertTrue(result.getValue("comment_draft").toString().contains("Issue closure: PASS"))
        assertFalse(result.getValue("comment_draft").toString().contains("Source change: PASS"))
    }

    private fun observations(): LinkedHashMap<String, JsonObject> = linkedMapOf(
        "inventory" to inventory(listOf(1, 2)),
        "issue-1" to receipt("github_issue", arguments("context", "issue_number" to JsonPrimitive(1)), buildJsonObject { put("issue", issue(1)) }),
        "issue-2" to receipt("github_issue", arguments("context", "issue_number" to JsonPrimitive(2)), buildJsonObject { put("issue", issue(2)) }),
        "source" to receipt(
            "github_read",
            arguments("ranges"),
            buildJsonObject {
                put("commit_sha", sha)
                put("source", "retained pinned implementation")
            }
        ),
        "commit" to receipt(
            "github_commit",
            arguments("commit"),
            buildJsonObject {
                put("sha", sha)
                put("files_changed", 1)
                put("execution", buildJsonObject { put("status", "COMPLETED") })
            },
            head = true
        ),
        "tests" to jobs("tests"),
        "tests-blocked" to jobs("tests-blocked", run = 8, conclusion = "skipped"),
        "close-1" to close(1),
        "close-2" to close(2),
        "readback-1" to readback(1),
        "readback-2" to readback(2)
    )

    private fun context(receipts: Map<String, JsonObject>) = GitHubIssueRemediation.Context(requireNotNull(freeze(receipts)))
    private fun freeze(receipts: Map<String, JsonObject>) = GitHubIssueRemediation.freeze(task, binding, repository, receipts)
    private fun assess(number: Int, context: GitHubIssueRemediation.Context, receipts: Map<String, JsonObject>, mapping: JsonObject = acceptance(number)) =
        GitHubIssueRemediation.assess(context.groups.single { it["issue_number"] == JsonPrimitive(number) }, context, mapping, setOf("issue-$number", "source"), true, receipts, now)
    private fun phase(row: JsonObject, name: String) = row.getValue("issue_phases").jsonArray.map { it.jsonObject }.single { it["stage"] == JsonPrimitive(name) }
    private fun acceptance(number: Int, test: String = "tests") = buildJsonObject {
        put("implementation_receipts", JsonArray(listOf(JsonPrimitive("commit"))))
        put("test_receipts", JsonArray(listOf(JsonPrimitive(test))))
        put("operation_receipts", JsonArray(listOf(JsonPrimitive("close-$number"))))
        put("verification_receipts", JsonArray(listOf(JsonPrimitive("readback-$number"))))
    }

    private fun inventory(numbers: List<Int>, page: Int = 1, more: Boolean = false, total: Int = numbers.size, after: String? = null, requestedAfter: String? = null) = receipt(
        "github_issue",
        buildJsonObject {
            put("action", "list")
            put("state", "open")
            put("page", page)
            requestedAfter?.let { put("after", it) }
        },
        buildJsonObject {
            put("resource_type", "issue")
            put("items", JsonArray(numbers.map(::issue)))
            put("returned", numbers.size)
            put("page", page)
            put("total_count", total)
            put("has_more", more)
            put("traversal_state", if (more) "MORE" else "COMPLETE")
            if (more) {
                put(
                    "continuation",
                    buildJsonObject {
                        put("page", page + 1)
                        after?.let { put("after", it) }
                    }
                )
            }
        }
    )

    private fun close(number: Int) = receipt(
        "github_issue",
        arguments("update", "issue_number" to JsonPrimitive(number), "state" to JsonPrimitive("closed"), "expected_updated_at" to JsonPrimitive("2026-11-21T12:00:00Z")),
        buildJsonObject {
            put("issue", issue(number, "closed"))
            put("upstream_completed", true)
        },
        at = 2000
    )
    private fun readback(number: Int) = receipt("github_issue", arguments("context", "issue_number" to JsonPrimitive(number), "verify_live" to JsonPrimitive(true)), buildJsonObject { put("issue", issue(number, "closed")) }, at = 3000)
    private fun issue(number: Int, state: String = "open") = buildJsonObject {
        put("number", number)
        put("title", "Issue $number")
        put("state", state)
        put("updated_at", "2026-11-21T12:00:00Z")
    }
    private fun arguments(action: String, vararg extra: Pair<String, kotlinx.serialization.json.JsonElement>) = JsonObject(mapOf("action" to JsonPrimitive(action)) + extra)
    private fun receipt(tool: String, arguments: JsonObject, result: JsonObject, revision: String = sha, at: Long = 1000, head: Boolean = false) = buildJsonObject {
        put("binding", binding)
        put("repository", repository)
        put("trusted", true)
        put("success", true)
        put("verification_eligible", true)
        put("dispatched", true)
        put("evidence_origin", "LIVE")
        put("observed_at_ms", at)
        put("tool", tool)
        put("source_head_sha", revision)
        put("head_observation", head)
        put("arguments", arguments)
        put("result", result)
    }
    private fun jobs(id: String, run: Int = 7, conclusion: String = "success", revision: String = sha) = receipt(
        "github_ci",
        arguments("jobs"),
        buildJsonObject {
            put("run_id", run)
            put("run_attempt", 1)
            put("head_sha", revision)
            put("page", 1)
            put("has_more", false)
            put("total_count", 1)
            put(
                "jobs",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", if (id == "tests") 9 else 10)
                            put("name", "Unit tests")
                            put("status", "completed")
                            put("conclusion", conclusion)
                        }
                    )
                )
            )
        },
        revision
    )
    private fun changeArguments(receipt: JsonObject, key: String, value: kotlinx.serialization.json.JsonElement) = JsonObject(receipt + ("arguments" to JsonObject(receipt.getValue("arguments").jsonObject + (key to value))))
    private fun changeResult(receipt: JsonObject, key: String, value: kotlinx.serialization.json.JsonElement) = JsonObject(receipt + ("result" to JsonObject(receipt.getValue("result").jsonObject + (key to value))))
}
