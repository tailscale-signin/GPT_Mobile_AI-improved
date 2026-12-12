package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubIssueIntentTest {
    @Test
    fun bulkRepairAndExplicitClosureKeepTheirDifferentObligations() {
        for (request in listOf("Fix every open issue", "Please resolve all reported issues", "Review all issues and fix them all", "Close all issues after fixing them")) {
            assertEquals(request, GitHubIssueIntent.WorkKind.REPAIR_AND_CLOSE, GitHubIssueIntent.kind(request))
        }
        for (request in listOf("Close all issues", "Review all issues and close them", "Close all issues, do not fix them")) {
            assertEquals(request, GitHubIssueIntent.WorkKind.CLOSURE_ONLY, GitHubIssueIntent.kind(request))
        }
    }

    @Test
    fun explicitKeepOpenInstructionsExcludeClosureWithoutDroppingRepair() {
        for (request in listOf(
            "Fix all issues but do not close them.",
            "Resolve every issue. Never close these issues.",
            "Repair all open issues and keep them open.",
            "Fix the remaining issues without closing them.",
            "Fix every issue, don't close.",
            "Fix all issues and leave the issues open."
        )) {
            assertEquals(request, GitHubIssueIntent.WorkKind.REPAIR_ONLY, GitHubIssueIntent.kind(request))
        }
    }

    @Test
    fun conflictingIssueRepairInstructionsStayRequestSpecific() {
        for (request in listOf(
            "Resolve all issues, do not fix.",
            "Fix every issue. Never repair them.",
            "Resolve all issues but don't fix or close them.",
            "Close all issues, never close them."
        )) {
            assertNull(request, GitHubIssueIntent.kind(request))
        }
        assertTrue(GitHubIssueIntent.repairsProhibited("Resolve all issues, do not fix."))
        assertFalse(GitHubIssueIntent.repairsProhibited("Resolve all issues and do not fix the unrelated README."))
    }

    @Test
    fun quotedRestrictionsAndUnrelatedTargetsCannotBroadenTheRestriction() {
        for (request in listOf(
            "Fix all issues. The log contains `do not close them`.",
            "Fix all issues.\n> Do not close them.",
            "Fix all issues but do not close PR #5.",
            "Fix all issues. Explain why users say 'never repair them'."
        )) {
            assertEquals(request, GitHubIssueIntent.WorkKind.REPAIR_AND_CLOSE, GitHubIssueIntent.kind(request))
        }
    }

    @Test
    fun reviewOfAPastedReportDoesNotBecomeBulkRepairAuthority() {
        val review = "Review the report below.\nWorked for 35s\n# Implementation update\nFix all issues and close them."
        assertNull(GitHubIssueIntent.kind(review))
        assertNull(GitHubIssueIntent.kind("Review this excerpt:\n> Fix all issues"))
        assertEquals(GitHubIssueIntent.WorkKind.REPAIR_AND_CLOSE, GitHubIssueIntent.kind("Implement all instructions below.\n> Fix all issues"))
    }

    @Test
    fun issueOnlyAcceptanceConsumesTheOriginalClauseAndRepository() {
        assertTrue(GitHubIssueIntent.issueOnlyObligation("Fix all issues in owner/repo and close them.", "owner/repo"))
        assertFalse(GitHubIssueIntent.issueOnlyObligation("Fix all issues in other/repo and close them.", "owner/repo"))
        assertFalse(GitHubIssueIntent.issueOnlyObligation("Fix all issues and run all release tests.", "owner/repo"))
        assertFalse(GitHubIssueIntent.issueOnlyObligation("Fix all issues but do not close them.", "owner/repo"))
    }

    @Test
    fun repairOnlyBindingSurvivesSerializationAndRejectsBroaderLegacyWorkKinds() {
        val request = "Fix all issues but do not close them."
        val group = buildJsonObject {
            put("id", "issue-1")
            put("issue_number", 1)
        }
        val accepted = buildJsonObject {
            put("schema", "github.issue-remediation-cohort.v1")
            put("binding", "accepted-task")
            put("repository", "owner/repo")
            put("request_digest", GitHubEvidenceBook.digest(request))
            put("work_kind", "REPAIR_ONLY")
            put("groups", JsonArray(listOf(group)))
        }
        val restored = Json.parseToJsonElement(accepted.toString()).jsonObject
        assertTrue(GitHubIssueRemediation.valid(restored, request, "accepted-task", "owner/repo"))
        assertFalse(GitHubIssueRemediation.valid(JsonObject(restored - "work_kind"), request, "accepted-task", "owner/repo"))
        assertFalse(GitHubIssueRemediation.valid(JsonObject(restored + ("work_kind" to JsonPrimitive("REPAIR_AND_CLOSE"))), request, "accepted-task", "owner/repo"))
        assertFalse(GitHubIssueRemediation.valid(restored, request, "other-task", "owner/repo"))
        val context = GitHubIssueRemediation.Context(restored)
        assertFalse(context.closureOnly)
        assertFalse(context.closureRequired)
        assertTrue(GitHubIssueRemediation.requirement(group, context).contains("closure is excluded"))
    }

    @Test
    fun legacyRepairCohortsRetainTheirAcceptedClosureObligation() {
        val request = "Fix all issues"
        val cohort = buildJsonObject {
            put("schema", "github.issue-remediation-cohort.v1")
            put("binding", "accepted-task")
            put("repository", "owner/repo")
            put("request_digest", GitHubEvidenceBook.digest(request))
            put("groups", JsonArray(emptyList()))
        }
        assertTrue(GitHubIssueRemediation.valid(cohort, request, "accepted-task", "owner/repo"))
        assertTrue(GitHubIssueRemediation.Context(cohort).closureRequired)
    }
}
