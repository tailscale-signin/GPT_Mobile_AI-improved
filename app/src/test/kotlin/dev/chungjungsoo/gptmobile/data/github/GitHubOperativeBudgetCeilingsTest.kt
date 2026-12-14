package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubOperativeBudgetCeilingsTest {
    @Test fun profileFiftyRemainsTheBindingCapForA256CallIntegration() {
        val ceilings = GitHubIntegrationBudgetView.executionCeilings(50, 512, 50, 256, 256, 256)
        assertEquals(mapOf("PROFILE" to 50, "CHAT" to 512, "WORKFLOW" to 256, "REQUEST" to 256), ceilings)
        assertEquals(setOf("PROFILE"), ceilings.filterValues { it == 50 }.keys)
    }

    @Test fun informationalScopeReplacesTheTwelveCallWorkflowDefault() {
        // This is the existing informational policy selected by callLimit(),
        // not a grant to alter the admitted request or its profile ceiling.
        val ceilings = GitHubIntegrationBudgetView.executionCeilings(100, null, 100, 12, 64, null)
        assertEquals(mapOf("PROFILE" to 100, "SCOPE" to 64), ceilings)
        assertFalse("WORKFLOW" in ceilings)
        assertEquals(setOf("SCOPE"), ceilings.filterValues { it == 64 }.keys)
    }

    @Test fun aTighterConfiguredOrCombinedCapRemainsVisible() {
        val ceilings = GitHubIntegrationBudgetView.executionCeilings(50, 512, 7, 256, 256, 256)
        assertEquals(7, ceilings["CONFIGURED"])
        assertEquals(setOf("CONFIGURED"), ceilings.filterValues { it == 7 }.keys)
        assertFalse("COMBINED" in ceilings)
    }

    @Test fun missingSourcesAreNotInventedAndUnknownScopeDoesNotClaimTheWorkflowIsOperative() {
        assertTrue(GitHubIntegrationBudgetView.executionCeilings(null, null, null, null, null, null).isEmpty())
        assertTrue(GitHubIntegrationBudgetView.executionCeilings(-1, -1, -1, -1, -1, -1).isEmpty())
        assertEquals(mapOf("CONFIGURED" to 25), GitHubIntegrationBudgetView.executionCeilings(null, null, 25, 256, null, null))
        assertEquals(mapOf("SCOPE" to 64), GitHubIntegrationBudgetView.executionCeilings(null, null, null, null, 64, null))
        assertEquals(mapOf("CHAT" to 30), GitHubIntegrationBudgetView.executionCeilings(null, 30, 30, null, null, null))
    }

    @Test fun explicitZeroCeilingsStayAuthoritative() {
        val ceilings = GitHubIntegrationBudgetView.executionCeilings(50, 512, 0, 256, 0, 0)
        assertEquals(setOf("CONFIGURED", "SCOPE", "REQUEST"), ceilings.filterValues { it == 0 }.keys)
        assertEquals(0, ceilings.values.minOrNull())
        assertEquals(mapOf("PROFILE" to 0, "WORKFLOW" to 0), GitHubIntegrationBudgetView.executionCeilings(0, null, 0, 0, 0, null))
    }
}
