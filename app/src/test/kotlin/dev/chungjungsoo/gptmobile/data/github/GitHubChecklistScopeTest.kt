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

    @Test fun explicitPendingPaginationOptOutOverridesFullCatalogAndPresetScope() {
        for (prefix in listOf("Test all GitHub tools", "Test all tools", "Test GitHub integration ${GitHubChecklistScope.PRESET_SCOPE}")) {
            for (restriction in listOf(
                "do not complete pending pagination",
                "never resume unread pages",
                "don't finish remaining reads",
                "don’t finish remaining read pages",
                "do not finish all pending reads",
                "do not resume the remaining pages"
            )) {
                val request = "$prefix; $restriction"
                assertFalse(request, GitHubChecklistScope.exhaustive(request))
                assertFalse(request, GitHubChecklistScope.readOnly(request))
                assertTrue(request, GitHubChecklistScope.readOnly("$request; no writes"))
            }
        }
        assertFalse(GitHubChecklistScope.exhaustive("Test all tools and all branches; do not complete pending pagination"))
        assertFalse(GitHubChecklistScope.exhaustive("Test all tools; do not complete pending pagination; ${GitHubChecklistScope.PRESET_SCOPE}"))
    }

    @Test fun unrelatedNegationCannotCancelAnAffirmativePaginationRequest() {
        for (request in listOf(
            "Test all tools; do not delete branches; complete pending pagination",
            "Test all tools; never perform mutations. Resume unread pages",
            "Test all tools; don't publish. Finish remaining reads",
            "Test all tools; not read-only; complete remaining pagination",
            "Test all tools; we do not know which pages are missing; complete pending pagination",
            "Test all tools; do not complete setup. Resume unread pages",
            "Test all tools [github-integration-scope:v2 catalog=full pagination=sample]; do not write; finish pending pagination"
        )) {
            assertTrue(request, GitHubChecklistScope.exhaustive(request))
        }
    }
}
