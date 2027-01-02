package dev.chungjungsoo.gptmobile.presentation.ui.setting

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubIssuePreviewTest {
    private fun record(detail: Boolean, date: String = "2026-12-31", state: String = "open", bound: Int = 7): String {
        val row = """{"number":7,"title":"Issue","labels":["severity: high"],"body":"private body","updated_at":"${date}T06:00:00Z","state":"$state"}"""
        return buildJsonObject {
            put("payload", if (detail) """{"issue":$row}""" else """{"resource_type":"issue","items":[$row]}""")
            put(
                "execution",
                buildJsonObject {
                    put("schema", "github.dispatch.v1")
                    put("phase", "OBSERVED")
                    put("parent_result_successful", true)
                    put(
                        "resource_context",
                        buildJsonObject {
                            put("owner", "owner")
                            put("repo", "repo")
                            if (detail) put("issue_number", JsonPrimitive(bound))
                        }
                    )
                }
            )
        }.toString()
    }

    @Test fun newerListSupersedesOldDetailWithoutImplyingARepair() {
        fun read(text: String) = GitHubIssuePreview.read(text, "Owner/Repo", "receipt")
        val detail = read(record(true))
        val listed = read(record(false))
        val refreshed = read(record(false, "2027-01-01", "closed"))
        val first = GitHubIssuePreview.latest(detail + listed).single()
        assertTrue(first.inspected)
        assertEquals("High", first.priorityLabel)
        assertFalse(first.toString().contains("private body"))
        val current = GitHubIssuePreview.latest(refreshed + detail).single()
        assertTrue(current.closed)
        assertFalse(current.inspected)
    }

    private val head = "a".repeat(40)

    private fun verification(
        retained: Boolean = true,
        evaluated: String = "EVALUATED",
        revision: String = head,
        linked: String = """"commit","check"""",
        number: Int = 7,
        state: String = "PASS"
    ): JsonObject = Json.parseToJsonElement(
        """
        {
          "evidence_retention_complete": $retained,
          "acceptance_ledger": {
            "requirements": [{
              "issue_number": 7,
              "required": true,
              "evaluation_state": "$evaluated",
              "issue_revisions": ["$head"],
              "receipt_ids": [$linked],
              "repair_verification": {
                "schema": "github.repair-verification-ledger.v1",
                "repository": "Owner/Repo",
                "issue_number": $number,
                "source_change": "PASS",
                "fix_revisions": ["$revision"],
                "exact_revision_tests": "$state"
              },
              "issue_resolution": {
                "schema": "github.issue-resolution.v1",
                "basis": "REVALIDATED_ISSUE_PHASES_AND_LINKED_RECEIPTS",
                "issue_number": 7,
                "repository": "owner/repo",
                "published_commits": [{"commit_sha": "$head", "receipt_id": "commit"}],
                "verified_test_receipts": ["check"]
              }
            }]
          }
        }
        """.trimIndent()
    ) as JsonObject

    @Test fun repairSummariesRequireLinkedCommitAndTestEvidenceAtOneRevision() {
        fun repairs(report: JsonObject) = GitHubIssuePreview.repairs(report, "owner/repo")
        val observed = GitHubIssuePreview.read(record(true), "owner/repo", "r", repairs(verification())).single()
        assertFalse(observed.closed)
        val repair = requireNotNull(observed.repair)
        assertEquals("Change committed · aaaaaaaaaaaa · Tests passed", repair.summary(head))
        assertTrue(repair.summary("b".repeat(40)).contains("on that commit"))
        assertFalse(repairs(verification(linked = """"commit"""")).getValue(7).testsPassed)
        for (state in listOf("NOT_TESTED", "PENDING", "CANCELLED", "SKIPPED", "FAIL")) {
            assertFalse(repairs(verification(state = state)).getValue(7).testsPassed)
        }
        assertTrue(repairs(verification(linked = """"check"""")).isEmpty())
        assertTrue(repairs(verification(evaluated = "INVALIDATED")).isEmpty())
        assertTrue(repairs(verification(number = 8)).isEmpty())
        assertTrue(repairs(verification(retained = false)).isEmpty())
        assertTrue(repairs(verification(revision = "b".repeat(40))).isEmpty())
        assertTrue(GitHubIssuePreview.repairs(verification(), "owner/other").isEmpty())
    }

    @Test fun rejectsUnboundOrUnsuccessfulEvidence() {
        val valid = record(true)
        assertTrue(GitHubIssuePreview.read(valid, "owner/other", "r").isEmpty())
        assertTrue(GitHubIssuePreview.read(record(true, bound = 8), "owner/repo", "r").isEmpty())
        assertTrue(GitHubIssuePreview.read(valid.replace("OBSERVED", "REJECTED"), "owner/repo", "r").isEmpty())
        assertTrue(GitHubIssuePreview.read("{}", "owner/repo", "r").isEmpty())
    }
}
