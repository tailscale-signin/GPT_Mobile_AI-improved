package dev.chungjungsoo.gptmobile.presentation.ui.workspace

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubRequirementProgressTest {
    private fun read(json: String, retained: Boolean = true) = GitHubRequirementProgress.read(Json.parseToJsonElement(json).jsonObject, retained)

    @Test fun eightVerifiedClaimsCannotCompleteEightUntestedRequirements() {
        val rows = (1..8).joinToString(",") { """{"criterion":"Item $it","state":"NOT_TESTED","blocker_code":"MATCHING_EVIDENCE_MISSING","required":true}""" }
        val model = read("""{"acceptance_verified_claim_count":8,"acceptance_ledger":{"requirements":[$rows],"capabilities":[{"state":"PASS"}]}}""")
        assertEquals(0, model.verified)
        assertEquals(8, model.rows.size)
        assertTrue(model.rows.first().guidance.orEmpty().contains("evidence"))
        assertEquals(GitHubAcceptanceStatus.NOT_TESTED, model.verdict(completed = true, blocked = false))
    }

    @Test fun excludesOptionalRowsAndUsesOnlyRequiredEvidence() {
        val progress = read("""{"acceptance_ledger":{"requirements":[{"criterion":"Test","state":"PASS","required":true},{"criterion":"Optional","state":"FAIL","required":false}],"requirement_counts":{"required":1,"excluded":1,"total":2,"required_passed":1}}}""")
        assertFalse(progress.inconsistent)
        assertEquals(1, progress.excluded)
        assertEquals(1, progress.verified)
        assertEquals("Test", progress.rows.single().requirement)
        assertEquals(GitHubAcceptanceStatus.PASS, progress.verdict(true, false))
        assertEquals(GitHubAcceptanceStatus.BLOCKED, progress.verdict(true, true))
    }

    @Test fun linkedResultCountsBelongOnlyToTheirRequirementAndCannotEstablishPass() {
        val fields = """"criterion":"Check","state":"NOT_TESTED","eligible_receipt_count":4,"excluded_receipt_count":2"""
        val progress = read("""{"acceptance_ledger":{"requirements":[{$fields,"receipt_count_scope":"LINKED_CRITERION_EVIDENCE"},{$fields}]}}""")
        assertEquals("Linked results · 4 eligible · 2 excluded", progress.rows.first().evidenceSummary)
        assertEquals(null, progress.rows.last().evidenceSummary)
        assertEquals(0, progress.verified)
    }

    @Test fun staleMalformedOrEmptyRecordsNeverCreateProof() {
        val legacy = """{"requirements":[{"requirement":"Test","status":"PASSED"}]}"""
        assertEquals(GitHubAcceptanceStatus.PASS, read(legacy).verdict(true, false))
        assertEquals(GitHubAcceptanceStatus.BLOCKED, read(legacy, false).verdict(true, false))
        val records = listOf(
            """{"completion_verified":true}""",
            """{"acceptance_ledger":{"requirements":[]}}""",
            """{"acceptance_ledger":{"requirements":[{"state":"PASS","required":false}]}}""",
            """{"acceptance_ledger":{"requirements":[{"state":"PASS","evaluation_state":"INVALIDATED"}]}}""",
            """{"acceptance_ledger":{"requirements":[{"state":"PASS"},null]}}""",
            """{"acceptance_ledger":{"requirements":[{"state":"PASS"}],"requirement_counts":{"required":2}}}""",
            """{"acceptance_ledger":null,"requirements":[{"status":"PASS"}]}"""
        )
        for (record in records) assertFalse(record, read(record).verdict(true, false) == GitHubAcceptanceStatus.PASS)
    }

    @Test fun partiallyVerifiedRunHasSeparateFailureAndUntestedCounts() {
        val progress = read("""{"acceptance_ledger":{"requirements":[{"criterion":"Read","state":"PASS"},{"criterion":"Check","state":"NOT_TESTED","acceptance_mismatch":"NO_MATCHING_CLAIMS"}]}}""")
        assertEquals(1, progress.verified)
        assertEquals(2, progress.rows.size)
        assertTrue(progress.rows.last().guidance.orEmpty().contains("saved results"))
        assertEquals(GitHubAcceptanceStatus.NOT_TESTED, progress.verdict(false, false))
    }
}
