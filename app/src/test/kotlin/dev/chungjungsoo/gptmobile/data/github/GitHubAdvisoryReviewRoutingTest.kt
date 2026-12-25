package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubAdvisoryReviewRoutingTest {
    @Test fun makingAnExhaustiveReviewDoesNotRequestRepositoryMutation() {
        for (request in listOf(
            "Make an exhaustive review",
            "Please make a detailed review.",
            "Could you make a thorough review of the repository?",
            "Analyze all issues in this current GitHub interaction compared to the latest PR branch. Make an exhaustive review."
        )) {
            assertFalse(request, GitHubRequestCompletion.requestsExecution(request))
        }
    }

    @Test fun theExactReviewNounPhraseStillSelectsTheLatestPrReadOnlyRoute() {
        for (request in listOf(
            "Examine all issues and bugs, offer solutions based on the latest pr branch. Design an improvement intelligence system and offer solutions to issues",
            "Make an exhaustive review of the latest PR branch.",
            "Please make an exhaustive review based on the latest PR branch.",
            "Analyze this current GitHub interaction compared to the latest PR branch. Make an exhaustive review."
        )) {
            assertTrue(request, GitHubReviewComparison.latestPullRequested(request))
            assertTrue(request, GitHubInteractionComparison.requiresWholePullInventory(request))
        }
    }

    @Test fun broadDefectInventoryRequiresAnExplicitLatestPrScope() {
        assertTrue(GitHubInteractionComparison.requiresWholePullInventory("Examine every bug based on the latest PR branch and offer solutions"))
        for (request in listOf(
            "Examine some bugs based on the latest PR branch",
            "Review the latest PR for issue #12",
            "Examine all bugs in the local logs",
            "Analyze all issues in this current GitHub interaction compared to the latest PR branch.",
            "Examine every bug in the attached logs compared to the latest PR branch.",
            "Explain this example: `Examine all bugs based on the latest PR branch`",
            "Do not examine all bugs based on the latest PR branch"
        )) {
            assertFalse(request, GitHubInteractionComparison.requiresWholePullInventory(request))
        }
    }

    @Test fun realChangesAndActionsFollowingAReviewRemainExecutionRequests() {
        for (request in listOf(
            "Make changes to the latest PR branch.",
            "Make a review commit.",
            "Make a review branch.",
            "Make an exhaustive review of the latest PR branch and fix the defect.",
            "Make a detailed review, then apply the fix.",
            "Make an exhaustive review. Merge the latest PR.",
            "Make an exhaustive review; publish the release."
        )) {
            assertTrue(request, GitHubRequestCompletion.requestsExecution(request))
            assertEquals(request, request in setOf("Make changes to the latest PR branch.", "Make an exhaustive review of the latest PR branch and fix the defect."), GitHubReviewComparison.latestPullRequested(request))
        }
    }
}
