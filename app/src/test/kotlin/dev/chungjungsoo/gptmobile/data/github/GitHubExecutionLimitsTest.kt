package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertEquals
import org.junit.Test

class GitHubExecutionLimitsTest {
    private val preset = GitHubWorkflowPreset.selected(GitHubWorkflowPreset.DEFAULT_ID)

    @Test fun displayedLimitsExplainTheEffectiveProfileAndDiagnosticCeilings() {
        val integration = GitHubWorkflowPreset.selected("test_integration")
        val profileLimited = GitHubExecutionLimits.callLimit(integration.prompt(), 100, integration)
        assertEquals(100, profileLimited.effective)
        assertEquals(256, profileLimited.workflow)
        assertEquals(listOf("profile/chat allowance"), profileLimited.sources)
        val ci = GitHubWorkflowPreset.selected("diagnose_ci")
        val diagnostic = GitHubExecutionLimits.callLimit(ci.prompt(), 100, ci)
        assertEquals(48, diagnostic.effective)
        assertEquals(48, diagnostic.workflow)
        assertEquals(listOf("workflow preset"), diagnostic.sources)
    }

    @Test fun routineStatusPreservesProfilePresetAndExplicitRequestCeilings() {
        val request = "Show me the status of the gptmobile repo"
        assertEquals(32, GitHubExecutionLimits.toolCalls(request, 100, preset))
        assertEquals(5, GitHubExecutionLimits.toolCalls(request, 5, preset))
        assertEquals(0, GitHubExecutionLimits.toolCalls(request, 0, preset))
        assertEquals(6, GitHubExecutionLimits.toolCalls("$request with at most 6 tool calls", 100, preset))
        val smallPreset = GitHubWorkflowPreset.selected("ci_health")
        assertEquals(12, GitHubExecutionLimits.toolCalls(request, 100, smallPreset))
        val policyLimited = GitHubExecutionLimits.callLimit(request, 100, preset)
        assertEquals(listOf("task scope policy"), policyLimited.sources)
    }

    @Test fun integrationCannotExceedItsPresetOrExplicitUserLimit() {
        assertEquals(256, GitHubExecutionLimits.toolCalls("Test all GitHub integration tools", 512, preset))
        assertEquals(12, GitHubExecutionLimits.toolCalls("Test all GitHub integration tools with at most 12 tool calls", 512, preset))
        assertEquals(5, GitHubExecutionLimits.toolCalls("Test all GitHub integration tools with at most 12 tool calls", 5, preset))
        assertEquals(0, GitHubExecutionLimits.toolCalls("Test all GitHub integration tools with at most 0 tool calls", 512, preset))
    }

    @Test fun configuredZeroAndIntegerBoundariesCannotExpandAdmission() {
        assertEquals(0, GitHubExecutionLimits.toolCalls("Implement an issue", 0, preset))
        assertEquals(0, GitHubExecutionLimits.toolCalls("Implement an issue", Int.MIN_VALUE, preset))
        assertEquals(512, GitHubExecutionLimits.toolCalls("Implement an issue with at most 9999999999 tool calls", Int.MAX_VALUE - 1, preset))
        assertEquals(Int.MAX_VALUE, GitHubExecutionLimits.toolCalls("Implement an issue with at most 9999999999 tool calls", Int.MAX_VALUE, preset))
        assertEquals(7, GitHubExecutionLimits.toolCalls("Implement an issue. Maximum: 7 tool calls", 100, preset))
    }

    @Test fun aSelectedPresetUsesTheSameLimitBeforeBindingAndBeforeInference() {
        val task = GitHubWorkflowPreset.selected("diagnose_ci").prompt()
        val beforeBinding = GitHubExecutionLimits.toolCalls(task, 512, preset)
        assertEquals(48, beforeBinding)
        assertEquals(beforeBinding, GitHubExecutionLimits.toolCalls(task, beforeBinding, preset))
    }

    @Test fun unlimitedProfileIgnoresWorkflowDefaultsAndRetainsExplicitLimits() {
        val integration = GitHubWorkflowPreset.selected("test_integration")
        val oldPrompt = integration.prompt().replace(
            "Budget: ${integration.minutes} minutes.",
            "Budget: at most ${integration.toolCalls} tool calls and ${integration.minutes} minutes."
        )
        assertEquals(Int.MAX_VALUE, GitHubExecutionLimits.toolCalls(integration.prompt(), Int.MAX_VALUE, integration))
        assertEquals(Int.MAX_VALUE, GitHubExecutionLimits.toolCalls(oldPrompt, Int.MAX_VALUE, integration))
        assertEquals(19, GitHubExecutionLimits.toolCalls("$oldPrompt\nAt most 19 tool calls.", Int.MAX_VALUE, integration))
        assertEquals(7, GitHubExecutionLimits.toolCalls("Inspect status", 7, integration))
        assertEquals(0, GitHubExecutionLimits.toolCalls("Inspect status with at most 0 tool calls", Int.MAX_VALUE, integration))
    }
}
