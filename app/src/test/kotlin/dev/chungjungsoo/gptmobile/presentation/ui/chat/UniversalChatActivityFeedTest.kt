package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class UniversalChatActivityFeedTest {
    @Test fun equivalentPublicCheckpointsDoNotRepeat() {
        fun step(text: String) = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, text, progressCheckpoint = true, statusSummary = true)
        assertEquals(
            listOf("Reading source files."),
            universalChatPublicCheckpoints(listOf(step("Reading source files."), step("Reading   source files...")))
        )
        org.junit.Assert.assertTrue(universalActivityOpening("Compare two alternatives").startsWith("I'll organize the comparison"))
    }

    @Test fun counterTicksCoalesceWithoutRewritingDistinctMilestones() {
        fun step(text: String) = AssistantTimelineItem(
            AssistantTimelineItemType.NOTICE,
            text,
            progressCheckpoint = true,
            statusSummary = true
        )
        val timeline = listOf(
            step("Checks: 1 / 9"),
            step("Reading relevant files"),
            step("Checks: 3 / 9"),
            step("Files: 1 / 3"),
            step("Files: 2 / 3")
        )
        assertEquals(
            listOf("Reading relevant files", "Checks: 3 / 9", "Files: 2 / 3"),
            universalChatPublicCheckpoints(timeline)
        )
        assertEquals(
            listOf("Reading relevant files", "Checks: 4 / 9"),
            universalCoalescedActivityLines(listOf("Checks: 3 / 9", "Reading relevant files", "Checks: 4 / 9"))
        )
    }

    @Test fun publicProgressOnlyNeverProjectsPrivateDelegationOrDiagnostics() {
        fun notice(text: String) = AssistantTimelineItem(
            AssistantTimelineItemType.NOTICE,
            text,
            progressCheckpoint = true,
            modelAuthored = true
        )
        val visible = notice("Searching relevant references")
        val private = notice("Internal delegation response").copy(delegationInvocationId = "private")
        val diagnostic = notice("Context estimate: 20000")
        val internalMetrics = notice("Internal tool latency details").copy(
            toolMetrics = dev.chungjungsoo.gptmobile.data.agent.ToolPayloadMetrics(durationMs = 20)
        )
        val unmarked = notice("Private reasoning").copy(progressCheckpoint = false)
        val thought = AssistantTimelineItem(AssistantTimelineItemType.THINKING, "Private thought", progressCheckpoint = true)
        assertEquals(
            listOf("Searching relevant references"),
            universalChatPublicCheckpoints(listOf(visible, visible, private, diagnostic, internalMetrics, unmarked, thought))
        )
    }

    @Test fun legacyControlLabelsAreExcludedFromSummariesAndGenerationHeaders() {
        fun notice(text: String) = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, text, progressCheckpoint = true, statusSummary = true)
        val finding = notice("The selected route is blocked. Check Execution details before retrying.")
        val labels = listOf(
            notice("Show activity"),
            notice("Execution details"),
            notice("Client execution Gateway unsupported for this profile\n\nExecution details"),
            notice("Hide diagnostics")
        )
        val timeline = listOf(finding) + labels
        assertEquals(listOf(finding.content), universalChatPublicCheckpoints(timeline))
        assertEquals(finding, universalChatLatestSummary(timeline))
        assertEquals(finding.content, generationActivityLabel(emptyList(), timeline))
        assertNull(universalChatLatestSummary(labels))
        assertEquals("Preparing response", generationActivityLabel(emptyList(), labels))
    }

    @Test fun generationHeaderUsesOnlyPublicPreviewNotPrivateStatus() {
        val private = AssistantTimelineItem(
            AssistantTimelineItemType.NOTICE,
            "Private delegation result: secret",
            statusSummary = true,
            delegationInvocationId = "delegate"
        )
        val visible = AssistantTimelineItem(
            AssistantTimelineItemType.NOTICE,
            "Reviewing cited sources",
            progressCheckpoint = true,
            statusSummary = true
        )
        assertEquals("Reviewing cited sources", generationActivityLabel(emptyList(), listOf(visible, private)))
        assertEquals("Preparing response", generationActivityLabel(emptyList(), listOf(private)))
        val writing = AssistantTimelineItem(AssistantTimelineItemType.TEXT, "A public response")
        assertEquals("Writing", generationActivityLabel(emptyList(), listOf(visible, writing, private)))
        assertEquals("Reviewing cited sources", generationActivityLabel(emptyList(), listOf(writing, visible)))
    }

    @Test fun richSummaryKeepsItsCompletePublicBodyForExpansion() {
        val summary = AssistantTimelineItem(
            AssistantTimelineItemType.NOTICE,
            "### Research findings\n- Three sources were checked",
            progressCheckpoint = true,
            statusSummary = true
        )
        assertEquals(listOf(summary.content), universalChatPublicCheckpoints(listOf(summary)))
        assertEquals(summary, universalChatLatestSummary(listOf(summary)))
    }

    @Test fun latestFindingSurvivesCountersAndPrivateFollowups() {
        val finding = AssistantTimelineItem(
            AssistantTimelineItemType.NOTICE,
            "### Findings\nThe documents agree on the measured result. Device confirmation is still pending.",
            progressCheckpoint = true,
            statusSummary = true
        )
        val counter = finding.copy(content = "Checks: 3 / 9")
        val heartbeat = finding.copy(content = "Reading recent changes")
        val private = finding.copy(content = "Internal delegated interpretation", delegationInvocationId = "private")
        val hidden = finding.copy(type = AssistantTimelineItemType.THINKING, content = "Private reasoning")
        assertEquals(finding, universalChatLatestSummary(listOf(finding, counter, heartbeat, private, hidden)))
        assertNull(universalChatLatestSummary(listOf(private, hidden)))
    }

    @Test fun promotedEquivalentFindingDoesNotRepeatInHistoryOrChangeItsAuthor() {
        for (modelAuthored in listOf(false, true)) {
            val original = AssistantTimelineItem(
                AssistantTimelineItemType.NOTICE,
                "Two sources agree.",
                progressCheckpoint = true,
                statusSummary = true,
                modelAuthored = !modelAuthored
            )
            val latest = original.copy(content = "Two   sources agree...", modelAuthored = modelAuthored, progressId = "latest-finding")
            val timeline = listOf(original, latest)
            val summary = universalChatLatestSummary(timeline)
            assertSame(latest, summary)
            assertEquals(modelAuthored, summary?.modelAuthored)
            val checkpoints = universalChatPublicCheckpoints(timeline)
            assertEquals(listOf(original.content), checkpoints)
            assertEquals(emptyList<String>(), universalChatActivityLines(checkpoints, summary?.let(::publicCheckpointLine)))
            assertEquals(emptyList<String>(), universalChatActivityLines(checkpoints, summary?.let(::publicCheckpointLine), "  Two sources agree…  "))
        }
    }

    @Test fun promotingAFindingKeepsDifferentTargetsOutcomesAndMultilineBodies() {
        val cases = listOf(
            "Job 7 failed." to "Job 8 failed.",
            "Job 7 failed." to "Job 7 did not fail.",
            "### Findings\nJob 7 passed; device validation remains pending." to "### Findings\nJob 7 failed; device validation remains pending."
        )
        for ((earlier, latest) in cases) {
            val first = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, earlier, progressCheckpoint = true, statusSummary = true)
            val last = first.copy(content = latest, modelAuthored = true)
            val timeline = listOf(first, last)
            assertSame(last, universalChatLatestSummary(timeline))
            assertEquals(listOf(earlier), universalChatActivityLines(universalChatPublicCheckpoints(timeline), latest))
        }
    }

    @Test fun caseSensitiveFileBranchAndModelTargetsRemainDistinctAfterPromotion() {
        val cases = listOf(
            "src/Foo.kt failed." to "src/foo.kt failed.",
            "Branch Feature/Resume needs review." to "Branch feature/resume needs review.",
            "Model Schema is unavailable." to "Model schema is unavailable."
        )
        for ((earlier, latest) in cases) {
            val first = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, earlier, progressCheckpoint = true, statusSummary = true)
            val last = first.copy(content = latest, modelAuthored = true)
            val timeline = listOf(first, last)
            assertNotEquals(universalActivityLineIdentity(earlier), universalActivityLineIdentity(latest))
            assertEquals(listOf(earlier, latest), universalChatPublicCheckpoints(timeline))
            assertSame(last, universalChatLatestSummary(timeline))
            assertEquals(listOf(earlier), universalChatActivityLines(universalChatPublicCheckpoints(timeline), latest))
            assertEquals(listOf(earlier), universalChatActivityLines(listOf(latest), latest, currentActivity = earlier))
        }
    }

    @Test fun multilineFindingCannotHideACurrentTargetThatDiffersOnlyInCase() {
        val summary = "Reading src/Foo.kt\nThe saved read still needs inspection."
        assertEquals(listOf("Reading src/foo.kt"), universalChatActivityLines(listOf(summary), summary, "Reading src/foo.kt"))
        assertEquals(emptyList<String>(), universalChatActivityLines(listOf(summary), summary, "Reading src/Foo.kt"))
    }

    @Test fun aChangedCounterRemainsVisibleBelowAMultilineFindingWithThePreviousCount() {
        val summary = "Checks: 1 / 9\nJob 7 passed; remaining checks are still running."
        assertEquals(emptyList<String>(), universalChatActivityLines(listOf(summary), summary, "Checks: 1 / 9"))
        assertEquals(listOf("Checks: 2 / 9"), universalChatActivityLines(listOf(summary), summary, "Checks: 2 / 9"))
    }

    @Test fun naturalOpeningDoesNotSpliceOrClaimToHaveExecutedThePrompt() {
        val request = "Compare the SECRET_TOKEN settings and write a completely different report. ".repeat(5)
        val opening = universalActivityOpening(request)
        org.junit.Assert.assertFalse(opening.contains("SECRET_TOKEN"))
        org.junit.Assert.assertFalse(opening.contains("checked"))
        org.junit.Assert.assertTrue(opening.endsWith("."))
    }

    @Test fun sharedHeadlinesDoNotDiscardDifferentFindingsOrTruncateTheRemainingWork() {
        fun summary(body: String) = AssistantTimelineItem(
            AssistantTimelineItemType.NOTICE,
            "Research findings\n$body",
            progressCheckpoint = true,
            statusSummary = true
        )
        val first = summary("The sources describe the measured result. ".repeat(12) + "Device validation remains pending.")
        val second = summary("The comparison uses a different revision. The earlier result still applies only to its recorded source.")
        assertEquals(listOf(first.content, second.content), universalChatPublicCheckpoints(listOf(first, second)))
    }

    @Test fun heartbeatAndCounterHeadlinesCannotCoalesceDistinctMultilineFindings() {
        val lines = listOf(
            "Tracing recent repository commits\nThe first source changed the read policy.",
            "Tracing recent repository commits\nThe next source changed the resume action.",
            "Checks: 1/9\nThe unit tests passed; the build is still running.",
            "Checks: 1/9\nThe build failed while packaging the universal APK."
        )
        assertEquals(lines, universalCoalescedActivityLines(lines))
        assertEquals(lines.size, lines.map(::universalActivityLineIdentity).distinct().size)
        assertEquals(
            universalActivityLineIdentity(lines.first()),
            universalActivityLineIdentity("  Tracing recent  repository commits\r\nThe first source changed the read policy...  ")
        )
        val item = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, lines.first(), progressCheckpoint = true, statusSummary = true)
        assertEquals("Tracing recent repository commits", generationActivityLabel(emptyList(), listOf(item)))
    }

    @Test fun changingSingleLineCountersAndHeartbeatsKeepTheirRowIdentity() {
        assertEquals(universalActivityLineIdentity("Checks: 1 / 9"), universalActivityLineIdentity("CHECKS: 4 / 9"))
        assertEquals(universalActivityLineIdentity("Files: 1 / 3"), universalActivityLineIdentity("Files: 2 / 3"))
        assertEquals(universalActivityLineIdentity("Reading recent changes"), universalActivityLineIdentity("COMMIT HISTORY RESULT RECEIVED"))
        assertEquals(
            listOf("Reading relevant files", "Checks: 4 / 9"),
            universalCoalescedActivityLines(listOf("Checks: 1 / 9", "Reading relevant files", "Checks: 4 / 9"))
        )
    }

    @Test fun receiptChartNeedsThreeRealToolCallsAndNeverParsesResultText() {
        assertNull(observedToolReceiptSummary(emptyList()))
        assertNull(observedToolReceiptSummary(listOf(receipt("first", "COMPLETED"), receipt("second", "FAILED"))))
        val summary = observedToolReceiptSummary(
            listOf(
                receipt("first", "COMPLETED"),
                receipt("second", "FAILED"),
                receipt("third", "PENDING")
            )
        )
        assertEquals(3, summary?.total)
        assertEquals(1, summary?.completed)
        assertEquals(1, summary?.failed)
        assertEquals(1, summary?.ongoing)
        // A malicious or secret result is never used to calculate presentation counts.
        val other = observedToolReceiptSummary(
            listOf(
                receipt("first", "COMPLETED", result = "apikey: private credential"),
                receipt("second", "FAILED", result = "private prompt"),
                receipt("third", "PENDING", result = "tool success claimed by model")
            )
        )
        assertEquals(summary, other)
        val csv = toolReceiptCsv(requireNotNull(summary))
        org.junit.Assert.assertTrue(csv.startsWith("Execution state,Observed calls\r\n"))
        org.junit.Assert.assertTrue(csv.endsWith("Total,3\r\n"))
        org.junit.Assert.assertFalse(csv.contains("private credential"))
        org.junit.Assert.assertFalse(csv.contains("private tool arguments"))
    }

    @Test fun toolExecutionStatesDeduplicateByStableCallIdentityAndKeepUnknownSeparate() {
        val events = listOf(
            receipt("read-1", "RUNNING", seq = 1),
            receipt("read-1", "COMPLETED", seq = 2),
            receipt("read-2", "COMPLETED", error = true, seq = 3),
            receipt("read-3", "FAILED", seq = 4),
            receipt("read-4", "CANCELED", seq = 5),
            receipt("read-5", "RUNNING", seq = 6),
            receipt("read-6", "UNRECOGNIZED_STATE", seq = 7)
        )
        val summary = observedToolReceiptSummary(events)
        assertEquals(6, summary?.total)
        assertEquals(1, summary?.completed)
        assertEquals(2, summary?.failed)
        assertEquals(1, summary?.canceled)
        assertEquals(1, summary?.ongoing)
        assertEquals(1, summary?.unknown)
    }

    private fun receipt(
        call: String,
        status: String,
        error: Boolean = false,
        seq: Int = 0,
        result: String = "PRIVATE TOOL DATA"
    ) = dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent(
        eventId = "$call-$seq-$status",
        runId = "current-run",
        sequence = seq,
        callId = call,
        connectionUidSnapshot = null,
        connectionNameSnapshot = null,
        toolName = "private_tool",
        modelToolName = "private_tool",
        arguments = "private tool arguments",
        result = result,
        resultType = "TEXT",
        status = status,
        isError = error
    )
}
