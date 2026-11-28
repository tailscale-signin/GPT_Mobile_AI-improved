package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubChecklistScopeTest {
    @Test fun newComprehensiveIntegrationTasksFollowRemoteContinuations() {
        for (request in listOf("Test all Github integration", "Test all intergration with Github", "Test all tools", "Run full tests of GitHub integration", "Test GitHub integration ${GitHubChecklistScope.PRESET_SCOPE}")) {
            assertTrue(request, GitHubChecklistScope.exhaustive(request))
        }
    }

    @Test fun historicalAndExplicitSamplesRetainTheirAcceptedScope() {
        assertFalse(GitHubChecklistScope.exhaustive("Test all tools [github-integration-scope:v2 catalog=full pagination=sample]"))
        assertFalse(GitHubChecklistScope.exhaustive("Test all GitHub tools with sampled pagination"))
        assertFalse(GitHubChecklistScope.exhaustive("Smoke test all GitHub tools"))
        assertFalse(GitHubChecklistScope.exhaustive("Test a GitHub integration"))
        assertTrue(GitHubChecklistScope.exhaustive("Test all tools [github-integration-scope:v2 catalog=full pagination=sample]; finish pending pagination"))
    }
}
