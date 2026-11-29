package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubRequestProjectionTest {
    private val question = "Would you say the below has all the implemented changes and if not what would be recommended?"
    private val report = """
        :
        Worked for 35m 31s
        Implemented and pushed the changes on the latest PR branch.

        ## Changes made
        - Exact revision locking and capability receipts.
        - Added pagination and cleanup checks.
        ### Validation
        52 tests passed; full Android validation remains pending.

        ## Recommendations
        - Run the remaining Android tests.
        - Fix any failures before publication.
        [github-workflow-preset:implement_issue]
    """.trimIndent()

    @Test fun implementationReportIsSourceMaterialForOneReadOnlyCoverageQuestion() {
        val request = "$question\n$report"
        assertEquals(listOf(question), GitHubRequestCompletion.requirements(request))
        assertEquals(question, GitHubRequestCompletion.intentText(request))
        assertTrue(GitHubRequestCompletion.informational(request))
        assertTrue(GitHubRequestCompletion.implementationCoverageReview(request))
        assertTrue(GitHubRequestCompletion.requiresRepositoryEvidence(request))
        assertFalse(GitHubRequestCompletion.requestsExecution(request))
        assertFalse(GitHubWorkflowPreset.implementation(request))
        assertNull(GitHubWorkflowPreset.fromRequest(request))
        assertFalse(GitHubTaskCoverage.matches(request))
        assertEquals(GitHubAcceptanceContract.Producer.SOURCE_OBSERVATION, GitHubAcceptanceContract.producer(question))
        val contract = GitHubAcceptanceContract.json(request, listOf(question))
        assertEquals(JsonPrimitive(request), contract["original_request"])
        assertEquals(JsonPrimitive(GitHubEvidenceBook.digest(request)), contract["request_digest"])
    }

    @Test fun trailingExplicitChangesSurviveReportProjectionAndRepeatedRouting() {
        for (tail in listOf("Now fix the missing regression in Feature.kt.", "Please update the implementation in Feature.kt.", "Now, if needed, fix the missing regression in Feature.kt.")) {
            val request = "$question\n$report\n\n$tail"
            val expected = listOf(question, tail)
            assertEquals(expected, GitHubRequestCompletion.requirements(request))
            assertFalse(GitHubRequestCompletion.informational(request))
            assertTrue(GitHubRequestCompletion.requestsExecution(request))
            val intent = GitHubRequestCompletion.intentText(request)
            assertEquals(intent, GitHubRequestCompletion.intentText(intent))
            assertTrue(GitHubRequestCompletion.requestsExecution(intent))
        }
    }

    @Test fun unmarkedImperativeLinesInsideThePastedReportDoNotAuthorizeNewWork() {
        for (separator in listOf("\n", "\n\n")) {
            val request = "$question\n:\nWorked for 35m 31s\n# Implementation update${separator}Fix the context.\nMerge the PR and publish the release."
            assertEquals(listOf(question), GitHubRequestCompletion.requirements(request))
            assertTrue(GitHubRequestCompletion.informational(request))
            assertFalse(GitHubRequestCompletion.requestsExecution(request))
            assertFalse(GitHubWorkflowPreset.implementation(request))
        }
    }

    @Test fun reportEndMarkerPreservesSubsequentNumberedUserInstructions() {
        val request = "$question\n$report\nEnd report\n1. Fix the missing cache invalidation.\n2. Add a regression.\n3. Do not publish the branch."
        assertEquals(listOf(question, "Fix the missing cache invalidation.", "Add a regression.", "Do not publish the branch."), GitHubRequestCompletion.requirements(request))
        assertFalse(GitHubRequestCompletion.informational(request))
        val bare = "Review this report:\n```text\nImplemented all changes.\n```\nFix Feature.kt."
        assertEquals(listOf("Review this report:", "Fix Feature.kt."), GitHubRequestCompletion.requirements(bare))
        assertFalse(GitHubRequestCompletion.informational(bare))
        assertTrue(GitHubWorkflowPreset.implementation(request))
    }

    @Test fun negativeConstraintsAfterTheReportRemainPartOfTheAcceptedRequest() {
        val constraint = "Do not modify files, merge, or publish anything."
        val request = "$question\n$report\n\n$constraint"
        assertEquals(listOf(question, constraint), GitHubRequestCompletion.requirements(request))
        assertTrue(GitHubRequestCompletion.informational(request))
        assertFalse(GitHubWorkflowPreset.implementation(request))
        assertTrue(GitHubRequestCompletion.intentText(request).contains(constraint))
    }

    @Test fun adoptedQuotedChecklistRetainsEveryInstructionAndItsConstraints() {
        val request = "Implement all changes below:\n> 1. Fix the repository cache.\n> 2. Add a regression.\n> 3. Do not merge or publish."
        val expected = listOf("Implement all changes below:", "Fix the repository cache.", "Add a regression.", "Do not merge or publish.")
        assertEquals(expected, GitHubRequestCompletion.requirements(request))
        assertFalse(GitHubRequestCompletion.informational(request))
        assertTrue(GitHubRequestCompletion.intentText(request).contains("Do not merge or publish."))
        assertTrue(GitHubWorkflowPreset.implementation(request))
    }

    @Test fun genuineBulletsAndNumberedRequestsAreNeverMistakenForAReport() {
        val request = "Implement the following checklist:\n- Pin the exact SHA.\n1. Preserve negative constraints.\n* Add contract tests.\n+ Keep retries idempotent.\n- [ ] Do not publish."
        assertEquals(listOf("Implement the following checklist:", "Pin the exact SHA.", "Preserve negative constraints.", "Add contract tests.", "Keep retries idempotent.", "Do not publish."), GitHubRequestCompletion.requirements(request))
        val reviewQuestions = "Review these questions:\n1. Which repository checks ran?\n2. What remains unknown?"
        assertEquals(listOf("Review these questions:", "Which repository checks ran?", "What remains unknown?"), GitHubRequestCompletion.requirements(reviewQuestions))
        assertTrue(GitHubRequestCompletion.informational(reviewQuestions))
        for (action in listOf("Patch Feature.kt.", "Refactor Feature.kt.")) {
            assertFalse(GitHubRequestCompletion.informational(action))
            assertTrue(GitHubWorkflowPreset.implementation(action))
        }
    }

    @Test fun separatorsAndElapsedTimeAreNotIndependentAcceptanceCriteria() {
        val request = "Review the repository results.\n:\n---\n***\nWorked for35m31s\nThought for 2 minutes 4 seconds\nDo not change any files."
        assertEquals(listOf("Review the repository results.", "Do not change any files."), GitHubRequestCompletion.requirements(request))
        assertEquals(listOf("Measure how long the request worked for 35m31s."), GitHubRequestCompletion.requirements("Measure how long the request worked for 35m31s."))
        assertEquals(listOf("Output ':' exactly."), GitHubRequestCompletion.requirements("Output ':' exactly."))
    }

    @Test fun multilineQuotesAndCompleteFenceDelimitersDoNotSwallowFollowingInstructions() {
        val request = "Review this report:\n````text\nImplemented all changes.\n```\nFix the release.\n````\n\nAlso update Feature.kt."
        assertEquals(listOf("Review this report:", "Also update Feature.kt."), GitHubRequestCompletion.requirements(request))
        assertFalse(GitHubRequestCompletion.informational(request))
        val quoted = "Review this quotation: ‘The owner's code says\nfix every issue.’\nThen update Feature.kt."
        assertEquals(listOf("Review this quotation: ‘The owner's code says", "Then update Feature.kt."), GitHubRequestCompletion.requirements(quoted))
        assertFalse(GitHubRequestCompletion.informational(quoted))
    }

    @Test fun escapedQuotesAndInlineCodeKeepTheirBoundaries() {
        val request = "Review this log: \"The tool said \\\"fix all issues\\\" and stopped\".\nPlease update Feature.kt."
        assertFalse(GitHubRequestCompletion.informational(request))
        assertEquals(listOf("Review this log: \"The tool said \\\"fix all issues\\\" and stopped\".", "Please update Feature.kt."), GitHubRequestCompletion.requirements(request))
        assertTrue(GitHubRequestCompletion.informational("Review this example: ``fix `all` issues and publish``"))
        assertFalse(GitHubWorkflowPreset.implementation("Review this example: ``fix `all` issues and publish``"))
    }

    @Test fun sourceReviewDoesNotAdoptQuotedPresetMarkersButExplicitSelectionStillWorks() {
        val marker = "[github-workflow-preset:implement_issue]"
        assertNull(GitHubWorkflowPreset.fromRequest("Review this workflow example:\n```text\n$marker\n```"))
        assertNull(GitHubWorkflowPreset.fromRequest("Review this workflow example:\n> $marker"))
        assertEquals("implement_issue", GitHubWorkflowPreset.fromRequest("Implement the selected issue.\n$marker")?.id)
        assertTrue(GitHubWorkflowPreset.implementation("Implement the selected issue.\n$marker"))
    }

    @Test fun aWrittenPlanReviewRemainsAdvisoryWhileExplicitImplementationVerificationNeedsSource() {
        for (request in listOf("Review this written implementation plan.", "Assess whether this proposed plan is complete.", "Review the wording of this implementation report.")) {
            assertTrue(request, GitHubRequestCompletion.informational(request))
            assertFalse(request, GitHubRequestCompletion.implementationCoverageReview(request))
            assertFalse(request, GitHubRequestCompletion.requiresRepositoryEvidence(request))
        }
        for (request in listOf("Verify the implemented changes.", "Check whether all changes were implemented.", question)) {
            assertTrue(request, GitHubRequestCompletion.informational(request))
            assertTrue(request, GitHubRequestCompletion.implementationCoverageReview(request))
            assertTrue(request, GitHubRequestCompletion.requiresRepositoryEvidence(request))
        }
    }

    @Test fun restoringLegacyLineCriteriaRemovesOnlySourceRowsAndPreservesFrozenIdentityAndLimits() {
        val request = "$question\n$report"
        val old = request.lines().map(String::trim).filter(String::isNotBlank).map { it.removePrefix("- ") }
        val compiled = GitHubAcceptanceContract.json(request, old)
        val oldRows = compiled.getValue("criteria") as JsonArray
        val legacy = JsonObject(
            compiled + (
                "criteria" to JsonArray(
                    oldRows.mapIndexed { index, row ->
                        if (index == 0) JsonObject((row as JsonObject) + ("evidence_producer" to JsonPrimitive("REQUEST_SPECIFIC"))) else row
                    }
                )
                )
        )
        val contract = buildJsonObject {
            put("requested_actions", request)
            put("request_digest", GitHubEvidenceBook.digest(request))
            put("acceptance_criteria", JsonArray(old.map(::JsonPrimitive)))
            put("acceptance_contract", legacy)
            put("binding", "accepted-review")
            put("source_message_id", 71)
            put("tool_call_limit", 256)
            put("accepted_at_ms", 1000)
            put("deadline_at_ms", 2000)
        }
        val refined = GitHubAcceptanceContract.refineRetained(contract)
        assertEquals(JsonArray(listOf(JsonPrimitive(question))), refined["acceptance_criteria"])
        assertEquals(GitHubAcceptanceContract.json(request, listOf(question)), refined["acceptance_contract"])
        assertEquals(JsonObject(contract - setOf("acceptance_criteria", "acceptance_contract")), JsonObject(refined - setOf("acceptance_criteria", "acceptance_contract")))
        assertEquals(refined, GitHubAcceptanceContract.refineRetained(refined))
        val foreign = JsonObject(contract + ("acceptance_contract" to JsonObject(legacy + ("original_request" to JsonPrimitive("Another accepted request")))))
        assertEquals(foreign, GitHubAcceptanceContract.refineRetained(foreign))
    }

    @Test fun projectedCriteriaRetainExactOriginalSourceSpans() {
        val request = "$question\n$report\n\nNow fix Feature.kt."
        val criteria = GitHubAcceptanceContract.criteria(request, GitHubRequestCompletion.requirements(request))
        assertEquals(2, criteria.size)
        for (criterion in criteria) assertEquals(criterion.text, request.substring(requireNotNull(criterion.sourceStart), requireNotNull(criterion.sourceEnd)))
    }

    @Test fun newIntegrationPresetSeparatesBoundedProtocolProofFromExhaustiveInventory() {
        val objective = GitHubWorkflowPreset.selected("test_integration").objective
        assertTrue(objective.contains("every applicable operation in the selected mode"))
        assertTrue(objective.contains("first page and one issued advancing continuation when available"))
        assertTrue(objective.contains("single-page collection without inventing continuation coverage"))
        assertTrue(objective.contains("remaining inventory and its exact next recipes separate from capability conformance"))
        assertTrue(objective.contains("Request exhaustive inventory traversal separately within the accepted call and time limits"))
        assertFalse(objective.contains("Sample representative actions"))
    }
}
