package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReportingProfileTest {
    @Test fun reportingRequiresTheExactActiveWorkspaceGrantAndRole() {
        fun granted(role: String, key: String? = "scope", consent: String? = "scope", dispatch: Boolean = true, remote: Boolean = true, batch: Boolean = false, model: String = "openai/gpt-5.6-luna") =
            GitHubReportingProfile.granted(role, key, consent, dispatch, remote, batch, model)
        val role = GitHubReportingProfile.CLAIMS
        assertTrue(granted(role))
        assertTrue(granted(GitHubReportingProfile.SUMMARY))
        assertFalse(granted("primary"))
        assertFalse(granted("delegate"))
        assertFalse(granted("github-task-resume"))
        assertFalse(granted(role, "another-workspace"))
        assertFalse(granted(role, null, null))
        assertFalse(granted(role, remote = false))
        assertFalse(granted(role, dispatch = false))
        assertFalse(granted(role, batch = true))
        assertFalse(granted(role, model = "openrouter/auto"))
    }

    @Test fun suggestedEngineeringProfilesMatchExactModelIds() {
        assertTrue(GitHubReportingProfile.engineeringCandidate("gpt-5.6"))
        assertTrue(GitHubReportingProfile.engineeringCandidate("anthropic/claude-sonnet-5"))
        assertFalse(GitHubReportingProfile.engineeringCandidate("openai/gpt-5.6-luna"))
        assertFalse(GitHubReportingProfile.engineeringCandidate("unrelated/gpt-5.6"))
    }
}
