package dev.chungjungsoo.gptmobile.presentation.ui.setting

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

    @Test fun rejectsUnboundOrUnsuccessfulEvidence() {
        val valid = record(true)
        assertTrue(GitHubIssuePreview.read(valid, "owner/other", "r").isEmpty())
        assertTrue(GitHubIssuePreview.read(record(true, bound = 8), "owner/repo", "r").isEmpty())
        assertTrue(GitHubIssuePreview.read(valid.replace("OBSERVED", "REJECTED"), "owner/repo", "r").isEmpty())
        assertTrue(GitHubIssuePreview.read("{}", "owner/repo", "r").isEmpty())
    }
}
