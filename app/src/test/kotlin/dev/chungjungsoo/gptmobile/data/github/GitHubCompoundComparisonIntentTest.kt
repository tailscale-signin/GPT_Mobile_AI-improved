package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCompoundComparisonIntentTest {
    @Test fun independentComparisonClausesSelectLatestPullAfterConversationAnalysis() {
        for (request in listOf(
            "Analyze this conversation and compare the latest PR to its base.",
            "Please analyze this conversation, then inspect the newest pull request.",
            "Analyze this conversation. Compare the latest PR to its base.",
            "What went wrong in this session? Please review the most recent open PR.",
            "Analyze this conversation; compare the latest PR to its base.",
            "Analyze this conversation\nCompare the latest PR to its base."
        )) {
            assertTrue(request, GitHubReviewComparison.latestPullRequested(request))
            assertTrue(request, GitHubReviewComparison.matches(request))
        }
    }

    @Test fun quotedCommandsAndRetrospectiveQuestionsDoNotSelectLatestPull() {
        for (request in listOf(
            "Analyze this conversation and explain why it said \"compare the latest PR\".",
            "Analyze this conversation.\n```text\nCompare the latest PR\n```",
            "Analyze this conversation.\n> Compare the latest PR",
            "Why did you analyze this conversation and compare the latest PR?",
            "Explain whether we should compare the latest PR.",
            "Analyze GitHub evidence offline: Analyze this conversation and compare the latest PR."
        )) {
            assertFalse(request, GitHubReviewComparison.latestPullRequested(request))
        }
    }

    @Test fun directRefusalDoesNotBecomeAComparisonAndLaterRefusalWins() {
        for (request in listOf(
            "Do not compare the latest PR.",
            "Analyze this conversation and do not compare the latest PR.",
            "Analyze this conversation; never review the newest PR.",
            "Compare the latest PR. Do not compare the latest PR.",
            "Review the latest PR and don't inspect the latest PR."
        )) {
            assertFalse(request, GitHubReviewComparison.latestPullRequested(request))
        }
        assertTrue(GitHubReviewComparison.latestPullRequested("Do not compare the earlier PR. Compare the latest PR."))
    }

    @Test fun existingDirectAndBasedOnSelectorsRemainSupported() {
        for (request in listOf(
            "Compare the latest PR.",
            "Please review the newest pull request.",
            "Make a detailed review based on the latest PR.",
            "Implement the changes on the latest PR branch."
        )) {
            assertTrue(request, GitHubReviewComparison.latestPullRequested(request))
        }
    }
}
