package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubActivityLinesTest {
    private fun line(text: String, summary: Boolean = false) = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, text, progressCheckpoint = true, statusSummary = summary)

    private fun gitHubActivityLines(timeline: List<AssistantTimelineItem>, task: String, searchActive: Boolean = false, active: Boolean = false) =
        gitHubActivityProjection(timeline, task, searchActive, active).lines

    private fun gitHubHasActivePreview(timeline: List<AssistantTimelineItem>, searchActive: Boolean) =
        gitHubActivityProjection(timeline, "", searchActive, active = true).hasActivePreview

    @Test fun privateAndDiagnosticEventsCannotBecomeHighlightsOrRetireThePublicAccent() {
        val read = line("Reading build.gradle.kts").copy(progressSequence = 1)
        val notice = line("internal trace", true).copy(modelAuthored = true, progressSequence = 2)
        val hidden = listOf(
            notice.copy(type = AssistantTimelineItemType.THINKING),
            notice.copy(toolSequence = 4),
            notice.copy(delegationRemote = true),
            notice.copy(delegatedTool = true, modelAuthored = false),
            notice.copy(content = "<think>internal only</think>"),
            notice.copy(content = "[telemetry] internal trace", modelAuthored = false)
        )
        val projection = gitHubActivityProjection(listOf(read) + hidden, "Inspect the build", active = true)
        assertEquals(listOf(read), projection.lines.filterNot { it.statusSummary }.map { it.copy(progressId = null) })
        assertTrue(projection.hasActivePreview)
        assertTrue(projection.lines.none { "internal" in it.content })
        assertEquals(null, gitHubPublicSummary(hidden))
    }

    @Test fun retainedPresentationLabelsNeverBecomePublicFindingsOrRetireAnActivePreview() {
        val read = line("Reading the workflow").copy(progressSequence = 1)
        val labels = listOf(
            "Show activity",
            "  Execution details  ",
            "Client execution · Gateway unsupported for this profile\n\nExecution details",
            "Hide diagnostics"
        ).mapIndexed { index, text -> line(text, true).copy(progressSequence = (index + 2).toLong()) }
        val authoredLabel = line("Show activity", true).copy(modelAuthored = true, progressSequence = 10)
        val projection = gitHubActivityProjection(listOf(read) + labels + authoredLabel, "Inspect the workflow", active = true)
        assertEquals(listOf(read.content), projection.lines.filterNot { it.statusSummary }.map { it.content })
        assertTrue(projection.hasActivePreview)
        assertEquals(null, gitHubPublicSummary(labels + authoredLabel))
        val finding = line("The Gateway route is blocked before dispatch. Review Execution details in diagnostics.", true).copy(modelAuthored = true)
        assertEquals(finding, gitHubPublicSummary(labels + finding))
    }

    @Test fun compactHistoryPinsNewestFindingAlongsideTheLatestPreviews() {
        val latest = line("Build failed at the signing step", true)
        val lines = listOf(line("Preparing to inspect the build", true)) +
            (1..22).map { line("Reading file $it") } + latest + line("Checking signing inputs") + line("Reading the build log")
        val visible = gitHubVisibleActivityLines(lines, compact = true, entryLimit = 3)
        assertEquals(lines.takeLast(3), visible)
    }

    @Test fun compactDescriptionKeepsLatestFindingAndCurrentActionWithoutChangingHistory() {
        val first = line("The workflow file is available.", true)
        val finding = line("The signing step failed; the build is incomplete.", true).copy(progressId = "finding")
        val current = line("Reading the signing error").copy(progressSequence = 5)
        val history = listOf(first, line("Reading the workflow"), finding, line("Checking build status"), current)
        assertEquals(listOf(finding, current), gitHubVisibleActivityLines(history, compact = true, entryLimit = 2))
        assertEquals(history, gitHubVisibleActivityLines(history, compact = false, entryLimit = 2))
        assertEquals(history, gitHubVisibleActivityLines(history, compact = true, entryLimit = 20))
    }

    @Test fun summaryOnlyCompactDescriptionDoesNotPlaceAnOlderFindingBelowTheNewest() {
        val first = line("The workflow is queued.", true)
        val second = line("The workflow is running.", true)
        val latest = line("The workflow failed.", true)
        assertEquals(listOf(latest), gitHubVisibleActivityLines(listOf(first, second, latest), compact = true, entryLimit = 2))
        assertEquals(listOf(second), gitHubVisibleActivityLines(listOf(first, second), compact = true, entryLimit = 2))
        assertEquals(listOf(first, second, latest), gitHubVisibleActivityLines(listOf(first, second, latest), compact = false, entryLimit = 2))
    }

    @Test fun adjacentMechanicalActivitiesPreserveCaseSensitiveSourceTargets() {
        val upper = line("Repository operation result received · src/Reader.kt").copy(progressSequence = 1)
        val lower = line("Repository operation result received · src/reader.kt").copy(progressSequence = 2)
        val activities = gitHubActivityLines(listOf(upper, lower), "Inspect source", active = true).filterNot { it.statusSummary }
        assertEquals(listOf(1L, 2L), activities.map { it.progressSequence })
        assertTrue(activities.first().content.endsWith("src/Reader.kt"))
        assertTrue(activities.last().content.endsWith("src/reader.kt"))
    }

    @Test fun savedApplicationOpeningIsRepairedAndRetiresAfterARealFinding() {
        val original = line("I’ll work through Show recent workflow runs in the current branch and check the result against what you requested.", true)
            .copy(progressId = "saved-opening", progressSequence = 1)
        val request = "Show recent workflow runs"
        val expected = dev.chungjungsoo.gptmobile.data.github.GitHubProgressPresentation.introduction(request)
        val opening = gitHubActivityLines(listOf(original), request).single()
        assertEquals(expected, opening.content)
        assertEquals(original.progressId, opening.progressId)
        assertFalse(opening.modelAuthored)
        val finding = line("The latest workflow is still running.", true).copy(progressId = "workflow", progressSequence = 2)
        assertEquals(listOf(finding), gitHubActivityLines(listOf(original, finding), request))
        assertTrue(original.content.contains("work through Show"))
        val authored = original.copy(modelAuthored = true)
        assertEquals(listOf(authored, finding), gitHubActivityLines(listOf(authored, finding), request))
    }

    @Test fun repeatedReviewReadLoopKeepsLatestActivityAndDistinctFindings() {
        val loop = (1..12).flatMap { index ->
            listOf(
                line("Resolving exact review comparison revisions").copy(progressSequence = (index * 2 - 1).toLong()),
                line("Pull request inspection result received · PR #2651").copy(progressSequence = (index * 2).toLong())
            )
        }
        val finding = line("PR #2651 is open; its checks are still running.", true).copy(progressSequence = 25)
        val other = line("Pull request inspection result received · PR #2652").copy(progressSequence = 26)
        val failure = line("The pull request inspection for PR #2651 failed.").copy(progressSequence = 27)
        val projection = gitHubActivityLines(loop + finding + other + failure, "Review PR #2651", active = true)
        val activities = projection.filterNot { it.statusSummary }
        assertEquals(4, activities.size)
        assertEquals(listOf(23L, 24L, 26L, 27L), activities.map { it.progressSequence })
        assertTrue(projection.contains(finding))
        assertEquals(failure.content, activities.last().content)
        assertEquals(24, loop.size)
    }

    @Test fun identifiedSummaryStateCyclesRetainTheirEventOrder() {
        listOf(false, true).forEach { authored ->
            val first = line("Issue #2440 is open.", true).copy(modelAuthored = authored, progressId = "open-1", progressSequence = 1)
            val closed = first.copy(content = "Issue #2440 is closed.", progressId = "closed-2", progressSequence = 2)
            val reopened = first.copy(progressId = "open-3", progressSequence = 3)
            val history = listOf(first, first, closed, reopened, closed, reopened)
            val summaries = gitHubActivityLines(history, "Track the issue", active = true).filter { it.statusSummary }
            assertEquals(listOf(first, closed, reopened), summaries)
            assertEquals(reopened, summaries.last())
        }
    }

    @Test fun sameTextSummaryPublicationsKeepSeparateIdentityAndLineage() {
        val owner = dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.MODEL_TEXT, "primary")
        val first = line("The issue is open.", true).copy(modelAuthored = true, progressId = "publication-a", progressSequence = 1, outputLineage = owner)
        val second = first.copy(progressId = "publication-b", progressSequence = 2)
        val anotherOwner = first.copy(progressId = "publication-c", progressSequence = 3, outputLineage = owner.copy(invocationId = "another-primary"))
        val summaries = gitHubActivityLines(listOf(first, second, first, anotherOwner, second), "Track the issue", active = true).filter { it.statusSummary }
        assertEquals(listOf(first, second, anotherOwner), summaries)
        assertEquals(listOf("primary", "primary", "another-primary"), summaries.map { it.outputLineage?.invocationId })
    }

    @Test fun unidentifiedModelSummariesSuppressOnlyAdjacentIdenticalEvents() {
        val first = line("Issue #2440 is open.", true).copy(modelAuthored = true)
        val closed = first.copy(content = "Issue #2440 is closed.")
        val differentOwner = first.copy(outputLineage = dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.MODEL_TEXT, "another-primary"))
        val summaries = gitHubActivityLines(listOf(first, first, closed, first, first, differentOwner, differentOwner), "Track the issue", active = true).filter { it.statusSummary }
        assertEquals(listOf(first, closed, first, differentOwner), summaries)
    }

    @Test fun publishesOnlyMatchingPrimaryTextDuringAnActiveTurn() {
        val segment = AssistantTimelineItem(AssistantTimelineItemType.TEXT, "A result.", outputLineage = dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.MODEL_TEXT, "request"))
        assertEquals(segment.content, gitHubResponsePresentation(segment.content, listOf(segment), true).text)
        assertEquals("", gitHubResponsePresentation("Uncommitted", listOf(segment), true).text)
        assertEquals("", gitHubResponsePresentation(segment.content, listOf(segment.copy(delegationInvocationId = "private")), true).text)
    }

    @Test fun repeatedSavedCommitHistoryPairsCollapseIntoOneUpdatedRow() {
        val snapshots = (1..5).flatMap { index ->
            listOf(
                line("Reading recent changes").copy(progressSequence = (index * 2 - 1).toLong()),
                line("Commit history result received").copy(progressSequence = (index * 2).toLong())
            )
        }
        val rendered = gitHubActivityLines(snapshots, "Test the integration", active = false)
        assertEquals(1, rendered.count { !it.statusSummary })
        assertEquals("Commit-history data retrieved for inspection", rendered.last().content)
        assertEquals(10L, rendered.last().progressSequence)
    }

    @Test fun summariesStayAboveTheNewestPreviewPair() {
        val lines = gitHubActivityLines(listOf(line("Preparing"), line("First summary", true), line("Reading"), line("Next summary", true), line("Checking")), "fix")
        assertEquals(listOf("First summary", "Preparing", "Next summary", "Reading", "Checking"), lines.map { it.content })
    }

    @Test fun returningToEarlierActivityKeepsTheLatestActivationAtTheBottom() {
        val first = line("Reading source files").copy(progressId = "read-1", progressSequence = 1)
        val second = line("Checking workflow runs").copy(progressId = "checks-2", progressSequence = 2)
        val latest = first.copy(progressId = "read-3", progressSequence = 3)
        val lines = gitHubActivityLines(listOf(first, second, latest), "review", active = true)
        assertEquals(listOf("checks-2", "read-3"), lines.takeLast(2).map { it.progressId })
        assertEquals(listOf(1L, 2L, 3L), lines.filterNot { it.statusSummary }.map { it.progressSequence })
    }

    @Test fun stoppedHistoryHidesOnlyAutomaticTransientActivityAndPreservesEvidence() {
        val transient = line("Putting the response together.")
        val fact = line("Checks: 8 successful, 1 skipped, 9 running, 0 failed.")
        val approval = line("Waiting for approval before committing.")
        val authored = transient.copy(modelAuthored = true)
        val retained = listOf(transient, fact, approval, authored)
        val active = gitHubActivityLines(retained, "review", active = true)
        assertTrue(active.any { it.content == transient.content && !it.modelAuthored })
        val stopped = gitHubActivityLines(retained, "review", active = false)
        assertFalse(stopped.any { it.content == transient.content && !it.modelAuthored })
        assertTrue(stopped.any { it.content.startsWith("Checks:") })
        assertTrue(stopped.any { it.content == approval.content })
        assertTrue(stopped.any { it.content == authored.content && it.modelAuthored })
    }

    @Test fun compactedCounterBetweenIdenticalActivitiesDoesNotHideTheNewestActivation() {
        val counter = line("Checks: 3/8 verified").copy(progressId = "checks", progressSequence = 3)
        val first = line("Reading source files").copy(progressId = "read-2", progressSequence = 2)
        val latest = first.copy(progressId = "read-4", progressSequence = 4)
        val lines = gitHubActivityLines(listOf(counter, first, latest), "review", active = true)
        assertEquals(listOf("read-2", "checks", "read-4"), lines.filterNot { it.statusSummary }.map { it.progressId })
        assertEquals(listOf(3L, 4L), lines.takeLast(2).map { it.progressSequence })
    }

    @Test fun absentSummaryAndCompactWindowStillStartWithTextSummary() {
        val lines = gitHubActivityLines(listOf(line("Preparing"), line("Reading"), line("Checking"), line("Finishing")), "status")
        assertTrue(lines.first().statusSummary)
        val visible = gitHubVisibleActivityLines(lines, compact = true)
        assertTrue(visible.first().statusSummary)
        assertEquals(listOf("Preparing", "Reading", "Checking", "Finishing"), visible.drop(1).map { it.content })
    }

    @Test fun searchFallbackFollowsSummaryAndParticipatesInThePreviewWindow() {
        val lines = gitHubActivityLines(listOf(line("Checking available websites", true)), "review", searchActive = true)
        assertEquals(listOf("Checking available websites", "Searching websites"), lines.map { it.content })
        assertTrue(lines.first().statusSummary)
        assertTrue(!lines.last().statusSummary)
        assertEquals(lines, gitHubVisibleActivityLines(lines, compact = true))
    }

    @Test fun searchFallbackUsesAnIntroductionAndDoesNotDuplicateAnExistingPreview() {
        val empty = gitHubActivityLines(emptyList(), "review", searchActive = true)
        assertTrue(empty.first().statusSummary)
        assertEquals("Searching websites", empty.last().content)
        val existing = gitHubActivityLines(listOf(line("Summary", true), line("Reading websites")), "review", searchActive = true)
        assertEquals(listOf("Summary", "Reading websites"), existing.map { it.content })
    }

    @Test fun historyThresholdCountsTwentyEntriesIndependentlyOfWrappingAndRetainsSummary() {
        val lines = listOf(line("Summary\nwith\nseveral\nlines", true)) + (1..19).map { line("Step $it") }
        assertEquals(lines, gitHubVisibleActivityLines(lines, true))
        val history = lines + (20..49).map { line("Step $it") }
        val visible = gitHubVisibleActivityLines(history, true)
        assertTrue(visible.first().statusSummary)
        assertEquals(20, visible.size)
        assertEquals(20, gitHubVisibleActivityLines(lines + line("Step 20"), true).size)
        assertEquals("Step 49", visible.last().content)
        assertEquals(40, gitHubVisibleActivityLines(history, true, entryLimit = 40).size)
        assertEquals(history, gitHubVisibleActivityLines(history, true, entryLimit = 60))
    }

    @Test fun repeatedCountsReplaceTheSamePublicLineAndSummaryDoesNotRecur() {
        val lines = gitHubActivityLines(listOf(line("Summary", true), line("Checks: 1/8 complete. Reading files."), line("Other summary", true), line("Summary", true), line("Checks: 3/8 complete; 1 failed. Checking jobs.")), "test all")
        assertEquals(1, lines.count { it.content.startsWith("Checks:") })
        assertEquals("Checks: 3/8 complete; 1 failed", lines.last().content)
        assertEquals("github-check-counts", lines.last().progressId)
        assertEquals(1, lines.count { it.content == "Summary" })
    }

    @Test fun restoredRichSummaryKeepsNewestNextStepWithoutRepeatingTheSameFinding() {
        val first = "### Source inspection\n- **Observed:** Reader.kt returned a result.\n- **Next:** Inspect tests."
        val repeated = "### Source inspection\n- **Observed:** Reader.kt returned a result.\n- **Next:** Check the workflow."
        val genuinelyNew = "### Source inspection\n- **Observed:** Writer.kt returned a result.\n- **Next:** Inspect tests."
        val displayed = gitHubActivityLines(
            listOf(line(first, true), line(repeated, true), line(genuinelyNew, true)),
            "review",
            active = false
        ).filter { it.statusSummary }
        assertEquals(2, displayed.size)
        assertEquals(repeated, displayed[0].content)
        assertEquals(genuinelyNew, displayed[1].content)
        val model = listOf(line(first, true).copy(modelAuthored = true), line(repeated, true).copy(modelAuthored = true))
        assertEquals(2, gitHubActivityLines(model, "review").count { it.statusSummary })
    }

    @Test fun reactivatedCountersRemainTheNewestPairAfterHistoryTrimming() {
        val timeline = listOf(line("Summary", true), line("Check 1/8"), line("Files: 2/6")) +
            (1..30).map { line("Reviewing item $it") } + listOf(line("Check 3/8"), line("Files: 5/6"))
        val lines = gitHubActivityLines(timeline, "test")
        assertEquals(listOf("Check 3/8", "Files: 5/6"), lines.takeLast(2).map { it.content })
        val visible = gitHubVisibleActivityLines(lines, compact = true)
        assertEquals(20, visible.size)
        assertEquals("Summary", visible.first().content)
        assertEquals(listOf("Check 3/8", "Files: 5/6"), visible.takeLast(2).map { it.content })
    }

    @Test fun activeCounterMovesBelowNewSummariesAndIgnoresStaleUpdates() {
        val first = line("Check 1/8").copy(progressSequence = 1)
        val summary = line("Review in progress", true).copy(progressSequence = 2)
        val next = line("Check 3/8").copy(progressSequence = 3)
        val stale = line("Check 2/8").copy(progressSequence = 2)
        val initial = gitHubActivityLines(listOf(first, summary), "test", active = true)
        val updated = gitHubActivityLines(listOf(first, summary, next, stale), "test", active = true)
        assertEquals(listOf("Review in progress", "Check 3/8"), updated.map { it.content })
        assertEquals(initial.last().progressId, updated.last().progressId)
    }

    @Test fun persistedCounterSlotsReconstructActivationOrderAndKeepTheirEvidence() {
        val first = line("Check 1/8").copy(progressId = "checks", progressSequence = 1)
        val second = line("Files: 1/6").copy(progressId = "files", progressSequence = 2)
        val reactivated = first.copy(content = "Check 3/8", progressSequence = 3)
        val latest = line("Reviewing the patch").copy(progressId = "review", progressSequence = 4)
        // Persistence overwrites the counter in its original receipt slot.
        val retained = listOf(reactivated, second, latest)
        val projected = gitHubActivityLines(retained, "test", active = true)
        assertEquals(listOf("files", "checks", "review"), projected.drop(1).map { it.progressId })
        assertEquals(listOf(2L, 3L, 4L), projected.drop(1).map { it.progressSequence })
        assertEquals(projected, gitHubActivityLines(retained.map { it.copy() }, "test", active = false))
        assertEquals(listOf(reactivated, second, latest), retained)
    }

    @Test fun repeatedActiveCounterUpdatesKeepTheirPlaceAndSummaryRetiresOnlyTheAccent() {
        val previous = line("Reading source files").copy(progressSequence = 1)
        val counter = line("Check 2/8").copy(progressSequence = 2)
        val updated = counter.copy(content = "Check 3/8", progressSequence = 3)
        val summary = line("The checks have started", true).copy(progressSequence = 4)
        val before = gitHubActivityLines(listOf(previous, counter), "test", active = true)
        val after = gitHubActivityLines(listOf(previous, updated, summary), "test", active = true)
        assertEquals(before.takeLast(2).map { it.progressId }, after.takeLast(2).map { it.progressId })
        assertEquals(listOf(previous.content, updated.content), after.takeLast(2).map { it.content })
        assertFalse(gitHubHasActivePreview(listOf(previous, updated, summary), false))
        assertTrue(gitHubHasActivePreview(listOf(previous, updated), false))
    }

    @Test fun aNewSequenceClockFollowsAllRetainedLegacyRowsEvenWhenTheCounterSlotWasCompacted() {
        val counter = line("Check 3/8").copy(progressId = "checks", progressSequence = 1)
        val oldRows = listOf(line("Reading legacy files"), line("Reviewing legacy changes"), line("A retained summary", true))
        // New clocks start at one. This counter overwrote the first legacy slot.
        val retained = listOf(counter) + oldRows
        val projected = gitHubActivityLines(retained, "test", active = true)
        assertEquals(listOf("Reviewing legacy changes", "Check 3/8"), projected.takeLast(2).map { it.content })
        assertTrue(gitHubHasActivePreview(retained, false))
        assertEquals(projected, gitHubActivityLines(retained.map { it.copy() }, "test", active = false))
    }

    @Test fun detailedModelSummariesRetainTheirTextAndAuthorshipWhileAcknowledgementIsDeterministic() {
        val first = line("The gateway received the request.\nI have verified the response schema and will check the source files next.", true).copy(modelAuthored = true)
        val second = line("The gateway returned the file list.\nTwo files contain the affected function; I will check their callers next.", true).copy(modelAuthored = true)
        assertEquals(listOf(first, second), gitHubActivityLines(listOf(first, second), "fix"))
        assertFalse(gitHubActivityLines(emptyList(), "fix").single().modelAuthored)
    }

    @Test fun retainedPublicFindingsReplaceLaterGenericSummaryInThePrimaryView() {
        val details = "## Findings\n\n- The staged patch is retained.\n- [Check details](https://github.com/owner/repo/actions/runs/1)\n\nApproval is still required."
        val public = line(details).copy(modelAuthored = true, progressId = "saved-findings")
        val generic = line("I have completed 5 repository operations. Reviewing the latest result and the next step. Next, I will review these results and continue the remaining requested work. Any remaining checks or blocked operations stay visible until their results can be verified.", true)
        val waiting = line("Waiting for approval before committing.")
        val history = listOf(public, generic, waiting, AssistantTimelineItem(AssistantTimelineItemType.TEXT, generic.content))
        val primary = gitHubResponsePresentation(generic.content, history)
        assertEquals(details, primary.text)
        assertTrue(primary.progressOnly)
        assertEquals(details, primary.timeline.single { it.type == AssistantTimelineItemType.TEXT }.content)
        assertEquals("saved-findings", primary.timeline.last().progressId)
        assertTrue(primary.timeline.any { it.content == waiting.content })
        assertEquals(details, public.content)
        assertTrue(history.any { it.content == generic.content })
        assertTrue(history.any { it.content == details && !it.statusSummary })
        // The exact historical ticker form remains recognizable when its original
        // status-summary row was pruned; no broad prose heuristic is needed.
        assertEquals(details, gitHubResponsePresentation(generic.content, history - generic).text)
    }

    @Test fun mainSummaryNeverPromotesReasoningToolBodiesOrPrivateDelegation() {
        val public = line("The build log identifies the failing check.").copy(modelAuthored = true)
        val privateItems = listOf(
            public.copy(type = AssistantTimelineItemType.THINKING, content = "private reasoning"),
            public.copy(type = AssistantTimelineItemType.TOOL, content = "raw tool result"),
            public.copy(toolSequence = 1, content = "tool diagnostic"),
            public.copy(progressCheckpoint = false, content = "internal notice"),
            public.copy(delegationInvocationId = "private-review", content = "private review"),
            public.copy(content = "<think>private inline reasoning</think>")
        )
        assertEquals(public.content, gitHubPublicSummary(listOf(public) + privateItems)?.content)
        assertEquals(null, gitHubPublicSummary(privateItems))
    }

    @Test fun selectedModelProgressIsPromotedInActivityAndSurvivesLaterGenericTickers() {
        val model = line("The selected head has 18 checks. I will resolve the comparison base next.")
            .copy(modelAuthored = true, progressId = "invocation-8-progress")
        val ticker = line("I have completed 5 repository operations. Reviewing the latest result and the next step. Next, I will review these results and continue the remaining requested work. Any remaining checks or blocked operations stay visible until their results can be verified.", true)
        val count = line("Checks: 16/18 complete.")
        val retained = listOf(ticker, model, ticker, count)
        val projected = gitHubActivityLines(retained, "Review the branch")
        assertEquals(model.copy(statusSummary = true), projected.first())
        assertTrue(projected.first().modelAuthored)
        assertEquals("invocation-8-progress", projected.first().progressId)
        assertFalse(projected.any { it.content == ticker.content })
        assertTrue(projected.any { it.progressId == "github-check-counts" })
        assertFalse(model.statusSummary)
    }

    @Test fun modelProgressDoesNotSuppressMeasuredConnectionOrFailureNotices() {
        val model = line("The repository context is loaded.").copy(modelAuthored = true)
        val measured = line("Connection unavailable; the queued request is retained.", true)
        val lines = gitHubActivityLines(listOf(model, measured), "Inspect")
        assertEquals(listOf(model.copy(statusSummary = true), measured), lines)
    }

    @Test fun latestPublicSummaryKeepsItsFullSavedBodyAndUpdatesTheMainView() {
        val earlier = line("Earlier findings").copy(modelAuthored = true)
        val latest = line("## Latest findings\n\n" + "A retained observation.\n".repeat(200)).copy(modelAuthored = true)
        val primary = gitHubResponsePresentation("", listOf(earlier, latest))
        assertEquals(latest.content, primary.text)
        assertEquals(latest.content, primary.timeline.single { it.type == AssistantTimelineItemType.TEXT }.content)
        assertTrue(primary.progressOnly)
    }

    @Test fun activeDraftIsHiddenWhilePublicSummariesAndPreviewsRemainAvailable() {
        val summary = line("The branch is resolved. I will check the results.").copy(modelAuthored = true)
        val preview = line("Reading workflow runs")
        val answer = AssistantTimelineItem(AssistantTimelineItemType.TEXT, "Retained result")
        val timeline = listOf(summary, preview, answer)
        val active = gitHubResponsePresentation(answer.content, timeline, awaitingDelivery = true)
        assertEquals("", active.text)
        assertEquals(listOf(summary, preview), active.timeline)
        assertEquals(answer.content, gitHubResponsePresentation(answer.content, timeline).text)
    }

    @Test fun substantiveAnswerKeepsPriorityAndGenericOnlyHistoryCannotInventOne() {
        val public = line("I will inspect the workflow next.").copy(modelAuthored = true)
        val report = "## Results\n\nNo failed runs were observed in the returned set."
        val timeline = listOf(public, AssistantTimelineItem(AssistantTimelineItemType.TEXT, report))
        assertEquals(GitHubResponsePresentation(report, timeline), gitHubResponsePresentation(report, timeline))
        assertEquals(GitHubResponsePresentation("", timeline), gitHubResponsePresentation("", timeline))
        val generic = line("Reviewing the latest result.", true)
        assertEquals(GitHubResponsePresentation(generic.content, listOf(generic)), gitHubResponsePresentation(generic.content, listOf(generic)))
    }
}
