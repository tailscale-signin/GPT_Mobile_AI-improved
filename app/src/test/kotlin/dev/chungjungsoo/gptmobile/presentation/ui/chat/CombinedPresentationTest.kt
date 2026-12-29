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
    fun finishedRepliesOpenWithTheirOwnFirstSentences() {
        fun opening(reply: String) = combinedReplySummary("combined:a", reply, privateChat = false)?.text
        assertEquals("First finding. Second finding. Third finding.", opening("**First finding.** Second finding. Third finding. Fourth finding."))
        assertEquals("Read the report. It covers both cases.", opening("Read the [report](https://example.com). It covers both cases."))
        assertEquals(null, opening("Only one sentence."))
        assertEquals(null, opening("```kotlin\nsecret code\n```"))
        assertTrue(requireNotNull(opening("The measured value stays within the limit. ".repeat(80))).length <= 420)
        val quoted = "The request used Bearer example-token-value. The server accepted it."
        assertEquals(quoted, opening(quoted))
        assertFalse(combinedReplySummary("combined:a", quoted, privateChat = true)?.text.orEmpty().contains("example-token-value"))
    }

    @Test
    fun completedWorkerSummariesRespectProfileSpecificProtectedValues() {
        val reply = "The booking belongs to Morgan. It was confirmed yesterday."
        fun summary(privateChat: Boolean, protectedName: String) = combinedPreviewGroup(
            "combined:a",
            "Profile A",
            CombinedResponseStatus.COMPLETED,
            dev.chungjungsoo.gptmobile.data.preview.PreviewTaskFeed.EMPTY,
            reply,
            privateChat,
            privateValues = listOf(protectedName)
        ).summary
        for (privateChat in listOf(false, true)) {
            assertEquals(null, summary(privateChat, "morgan"))
            assertEquals(reply, summary(privateChat, "Avery")?.text)
        }
    }

    @Test
    fun everyProfileKeepsOneRowWithItsOwnNewestStep() {
        val events = listOf(
            dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.event(1, "web_search"),
            dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.event(2, "read_url", status = "RUNNING")
        )
        val feed = dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.project(dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.input(events, active = true))
        val working = combinedPreviewGroup("combined:a", "Profile A", CombinedResponseStatus.GENERATING, feed, "", privateChat = false)
        assertEquals("Profile A · Reading a web page", working.headline)
        assertEquals(2, working.activities.size)
        assertTrue(working.live)
        val failed = combinedPreviewGroup("combined:a", "Profile A", CombinedResponseStatus.FAILED, feed, "A partial reply. It stopped early.", privateChat = false)
        assertEquals("Profile A couldn't respond", failed.headline)
        assertEquals(null, failed.summary)
        val done = combinedPreviewGroup("combined:b", "Profile B", CombinedResponseStatus.COMPLETED, dev.chungjungsoo.gptmobile.data.preview.PreviewTaskFeed.EMPTY, "The first answer. The second answer.", privateChat = false)
        assertEquals("Reply from Profile B", done.headline)
        assertEquals("The first answer. The second answer.", done.summary?.text)
    }

    @Test
    fun failureHelpExplainsCommonProblems() {
        assertTrue(combinedFailureHelp("ENDPOINT_RETIRED", null).contains("another model"))
        assertTrue(combinedFailureHelp(null, "request timed out").contains("too long"))
        assertTrue(combinedFailureHelp("PRIVACY_CONFIGURATION", null).contains("privacy"))
        assertFalse(combinedFailureHelp(null, "internal secret").contains("secret"))
    }
}
