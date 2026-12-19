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

class GitHubIndependentCriteriaTest {
    private val head = "a".repeat(40)
    private val context = buildJsonObject {
        put("binding", "task")
        put("repository", "owner/repo")
        put("observed_head_sha", head)
    }

    private fun source(path: String, start: Int = 1, end: Int = 4, revision: String = head) = buildJsonObject {
        put("binding", "task")
        put("repository", "owner/repo")
        put("tool", "github")
        put("trusted", true)
        put("success", true)
        put("immutable", true)
        put("verification_eligible", true)
        put("observed_at_ms", 999)
        put("source_head_sha", revision)
        put("arguments", buildJsonObject { put("action", "read_ranges") })
        put(
            "result",
            buildJsonObject {
                put("commit_sha", revision)
                val window = buildJsonObject {
                    put("path", path)
                    put("commit_sha", revision)
                    put("sha", "b".repeat(40))
                    put("expected_blob_sha", "b".repeat(40))
                    put("start_line", start)
                    put("end_line", end)
                    put("total_lines", 4)
                    put("content", (start..end).joinToString("\n") { "line $it" })
                    put("range_complete", true)
                }
                put("items", JsonArray(listOf(window)))
            }
        )
    }

    private fun assess(task: String, paths: Map<String, JsonObject>, mapped: List<String>, decision: Boolean = false): JsonObject {
        val claims = paths.keys.map { id ->
            buildJsonObject {
                put("kind", "fact")
                put("status", "VERIFIED")
                put("receipt_id", id)
            }
        }
        val answer = buildJsonObject {
            put("completion_verified", true)
            put("requirement_claims", buildJsonObject { mapped.forEach { put(GitHubRequestCompletion.id(it), JsonArray(claims.indices.map(::JsonPrimitive))) } })
        }
        val pending = buildJsonObject {
            put("trusted", true)
            put("tool", "github_decide")
            put("error_code", "USER_INPUT_REQUIRED")
        }
        return GitHubRequestCompletion.evaluate(task, claims, answer, if (decision) paths + ("pending" to pending) else paths)
    }

    @Test fun onePassedTwoBlockedAndOneUntouchedCriterionRemainDistinctAfterAnInterruption() {
        val required = listOf("Implement the change", "Run relevant tests", "Inspect source file Foo.kt", "Inspect source file Bar.kt")
        val task = required.joinToString("\n")
        val result = assess(task, mapOf("source" to source("Foo.kt")), listOf(required[2]), decision = true)
        val ledger = GitHubAcceptanceLedger.snapshot(result.getValue("requirements").jsonArray)
        val rows = ledger.getValue("requirements").jsonArray.map { it.jsonObject }
        assertEquals(listOf("BLOCKED", "BLOCKED", "PASSED", "UNATTEMPTED").map(::JsonPrimitive), rows.map { it["progress_state"] })
        assertEquals(JsonPrimitive(1), ledger.getValue("criterion_progress").jsonObject["attempted"])
        assertEquals(JsonPrimitive(false), result["completion_verified"])
        assertEquals(JsonPrimitive(false), ledger["completion_verified"])
        assertEquals(JsonArray(listOf(JsonPrimitive("source"))), rows[2]["receipt_ids"])
        assertEquals(JsonArray(emptyList()), rows[3]["receipt_ids"])
        val replay = buildJsonObject { put("acceptance_ledger", ledger) }
        assertEquals(rows[3], GitHubAcceptanceWork.outstanding(replay).first())
        val message = GitHubAnswerPresentation.remainingWork(result)
        assertTrue(message, "1 of 4 criteria verified" in message && "2 blocked" in message && "1 not attempted" in message)
        assertTrue(message, "Bar.kt" in message)
    }

    @Test fun exhaustiveRequestNeedsAnInventoryOrEveryWindowOfTheNamedFileAtOneRevision() {
        val partial = mapOf("start" to source("Foo.kt", end = 2))
        val all = partial + ("rest" to source("Foo.kt", start = 3))
        val task = "Read the entire source file Foo.kt"
        fun verified(receipts: Map<String, JsonObject>) = assess(task, receipts, listOf(task))["completion_verified"] == JsonPrimitive(true)
        assertFalse(verified(partial))
        assertFalse(verified(partial + ("rest" to source("Foo.kt", start = 3, revision = "c".repeat(40)))))
        assertFalse(verified(partial + ("rest" to source("Foo.kt", start = 4))))
        assertTrue(verified(all))
        for (broad in listOf("Inspect all source files", "Read every source file", "Inspect the whole codebase")) {
            val result = assess(broad, all, listOf(broad))
            assertEquals(broad, JsonPrimitive(false), result["completion_verified"])
            val row = result.getValue("requirements").jsonArray.single().jsonObject
            assertEquals(JsonPrimitive("EXHAUSTIVE"), row.getValue("criterion_contract").jsonObject["coverage_scope"])
            assertEquals(GitHubAcceptanceLedger.Progress.PARTIAL, GitHubAcceptanceLedger.progress(row))
            assertTrue(GitHubAcceptanceWork.step(row)!!.action.contains("inventory"))
        }
    }

    @Test fun excludedCriteriaAndInconsistentDependentPassCannotCloseTheTask() {
        val inconsistent = buildJsonObject {
            put("id", "validation")
            put("acceptance_state", "PASS")
            put("pending_dependencies", JsonArray(listOf(JsonPrimitive("publish"))))
        }
        val excluded = buildJsonObject {
            put("id", "optional")
            put("required", false)
            put("status", "NOT_REQUESTED")
        }
        val ledger = GitHubAcceptanceLedger.snapshot(JsonArray(listOf(inconsistent, excluded)))
        assertEquals(JsonPrimitive(false), ledger["completion_verified"])
        val counts = ledger.getValue("criterion_progress").jsonObject
        assertEquals(JsonPrimitive(1), counts["required"])
        assertEquals(JsonPrimitive(1), counts["BLOCKED"])
        assertEquals(JsonPrimitive(1), counts["NOT_APPLICABLE"])
        assertEquals(JsonPrimitive(0), counts["attempted"])
    }

    @Test fun retainedReadProofCannotDependOnAnUnrelatedSiblingReceipt() {
        val requirements = listOf("Inspect source file Foo.kt", "Inspect source file Bar.kt", "Identify correctness defects", "Inspect source file Baz.kt")
        val task = requirements.joinToString("\n")
        val criteria = GitHubAcceptanceContract.criteria(task, requirements)
        val progress = buildJsonObject {
            put("binding", "task")
            put("request_digest", GitHubEvidenceBook.digest(task))
            put(
                "requirements",
                JsonArray(
                    criteria.map { item ->
                        buildJsonObject {
                            put("id", item.id)
                            put("requirement", item.text)
                            put("criterion_contract", item.json())
                            put("acceptance_state", "NOT_TESTED")
                        }
                    }
                )
            )
        }
        val receipts = mapOf("foo" to source("Foo.kt"), "baz" to source("Baz.kt"))
        val report = GitHubCriterionIncremental.evaluate(task, progress, criteria, receipts, context, 1000, 1)
        val rows = report.getValue("requirements").jsonArray.map { it.jsonObject }
        assertEquals(JsonArray(listOf(JsonPrimitive("foo"))), rows[0]["receipt_ids"])
        assertEquals(JsonArray(emptyList()), rows[1]["receipt_ids"])
        assertEquals(JsonArray(listOf(JsonPrimitive(criteria[1].id))), rows[2]["pending_dependencies"])
        assertEquals(JsonArray(listOf(JsonPrimitive("baz"))), rows[3]["receipt_ids"])
        val qualified = GitHubCriterionContinuity.record(report, receipts, context, 1000, 1)
        val recovered = GitHubCriterionContinuity.preserve(qualified, progress, receipts - "foo", context, 1001, 1)
        val resumed = recovered.getValue("requirements").jsonArray.map { it.jsonObject }
        assertEquals(JsonPrimitive("INVALIDATED"), resumed[0]["evaluation_state"])
        assertEquals(JsonPrimitive("PASS"), resumed[3]["acceptance_state"])
        assertEquals(JsonPrimitive(false), report["completion_verified"])
    }
}
