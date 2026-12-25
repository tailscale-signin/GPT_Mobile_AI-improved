package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReviewWavePlanningTest {
    @Test fun interactionReviewPrefersLocatedProductionChangesOverBareHeaders() {
        fun score(path: String, headers: String = "") = GitHubReviewSourceQueue.reviewLocationPriority(
            buildJsonObject {
                put("filename", path)
                put("hunk_headers", headers)
            }
        )
        val changed = "@@ -230,7 +233,8 @@"
        assertTrue(score("app/src/main/Policy.kt", changed) > score("app/src/main/Policy.kt"))
        assertTrue(score("app/src/main/Policy.kt") > score("scripts/check.py"))
        assertEquals(0, score("app/src/test/PolicyTest.kt", changed))
        assertEquals(0, score("inventory.json", changed))
    }

    private val head = "a".repeat(40)
    private val base = "b".repeat(40)
    private val task = "Review this branch.\nBaseline: $base"
    private val tools = listOf("github_context", "github_read").map { GitHubOperationTool.definition(it).copy(githubSelectedRepository = "owner/repo", githubSelectedRef = "feature") }

    private fun receipts(incomplete: Boolean): Map<String, JsonObject> {
        fun receipt(arguments: JsonObject, data: JsonObject) = buildJsonObject {
            put("tool", "github_context")
            put("binding", "selected")
            put("repository", "owner/repo")
            put("trusted", true)
            put("verification_eligible", true)
            put("success", true)
            put("arguments", arguments)
            put("result", data)
            put("observed_at_ms", 1000)
            put("epoch", 1)
        }
        return linkedMapOf(
            "status" to receipt(
                buildJsonObject { put("action", "status") },
                buildJsonObject {
                    put("branch", "feature")
                    put("default_branch", "main")
                    put("commit_sha", head)
                }
            ),
            "compare" to receipt(
                buildJsonObject {
                    put("action", "changes")
                    put("base_sha", base)
                    put("commit_sha", head)
                    put("page", 1)
                    put("per_page", 100)
                },
                buildJsonObject {
                    put("base_sha", base)
                    put("head_sha", head)
                    put("files_total", if (incomplete) 1100 else 4)
                    put("page", 1)
                    put("per_page", 100)
                    put("has_more", incomplete)
                    put(
                        "files",
                        JsonArray(
                            (1..4).map {
                                buildJsonObject {
                                    put("filename", "src/File$it.kt")
                                    put("status", "modified")
                                    put("patch", "@@ -400,4 +500,5 @@")
                                }
                            }
                        )
                    )
                }
            )
        )
    }

    @Test fun completedInventoryProducesOnePairAndKeepsSourceCorrectnessUnverified() {
        val plan = requireNotNull(GitHubReviewComparison.plan(task, tools, receipts(false), sourceCallLimit = 2, sourceRangesPerCall = 1))
        assertEquals(2, plan.nextCalls.size)
        assertEquals(plan.nextCalls.first(), plan.nextCall)
        assertEquals(setOf(JsonPrimitive(base), JsonPrimitive(head)), plan.nextCalls.map { it.arguments["commit_sha"] }.toSet())
        assertTrue(plan.nextCalls.all { (it.arguments["ranges"] as JsonArray).size == 1 })
        assertTrue(plan.nextCalls.all { it.callId.startsWith(GitHubReviewWave.CALL_PREFIX) })
        assertEquals(JsonPrimitive("DEPENDENCY_VALIDATED_PINNED_READS"), plan.checkpoint["dispatch_policy"])
        assertEquals(JsonPrimitive("SYNTHESIZE_SOURCE_WAVE"), plan.checkpoint["next_phase"])
        assertEquals(JsonPrimitive(false), plan.checkpoint["source_review_verified"])
        assertEquals(plan.nextCall?.arguments, (plan.checkpoint["required_read"] as JsonObject)["arguments"])
        assertEquals(JsonPrimitive("SCHEMA_ADMITTED"), plan.checkpoint["schema_admission"])
    }

    @Test fun incompleteInventoryCanYieldASmallPairWithoutClaimingComparisonCoverage() {
        val plan = requireNotNull(GitHubReviewComparison.plan(task, tools, receipts(true), sourceCallLimit = 2, sourceRangesPerCall = 1))
        assertEquals(2, plan.nextCalls.size)
        assertEquals(JsonPrimitive("COMPARISON_PAGES_PENDING"), plan.checkpoint["state"])
        assertEquals(JsonPrimitive(false), plan.checkpoint["comparison_verified"])
        assertEquals(JsonPrimitive(false), plan.checkpoint["source_review_verified"])
    }

    @Test fun exhaustedOrSingleCallAdmissionNeverEmitsAnUnaffordablePair() {
        val rows = receipts(false)
        assertEquals(1, GitHubReviewComparison.plan(task, tools, rows, sourceCallLimit = 1)?.nextCalls?.size)
        val stopped = requireNotNull(GitHubReviewComparison.plan(task, tools, rows, sourceCallLimit = 0))
        assertTrue(stopped.nextCalls.isEmpty())
        assertFalse("next_call" in stopped.checkpoint)
        assertFalse("next_phase" in stopped.checkpoint)
        assertTrue(GitHubReviewComparison.plan(task, tools, rows, acquireSource = false)?.nextCalls?.isEmpty() == true)
    }

    @Test fun aMissingSourceSchemaRetainsTheFirstExactBlockedReadForReadmission() {
        val admitted = tools.filter { it.name != "github_read" }
        val plan = requireNotNull(GitHubReviewComparison.plan(task, admitted, receipts(false), authorizedTools = tools, sourceRangesPerCall = 1))
        assertTrue(plan.nextCalls.isEmpty())
        val required = plan.checkpoint["required_read"] as JsonObject
        assertEquals(JsonPrimitive("github_read"), required["tool"])
        assertEquals(JsonPrimitive(head), (required["arguments"] as JsonObject)["commit_sha"])
        assertEquals(JsonPrimitive("SCHEMA_NOT_ADMITTED"), plan.checkpoint["schema_admission"])
    }

    @Test fun anAttemptedBatchMemberDoesNotReplaceTheRemainingExactReadObligation() {
        val rows = receipts(false)
        val first = requireNotNull(GitHubReviewComparison.plan(task, tools, rows))
        val attempted = first.nextCalls.first()
        val observation = buildJsonObject {
            put("tool", attempted.name)
            put("call_id", attempted.callId)
            put("binding", "selected")
            put("repository", "owner/repo")
            put("trusted", true)
            put("verification_eligible", true)
            put("success", false)
            put("arguments", attempted.arguments)
            put("result", JsonObject(emptyMap()))
        }
        val next = requireNotNull(GitHubReviewComparison.plan(task, tools, rows + ("attempted-head" to observation)))
        assertEquals(first.nextCalls[1].arguments, next.nextCall?.arguments)
        assertEquals(next.nextCall?.arguments, (next.checkpoint["required_read"] as JsonObject)["arguments"])
        assertEquals(JsonPrimitive(false), next.checkpoint["source_review_verified"])
    }
}
