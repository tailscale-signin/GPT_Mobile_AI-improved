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
