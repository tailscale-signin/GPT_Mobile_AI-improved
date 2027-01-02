package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSessionAuditStagesTest {
    @Test fun historicalToolHandoffsDoNotImplyLengthExhaustion() {
        val rows = listOf(
            GitHubSessionInvocationCount("github-output-continuation", 53, 0, null, toolBoundaries = 53),
            GitHubSessionInvocationCount("github-execution-continuation", 6, 0, null, toolBoundaries = 5),
            GitHubSessionInvocationCount("github-evidence-resume", 2, 0, null, toolBoundaries = 2)
        )
        val report = GitHubSessionAudit.render(emptyList(), emptyList(), null, suggestChanges = true, invocationCounts = rows)
        assertTrue(report.contains("60 calls ended by requesting tools"))
        assertTrue(report.contains("53 tool requests and 0 output limits"))
        assertFalse(report.contains("calls reached an output limit"))
    }

    @Test fun stageRecommendationsPreserveUnknownUsageAndAvoidClaimingDuplicates() {
        val stages = listOf(
            GitHubSessionInvocationCount("github-claim-extraction", 7, 3, 1200),
            GitHubSessionInvocationCount("github-output-continuation", 22, 0, null),
            GitHubSessionInvocationCount("unrecognized-private-kind", 100, 100, 9000)
        )
        val report = GitHubSessionAudit.render(emptyList(), emptyList(), null, suggestChanges = true, invocationCounts = stages)
        assertTrue(report.contains("7 calls · 1200 measured tokens across 3 calls"))
        assertTrue(report.contains("22 calls · measured usage unavailable"))
        assertTrue(report.contains("Check their batch identities"))
        assertTrue(report.contains("Missing rows do not establish zero usage"))
        assertFalse(report.contains("unrecognized-private-kind"))
        assertFalse(report.contains("duplicate calls"))
    }
}
