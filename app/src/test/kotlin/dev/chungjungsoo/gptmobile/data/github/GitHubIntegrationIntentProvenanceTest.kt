package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubIntegrationIntentProvenanceTest {
    private val head = "a".repeat(40)
    private fun json(value: String) = Json.parseToJsonElement(value) as JsonObject

    @Test fun diagnosticSpellingAndExplicitGitHubCoverageUseTheIntegrationSuite() {
        listOf(
            "Test all intergration with Github",
            "Please test all intergrations with GitHub",
            "Test all integrations with GitHub",
            "Test all GitHub capabilities",
            "Test all GitHub operations"
        ).forEach { request -> assertTrue(request, GitHubTestChecklist.integration(request)) }
    }

    @Test fun spellingRecoveryDoesNotTurnImplementationAdviceOrUnrelatedTestsIntoSuiteRequests() {
        listOf(
            "Implement all GitHub integration fixes",
            "Fix the intergration with Github",
            "Explain GitHub integration problems",
            "Review test coverage for GitHub integrations",
            "Test all payroll operations",
            "Test the intergration with payroll",
            "Do a test of the gateway Integration"
        ).forEach { request -> assertFalse(request, GitHubTestChecklist.integration(request)) }
    }

    @Test fun contextBundleReportUsesReturnedBranchAtItsObservedRevision() {
        val receipt = json(
            """{"receipt_id":"bundle","trusted":true,"success":true,"tool":"repository_graph__api","branch":"main","source_head_sha":"$head","arguments":{"action":"task_context_bundle"},"result":{"schema":"repository.task_context.v1","branch":"feature/windows-native-benchmark-kit","source_sha":"$head","commit_sha":"$head"}}"""
        )
        val row = GitHubTaskCoverage.rows(mapOf("bundle" to receipt)).single()
        assertEquals(JsonPrimitive("feature/windows-native-benchmark-kit"), row["branch"])
        assertEquals(JsonPrimitive(head), row["commit_sha"])
        assertEquals(JsonArray(listOf(JsonPrimitive("bundle"))), row["receipt_ids"])
        assertEquals(JsonPrimitive(1), row["successful_observations"])
    }

    @Test fun conflictingReturnedRevisionDoesNotBorrowTheWorkspaceBranch() {
        val other = "b".repeat(40)
        val receipt = json(
            """{"receipt_id":"conflict","trusted":true,"success":true,"tool":"repository_graph","branch":"main","source_head_sha":"$head","arguments":{"action":"task_context_bundle"},"result":{"branch":"feature/other","source_sha":"$other"}}"""
        )
        val row = GitHubTaskCoverage.rows(mapOf("conflict" to receipt)).single()
        assertEquals(JsonPrimitive("Resource branch not recorded"), row["branch"])
        assertEquals(JsonPrimitive(head), row["commit_sha"])
    }

    @Test fun conflictingSourceRevisionFieldsCannotBorrowOneFieldForABranchLabel() {
        val other = "b".repeat(40)
        for ((source, commit) in listOf(head to other, other to head)) {
            val receipt = json(
                """{"receipt_id":"conflict","trusted":true,"success":true,"tool":"repository_graph","branch":"main","source_head_sha":"$head","arguments":{"action":"task_context_bundle"},"result":{"branch":"feature/other","source_sha":"$source","commit_sha":"$commit"}}"""
            )
            val row = GitHubTaskCoverage.rows(mapOf("conflict" to receipt)).single()
            assertEquals(JsonPrimitive("Resource branch not recorded"), row["branch"])
            assertEquals(JsonPrimitive(head), row["commit_sha"])
        }
    }

    @Test fun resolvedRefUsesObservedSourceWhileAnImmutableRefIsNotABranchLabel() {
        val resolved = json(
            """{"receipt_id":"resolve","trusted":true,"success":true,"tool":"github_context__api","branch":"main","source_head_sha":"$head","arguments":{"action":"resolve"},"result":{"data":{"ref":"feature/latest","commit_sha":"$head"}}}"""
        )
        val pinned = json(
            """{"receipt_id":"read","trusted":true,"success":true,"tool":"github_read__api","branch":"feature/latest","source_head_sha":"$head","arguments":{"action":"ranges"},"result":{"data":{"ref":"$head","commit_sha":"$head"}}}"""
        )
        val rows = GitHubTaskCoverage.rows(mapOf("resolve" to resolved, "read" to pinned))
        assertEquals(2, rows.size)
        rows.forEach { row -> assertEquals(JsonPrimitive("feature/latest"), row["branch"]) }
    }

    @Test fun workflowResourceBranchRetainsPriorityOverWorkspaceAndSourceLabels() {
        val receipt = json(
            """{"receipt_id":"job","trusted":true,"success":true,"tool":"github_ci","branch":"main","resource_branch":"feature/job","source_head_sha":"$head","arguments":{"action":"job","job_id":2},"result":{"head_branch":"feature/job","branch":"main","head_sha":"$head"}}"""
        )
        assertEquals(JsonPrimitive("feature/job"), GitHubTaskCoverage.rows(mapOf("job" to receipt)).single()["branch"])
    }
}
