package dev.chungjungsoo.gptmobile.presentation.ui.workspace

import dev.chungjungsoo.gptmobile.data.agent.tool.EngineeringCiVerdict
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReviewChecksTest {
    private val sha = "a".repeat(40)
    private val other = "b".repeat(40)
    private val required = """{"name":"Android","appId":8}"""

    private fun receipt(
        id: Long = 1L,
        app: Long = 8L,
        head: String = sha,
        result: String = "SUCCESS",
        state: String = "COMPLETED",
        source: String = "check_run"
    ) = """{"name":"Android","source":"$source","status":"$state","conclusion":"$result","appId":$app,"headSha":"$head","id":$id}"""

    private fun snapshot(checks: String, rules: String = required) =
        GitHubReviewChecks.required("""{"sha":"$sha","required":[$rules],"checks":[$checks]}""")

    @Test fun requiredChecksSelectLatestMatchingAttemptRegardlessOfOrder() {
        val checks = listOf(
            receipt(id = 15, head = other),
            receipt(id = 11, app = 3),
            receipt(id = 8, result = "FAILURE"),
            receipt(id = 5),
            receipt(id = 17, source = "status")
        )
        for (order in listOf(checks, checks.reversed())) {
            val view = requireNotNull(snapshot(order.joinToString()))
            assertEquals(sha, view.sha)
            val row = view.rows.single()
            assertEquals(8L, row.attempt?.runId)
            assertEquals(EngineeringCiVerdict.FAILED, row.verdict)
        }
    }

    @Test fun staleWrongProducerAndMissingChecksStayPending() {
        val rows = requireNotNull(snapshot(listOf(receipt(head = other), receipt(app = 9)).joinToString(), """$required,{"name":"Build"}""")).rows
        assertEquals(2, rows.size)
        assertTrue(rows.all { it.attempt == null && it.verdict == EngineeringCiVerdict.PENDING })
    }

    @Test fun ambiguousProducersAndDuplicateIdsCannotPickAGreenAttempt() {
        val ambiguous = requireNotNull(snapshot(receipt() + "," + receipt(app = 2), """{"name":"Android"}"""))
        assertNull(ambiguous.rows.single().attempt)
        val duplicate = requireNotNull(snapshot(receipt() + "," + receipt(result = "FAILURE")))
        assertNull(duplicate.rows.single().attempt)
    }

    @Test fun nonSuccessAndInFlightResultsNeverAppearPassed() {
        fun verdict(json: String) = requireNotNull(snapshot(json)).rows.single().verdict
        assertEquals(EngineeringCiVerdict.PASSED, verdict(receipt()))
        assertEquals(EngineeringCiVerdict.PENDING, verdict(receipt(state = "IN_PROGRESS")))
        assertEquals(EngineeringCiVerdict.FAILED, verdict(receipt(result = "CANCELLED")))
        for (result in listOf("SKIPPED", "NEUTRAL", "ACTION_REQUIRED", "unknown")) {
            assertEquals(EngineeringCiVerdict.BLOCKED, verdict(receipt(result = result)))
        }
    }

    @Test fun legacyStatusRequiresAnUnpinnedRuleAndTheExactHead() {
        val status = """{"name":"Android","source":"status","headSha":"$sha","id":77,"status":"COMPLETED","conclusion":"SUCCESS"}"""
        val unpinned = requireNotNull(snapshot(status, """{"name":"Android"}""")).rows.single()
        assertEquals(EngineeringCiVerdict.PASSED, unpinned.verdict)
        assertEquals(77L, unpinned.attempt?.runId)
        assertEquals(EngineeringCiVerdict.PENDING, requireNotNull(snapshot(status)).rows.single().verdict)
    }

    @Test fun missingPolicyAndMalformedReceiptsNeverBecomeSuccess() {
        assertNull(GitHubReviewChecks.required("{"))
        assertNull(snapshot(receipt(), """{"name":"Android","appId":"8"}"""))
        assertNull(snapshot(receipt() + ",null"))
        val missing = requireNotNull(snapshot(receipt(), ""))
        assertTrue(missing.rows.isEmpty())
        assertNotNull(missing.guidance)
    }

    @Test fun rawBranchChecksShowOnlyThisHeadAndWarnOnPartialCoverage() {
        val page = Json.parseToJsonElement(
            """{"total_count":45,"has_more":true,"check_runs":[
                {"id":10,"head_sha":"$other","name":"Old","status":"completed","conclusion":"success"},
                {"id":11,"head_sha":"$sha","name":"Build","status":"completed","conclusion":"success"},
                {"id":12,"head_sha":"$sha","name":"Android","status":"queued","conclusion":null}
            ]}"""
        ).jsonObject
        val view = requireNotNull(GitHubReviewChecks.observed(sha, page))
        assertEquals(listOf("Android", "Build"), view.rows.map { it.name })
        assertEquals(EngineeringCiVerdict.PENDING, view.rows.first().verdict)
        assertTrue(view.guidance.orEmpty().contains("page"))
        assertNull(GitHubReviewChecks.observed(sha.take(7), page))
    }
}
