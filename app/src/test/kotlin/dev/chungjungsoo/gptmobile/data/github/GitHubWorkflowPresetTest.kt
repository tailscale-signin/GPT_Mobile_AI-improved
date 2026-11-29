package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubWorkflowPresetTest {
    @Test fun unknownSavedChoiceFallsBackToHeavyWork() {
        assertEquals("heavy_work", GitHubWorkflowPreset.selected("removed-choice").id)
        assertEquals(512, GitHubWorkflowPreset.selected("heavy_work").toolCalls)
        assertEquals(1440, GitHubWorkflowPreset.selected("heavy_work").minutes)
    }

    @Test fun explicitTaskPresetRetainsItsBoundedBudget() {
        assertEquals(256, GitHubWorkflowPreset.fromRequest("[github-workflow-preset:test_integration]")?.toolCalls)
        assertEquals(48, GitHubWorkflowPreset.selected("diagnose_ci").toolCalls)
    }

    @Test fun integrationPresetTraversesRequestedPagesWithinItsExistingBudget() {
        val selected = GitHubWorkflowPreset.selected("test_integration")
        val prompt = selected.prompt()
        assertEquals(256, selected.toolCalls)
        assertEquals(60, selected.minutes)
        assertTrue(prompt.contains(GitHubChecklistScope.BOUNDED_SCOPE))
        assertFalse(prompt.contains(GitHubChecklistScope.PRESET_SCOPE))
        assertTrue(GitHubChecklistScope.boundedConformance(prompt))
        assertTrue(prompt.contains("First preflight"))
        assertTrue(prompt.contains("Never invent saved-view cursors"))
        assertTrue(prompt.contains("FIXTURE_BLOCKED"))
        assertTrue(prompt.contains("pending remote continuations"))
        assertFalse(GitHubChecklistScope.exhaustive(prompt))
        assertEquals(GitHubChecklistScope.BOUNDED_CONFORMANCE, GitHubChecklistScope.newlyAcceptedPagination(prompt))
        val mode = requireNotNull(GitHubIntegrationTestMode.newlyAccepted(prompt))
        assertEquals(GitHubIntegrationTestMode.READ_ONLY, mode)
        val accepted = "$prompt\n\n${mode.marker}"
        assertTrue(GitHubChecklistScope.readOnly(accepted))
        assertFalse(GitHubChecklistScope.supportedFixturePlan(accepted))
        assertTrue(GitHubChecklistScope.supportedFixturePlan("$prompt\n\n${GitHubIntegrationTestMode.FIXTURE.marker}"))
        val complete = "$prompt\n\n[github-integration-pagination:${GitHubChecklistScope.COMPLETE_INVENTORY}]"
        assertTrue(GitHubChecklistScope.exhaustive(complete))
        assertFalse(GitHubChecklistScope.boundedConformance(complete))
        assertEquals(GitHubChecklistScope.COMPLETE_INVENTORY, GitHubChecklistScope.newlyAcceptedPagination(complete))
        val retainedComplete = prompt.replace(GitHubChecklistScope.BOUNDED_SCOPE, GitHubChecklistScope.PRESET_SCOPE)
        assertTrue(GitHubChecklistScope.exhaustive(retainedComplete))
        assertFalse(GitHubChecklistScope.supportedFixturePlan(retainedComplete))
        val retainedSample = prompt.replace(GitHubChecklistScope.BOUNDED_SCOPE, "[github-integration-scope:v2 catalog=full pagination=sample]")
        assertTrue(GitHubChecklistScope.supportedFixturePlan(retainedSample))
        assertFalse(GitHubChecklistScope.exhaustive(retainedSample))
        assertFalse(GitHubChecklistScope.readOnly(prompt))
        assertFalse(GitHubChecklistScope.exhaustive(GitHubWorkflowPreset.selected("review_branch").prompt()))
    }
}
