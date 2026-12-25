package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class InterruptedConversationReportTest {
    private fun progress(text: String, sequence: Long? = null) =
        AssistantTimelineItem(AssistantTimelineItemType.NOTICE, content = text, progressCheckpoint = true, progressSequence = sequence)

    @Test fun lastUpdateFollowsSequenceEvenWhenCountersReuseOlderSlots() {
        val tool = AssistantTimelineItem(AssistantTimelineItemType.TOOL, toolSequence = 1, content = "tool payload")
        val report = interruptedConversationReport(
            listOf(
                progress("Checked seven files", 7),
                progress("Checked three files", 3),
                progress("Old legacy update"),
                tool,
                tool
            )
        )
        assertTrue(report.contains("Checked seven files"))
        assertTrue(report.contains("1 tool entry."))
        assertFalse(report.contains("three") || report.contains("legacy") || report.contains("payload"))
    }

    @Test fun neverPromotesPrivateOrDiagnosticNotices() {
        val hidden = progress("sensitive", 9)
        val report = interruptedConversationReport(
            listOf(
                progress("Old update"),
                progress("<think>sensitive</think><!-- chat_subject: sensitive -->Checked the build"),
                hidden.copy(delegationProfile = "other"),
                hidden.copy(delegationRemote = true),
                hidden.copy(delegatedTool = true),
                hidden.copy(toolSequence = 4),
                hidden.copy(type = AssistantTimelineItemType.THINKING),
                progress("Context estimate: sensitive", 10),
                progress("[telemetry] sensitive", 11),
                progress("Show diagnostics", 12)
            )
        )
        assertTrue(report.endsWith("Checked the build"))
        assertFalse(report.contains("sensitive") || report.contains("Old update"))
    }

    @Test fun retainedUpdateDoesNotSplitEmojiAtClipBoundary() {
        val text = "a".repeat(1199)
        val report = interruptedConversationReport(listOf(progress(text + "🟢 done")))
        assertEquals(text, report.substringAfter("Last saved update\n"))
    }

    @Test fun discoveryAndPerRunFailuresDoNotBlockStartupOrOtherSummaries() = runTest {
        val restored = mutableListOf<String>()
        var failures = 0
        restoreInterruptedSummaries({ error("query") }, { error("unreachable") }) { failures++ }
        restoreInterruptedSummaries({ listOf("a", "b", "c") }, {
            if (it == "b") error("unreadable message")
            restored.add(it)
        }) { failures++ }
        assertEquals(listOf("a", "c"), restored)
        assertEquals(2, failures)
    }

    @Test fun startupCancellationStopsImmediatelyDuringDiscoveryOrRestore() = runTest {
        val cancelled = CancellationException("cancel")
        for (duringDiscovery in listOf(true, false)) {
            val visited = mutableListOf<String>()
            val failure = runCatching {
                restoreInterruptedSummaries({
                    if (duringDiscovery) throw cancelled
                    listOf("a", "b")
                }, {
                    visited.add(it)
                    throw cancelled
                }) { error("Cancellation must propagate") }
            }.exceptionOrNull()
            assertSame(cancelled, failure)
            assertEquals(if (duringDiscovery) emptyList() else listOf("a"), visited)
        }
    }
}
