package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedPresentationTest {
    private fun profile(uid: String, status: CombinedResponseStatus) =
        CombinedResponseProfile(uid, uid, 0, null, status)

    private val synthesis = MessageV2(content = "Combined reply", platformType = "writer", currentRunId = "combined-synthesis:1")
    private val run = AgentRun("combined-synthesis:1", 1, 1, 2, "writer", "provider", "model")

    @Test
    fun completedRepliesAppearIndependentlyAndRetryRemovesTheTab() {
        val first = profile("a", CombinedResponseStatus.GENERATING)
        val second = profile("b", CombinedResponseStatus.COMPLETED)
        val failed = profile("c", CombinedResponseStatus.FAILED)
        val paused = profile("d", CombinedResponseStatus.PAUSED)
        assertEquals(listOf(second), combinedVisibleTabs(listOf(first, failed, second, paused), false))
        assertTrue(combinedVisibleTabs(listOf(first, second.copy(status = first.status)), false).isEmpty())
        val done = first.copy(status = CombinedResponseStatus.COMPLETED)
        assertEquals(listOf(done, second, failed), combinedVisibleTabs(listOf(done, failed, second, paused), true))
    }

    @Test
    fun failureInspectionWaitsForSynthesisAndEveryActiveProfile() {
        val completed = profile("a", CombinedResponseStatus.COMPLETED)
        val generating = profile("b", CombinedResponseStatus.GENERATING)
        val failed = profile("b", CombinedResponseStatus.FAILED)
        val finished = mapOf(run.runId to run.copy(status = AgentRunStatus.COMPLETED))
        assertFalse(combinedProfileTabsReady(null, listOf(completed, failed), emptyMap()))
        assertFalse(combinedProfileTabsReady(synthesis, listOf(completed, failed), emptyMap()))
        assertFalse(combinedProfileTabsReady(synthesis, listOf(completed, failed), mapOf(run.runId to run)))
        assertFalse(combinedProfileTabsReady(synthesis, listOf(completed, generating), finished))
        assertTrue(combinedProfileTabsReady(synthesis, listOf(completed, failed), finished))
    }

    @Test
    fun pausedSynthesisAndAllFailedTurnsAreDistinguished() {
        val failed = profile("a", CombinedResponseStatus.FAILED)
        val paused = profile("b", CombinedResponseStatus.PAUSED)
        assertFalse(combinedProfileTabsReady(null, listOf(failed, paused), emptyMap()))
        assertFalse(combinedProfileTabsReady(synthesis, listOf(failed), mapOf(run.runId to run.copy(status = AgentRunStatus.WAITING_FOR_APPROVAL))))
        assertTrue(combinedProfileTabsReady(null, listOf(failed), emptyMap()))
        assertTrue(combinedProfileTabsReady(synthesis, listOf(failed), mapOf(run.runId to run.copy(status = AgentRunStatus.FAILED))))
        assertFalse(combinedProfileTabsReady(null, emptyList(), emptyMap()))
    }

    @Test
    fun failedProfilesMoveToTheEndWithoutReorderingOtherProfiles() {
        assertEquals(
            listOf("b", "d", "a", "c"),
            combinedProfileTabOrder(listOf("a", "b", "c", "d"), setOf("a", "c"))
        )
    }

    @Test
    fun previewUsesVisibleFindingsAndUpdatesDuringStreaming() {
        val text = "**First finding.** Second finding. Third finding."
        assertEquals("First finding. Second finding.", combinedPreviewExcerpt(text))
        assertEquals("Second finding. Third finding.", combinedPreviewExcerpt(text, streaming = true))
        assertEquals("Read the report.", combinedPreviewExcerpt("Read the [report](https://example.com)."))
        assertEquals("", combinedPreviewExcerpt("```kotlin\nsecret code\n```"))
        assertTrue(combinedPreviewExcerpt("x".repeat(500)).length <= 240)
    }

    @Test
    fun previewKeepsDistinctVisibleFindingsAndSkipsCode() {
        val findings = combinedPreviewFindings(
            listOf(
                "a" to "The first source reports a major change.",
                "b" to "The first source reports a major change. A later study found a different result.",
                "c" to "```kotlin\nprivate code\n```"
            )
        )
        assertEquals(listOf("a", "b"), findings.map { it.profileUid })
        assertEquals("A later study found a different result.", findings[1].text)
    }

    @Test
    fun failureHelpExplainsCommonProblems() {
        assertTrue(combinedFailureHelp("ENDPOINT_RETIRED", null).contains("another model"))
        assertTrue(combinedFailureHelp(null, "request timed out").contains("too long"))
        assertTrue(combinedFailureHelp("PRIVACY_CONFIGURATION", null).contains("privacy"))
        assertFalse(combinedFailureHelp(null, "internal secret").contains("secret"))
    }
}
