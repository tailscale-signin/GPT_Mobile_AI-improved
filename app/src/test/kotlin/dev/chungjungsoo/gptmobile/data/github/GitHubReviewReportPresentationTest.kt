package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReviewReportPresentationTest {
    private val reportReview = """
        Would you say the below has all the implemented changes and if not what would be recommended?
        :
        Worked for 35m 31s
        # Implementation update
        ## Workflow definitions
        - Fix source provenance and run all tests.
        - Publish the release after checks pass.
    """.trimIndent()

    @Test fun suppliedImplementationReportKeepsTheReviewHeading() {
        assertEquals("Repository review", GitHubAnswerPresentation.title(reportReview))
        assertFalse(GitHubAnswerPresentation.title(reportReview).contains("Implementation update"))
    }

    @Test fun explicitAdoptionKeepsTheImplementationHeading() {
        val adopted = reportReview.replaceFirst(
            "Would you say the below has all the implemented changes and if not what would be recommended?",
            "Implement all changes below on the selected repository branch."
        )
        assertEquals("Implementation update", GitHubAnswerPresentation.title(adopted))
    }

    @Test fun workflowDefinitionDetailSelectionUsesTheRequestRatherThanPastedKeywords() {
        assertFalse(GitHubAnswerPresentation.workflowDefinitionDetailsRequested(reportReview))
        assertTrue(GitHubAnswerPresentation.workflowDefinitionDetailsRequested("Which workflow definitions are active?"))
        assertTrue(GitHubAnswerPresentation.workflowDefinitionDetailsRequested("List workflows"))
    }

    private fun incomplete(taskKind: String): JsonObject = buildJsonObject {
        val row = buildJsonObject {
            put("requirement", "Assess the implemented changes and explain remaining gaps")
            put("status", "UNVERIFIED")
            put("acceptance_state", "NOT_TESTED")
            put("acceptance", "Link the assessment to source and test evidence at the observed revision")
        }
        put("task_kind", taskKind)
        put("completion_verified", false)
        put("requirements", JsonArray(listOf(row)))
        put("remaining_requirements", JsonArray(listOf(row)))
    }

    @Test fun informationalCoverageDescribesAnswerEvidenceWithoutChangingTheLedger() {
        val completion = incomplete("READ_ONLY")
        val original = completion.toString()
        val output = GitHubAnswerPresentation.remainingWork(completion)
        assertTrue(output.contains("## Answer coverage"))
        assertTrue(output.contains("0 of 1 requested answer items verified"))
        assertTrue(output.contains("still need supporting evidence"))
        assertFalse(output.contains("criteria verified"))
        assertEquals(original, completion.toString())
    }

    @Test fun implementationCoverageRetainsItsActualRequiredWork() {
        val output = GitHubAnswerPresentation.remainingWork(incomplete("GENERAL"))
        assertTrue(output.contains("## Remaining work"))
        assertTrue(output.contains("0 of 1 criteria verified"))
        assertFalse(output.contains("## Answer coverage"))
    }
}
