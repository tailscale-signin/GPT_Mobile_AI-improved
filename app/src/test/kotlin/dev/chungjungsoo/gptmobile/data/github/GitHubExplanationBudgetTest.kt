package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubExplanationBudgetTest {
    @Test fun requiredStageHasItsOwnCeilingAndOptionalStageRemainsShort() {
        assertEquals(60_000L, GitHubExplanationBudget.resolve(true, 1024, 300_000).timeoutMillis)
        assertEquals(20_000L, GitHubExplanationBudget.resolve(false, 1024, 300_000).timeoutMillis)
        assertEquals(768, GitHubExplanationBudget.resolve(true, 1024, 300_000).outputTokens)
        assertEquals(384, GitHubExplanationBudget.resolve(true, 384, 300_000).outputTokens)
    }

    @Test fun shorterOriginalAndWorkerDeadlinesWinWithoutRenewal() {
        val original = GitHubExplanationBudget.resolve(true, 512, 14_000)
        assertTrue(original.admitted)
        assertEquals(14_000L, original.timeoutMillis)
        val afterPreparation = GitHubExplanationBudget.resolve(true, 512, 9_000, 7_000)
        assertEquals(7_000L, afterPreparation.timeoutMillis)
        assertEquals(JsonPrimitive(false), afterPreparation.json()["renews_task_deadline"])
        assertFalse(GitHubExplanationBudget.resolve(true, 512, 4_999).admitted)
        assertFalse(GitHubExplanationBudget.resolve(true, 255, 60_000).admitted)
        assertEquals(0L, GitHubExplanationBudget.resolve(true, 512, -1).timeoutMillis)
    }
}
