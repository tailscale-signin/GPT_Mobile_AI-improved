package dev.chungjungsoo.gptmobile.data.preview

import dev.chungjungsoo.gptmobile.data.agent.ProviderWaitKind
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventError
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.answer
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.event
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.finding
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.input
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.notice
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.project
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.thinking
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.tool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewTaskProjectorTest {
    @Test fun typedAssignmentsDoNotAlsoBecomeOrdinaryStepNotices() {
        val assignment = AssistantTimelineItem(
            AssistantTimelineItemType.NOTICE,
            content = "Research assignment 1: opening a page.",
            progressCheckpoint = true,
            progressId = "web-acquisition:run:1:reading"
        )
        val projected = PreviewTaskProjector().project(PreviewTaskInput("run", listOf(assignment), emptyList(), active = true, stepNotices = true))
        assertTrue(projected.groups.flatMap { it.activities }.none { "acquisition" in it.id || "Research assignment" in it.text })
    }

    private val investigation = listOf(
        event(1, "github_issue", """{"action":"list"}"""),
        event(2, "github_issue", """{"issue_number":12}"""),
        event(3, "github_issue", """{"issue_number":13}"""),
        event(4, "github_issue", """{"issue_number":14}"""),
        event(5, "github_issue", """{"issue_number":15}""")
    )

    @Test fun oneInvestigationIsOneTaskWithEveryStepKept() {
        val group = project(input(investigation)).groups.single()
        assertEquals("Issue investigation", group.title)
        assertEquals(PreviewTaskState.COMPLETED, group.state)
        assertEquals(listOf("tool:call-1", "tool:call-2", "tool:call-3", "tool:call-4", "tool:call-5"), group.activities.map { it.id })
        assertNull(group.activeText)
        assertFalse(group.live)
    }

    @Test fun unrelatedWorkAndChangesStartTheirOwnTasks() {
        val events = listOf(
            event(1, "web_search", """{"query":"private question"}"""),
            event(2, "read_url", """{"url":"https://www.example.org/a?token=1"}"""),
            event(3, "github_read", """{"path":"src/App.kt"}"""),
            event(4, "github_stage_patch", """{"target_file":"src/App.kt"}"""),
            event(5, "github_ci", """{"action":"status"}""")
        )
        val groups = project(input(events)).groups
        assertEquals(listOf(1, 1, 1, 1, 1), groups.map { it.activities.size })
        assertEquals(listOf("Web search", "Source reading"), groups.take(2).map { it.title })
        assertEquals("Code changes", groups[3].title)
        assertEquals("Reading a web page · example.org", groups[1].activities.last().text)
        assertFalse(groups.toString().contains("private question"))
    }

    @Test fun searchingAndReadingAlternateAsSeparateTasks() {
        val events = listOf("web_search", "read_url", "read_url", "web_search", "read_url").mapIndexed { index, tool -> event(index + 1, tool, """{"url":"https://example.org/$index"}""") }
        val groups = project(input(events)).groups
        assertEquals(listOf("Web search", "Source reading", "Web search, part 2", "Source reading, part 2"), groups.map { it.title })
        assertEquals(listOf(1, 2, 1, 1), groups.map { it.activities.size })
    }

    @Test fun supportingStepsJoinTheOpenTaskAndNeverRenameIt() {
        val events = listOf(event(1, "web_search"), event(2, "current_date"), event(3, "memory_recall"), event(4, "web_search"))
        val group = project(input(events)).groups.single()
        assertEquals(4, group.activities.size)
        assertEquals(PreviewObjective.RESEARCH, group.operation.objective)
    }

    @Test fun aPublishedFindingClosesTheMilestoneAndItsSummaryStaysWithThatTask() {
        val events = investigation
        val timeline = events.take(3).map { tool(it.sequence) } +
            finding("The login check fails on every run. The missing certificate causes the failure.") +
            events.drop(3).map { tool(it.sequence) }
        val groups = project(input(events, timeline)).groups
        assertEquals(2, groups.size)
        assertEquals("The login check fails on every run. The missing certificate causes the failure.", groups.first().summary?.text)
        assertNull(groups.last().summary)
        assertEquals(4, groups.first().activities.size)
    }

    @Test fun anAutomaticFindingDoesNotSplitTheSameObjective() {
        val timeline = listOf(tool(2), finding("The issue list has two open reports. Both mention the same screen.", modelAuthored = false), tool(3), tool(4))
        val events = investigation.slice(1..3)
        assertEquals(1, project(input(events, timeline)).groups.size)
        // The same finding does end the task when the work turns to something else.
        val turned = listOf(tool(2), finding("The issue list has two open reports. Both mention the same screen.", modelAuthored = false), tool(6))
        assertEquals(2, project(input(listOf(investigation[1], event(6, "github_ci", """{"action":"logs","job_id":77}""")), turned)).groups.size)
    }

    @Test fun aRunningStepIsTheHeadlineAndThinkingShowsBetweenSteps() {
        val running = event(6, "github_issue", """{"issue_number":16}""", ToolEventStatus.RUNNING)
        val live = project(input(investigation + running, active = true)).groups.single()
        assertTrue(live.live)
        assertEquals(live.activities.last().text, live.headline)
        assertTrue(live.headline, live.headline.contains("16"))
        assertEquals(live.activities.last().operation, live.activeOperation)
        val between = project(input(investigation, investigation.map { tool(it.sequence) } + thinking(), active = true)).groups.single()
        assertEquals("Thinking", between.headline)
        assertEquals(live.id, between.id)
        assertFalse(between.toString().contains("PRIVATE REASONING"))
    }

    @Test fun aNewRunStartsWithThinkingAndKeepsThatRowWhenTheFirstStepArrives() {
        val projector = PreviewTaskProjector()
        val waiting = projector.project(input(active = true)).groups.single()
        assertEquals("Thinking", waiting.headline)
        assertFalse(waiting.expandable)
        val started = projector.project(input(listOf(event(1, "web_search", status = ToolEventStatus.RUNNING)), active = true)).groups.single()
        assertEquals(waiting.id, started.id)
        assertEquals("Searching the web", started.headline)
        // Without a tool or a finding there is nothing to keep once the answer is there.
        assertTrue(projector.project(input(timeline = listOf(thinking(), answer("Hello.")))).groups.isEmpty())
    }

    @Test fun identitiesStayTheSameWhileEventsArriveOneByOne() {
        val timeline = listOf(tool(1), tool(2), finding("The first check failed. The second one passed."), tool(3), tool(4), tool(5))
        val projector = PreviewTaskProjector()
        val seen = linkedMapOf<String, String>()
        for (count in 1..timeline.size) {
            val groups = projector.project(input(investigation.take(5), timeline.take(count), active = true).copy(toolEvents = investigation.filter { event -> timeline.take(count).any { it.toolSequence == event.sequence } })).groups
            groups.forEach { group ->
                group.activities.forEach { activity ->
                    assertEquals("${activity.id} moved to another task", seen.getOrPut(activity.id) { group.id }, group.id)
                }
            }
        }
        assertEquals(6, seen.size)
    }

    @Test fun replaysAndLateEventsDoNotAddStepsButSeparateAttemptsDo() {
        val first = event(1, "web_search", status = ToolEventStatus.RUNNING, call = "a")
        val replay = event(2, "web_search", call = "a", started = 101)
        val again = event(3, "web_search", call = "b")
        val groups = project(input(listOf(again, replay, first), listOf(tool(1), tool(3)))).groups
        assertEquals(listOf("tool:a", "tool:b"), groups.single().activities.map { it.id })
        assertEquals(PreviewTaskState.COMPLETED, groups.single().activities.first().state)
        // Some providers number calls again in every round.
        val reused = listOf(event(1, "web_search", """{"query":"one"}""", call = "call_0"), event(2, "web_search", """{"query":"two"}""", call = "call_0"))
        assertEquals(2, project(input(reused)).groups.single().activities.map { it.id }.distinct().size)
    }

    @Test fun aRetryKeepsTheFailureAndTheTaskCompletesOnlyWhenItWorked() {
        val failed = event(1, "read_url", """{"url":"https://example.org"}""", ToolEventStatus.FAILED, isError = true, error = "NETWORK_TIMEOUT")
        val retrying = event(2, "read_url", """{"url":"https://example.org"}""", ToolEventStatus.RUNNING)
        val live = project(input(listOf(failed, retrying), active = true)).groups.single()
        assertEquals(PreviewTaskState.RETRYING, live.state)
        assertEquals("Retrying · Reading a web page · example.org", live.headline)
        val worked = project(input(listOf(failed, retrying.copy(status = ToolEventStatus.COMPLETED, completedAt = 105)))).groups.single()
        assertEquals(PreviewTaskState.COMPLETED, worked.state)
        assertEquals(listOf(PreviewTaskState.FAILED, PreviewTaskState.COMPLETED), worked.activities.map { it.state })
        assertTrue(worked.activities.first().recovered)
        assertEquals(2, worked.activities.last().attempt)
        assertEquals("The source did not answer in time.", worked.activities.first().detail)
    }

    @Test fun failedStoppedAndInterruptedWorkIsNeverShownAsCompleted() {
        val failure = event(1, "web_search", status = ToolEventStatus.FAILED, isError = true)
        assertEquals(PreviewTaskState.FAILED, project(input(listOf(failure))).groups.single().state)
        assertEquals("Web search did not finish", project(input(listOf(failure))).groups.single().title)
        assertEquals(PreviewTaskState.PARTIALLY_COMPLETED, project(input(listOf(failure, event(2, "web_search", """{"query":"another question"}""")))).groups.single().state)
        // The database can still say RUNNING after the app stopped.
        val abandoned = event(1, "web_search", status = ToolEventStatus.RUNNING)
        assertEquals(PreviewTaskState.INTERRUPTED, project(input(listOf(abandoned))).groups.single().state)
        val stopped = event(1, "web_search", status = ToolEventStatus.FAILED, isError = true, error = ToolEventError.INTERRUPTED_APP_STOPPED)
        assertEquals(PreviewTaskState.INTERRUPTED, project(input(listOf(stopped))).groups.single().state)
        for ((status, state) in mapOf(
            AgentRunStatus.INTERRUPTED to PreviewTaskState.INTERRUPTED,
            AgentRunStatus.CANCELED to PreviewTaskState.CANCELLED,
            AgentRunStatus.PARTIAL to PreviewTaskState.PARTIALLY_COMPLETED,
            AgentRunStatus.FAILED to PreviewTaskState.PARTIALLY_COMPLETED,
            AgentRunStatus.RUNNING to PreviewTaskState.INTERRUPTED,
            AgentRunStatus.WAITING_FOR_APPROVAL to PreviewTaskState.PAUSED
        )) {
            val group = project(input(investigation, status = status)).groups.single()
            assertEquals(status, state, group.state)
            assertFalse(status, group.live)
        }
    }

    @Test fun anEarlierTaskKeepsItsOwnOutcomeWhenTheRunStopsLater() {
        val events = listOf(event(1, "web_search"), event(2, "github_read"))
        val groups = project(input(events, status = AgentRunStatus.INTERRUPTED)).groups
        assertEquals(listOf(PreviewTaskState.COMPLETED, PreviewTaskState.INTERRUPTED), groups.map { it.state })
    }

    @Test fun concurrentWorkKeepsEveryTaskOpenUntilItsOwnStepsEnd() {
        val events = listOf(
            event(1, "web_search", status = ToolEventStatus.RUNNING),
            event(2, "web_search", status = ToolEventStatus.RUNNING),
            event(3, "github_read", status = ToolEventStatus.RUNNING)
        )
        val live = project(input(events, active = true)).groups
        assertEquals(listOf(true, true), live.map { it.live })
        val oneLeft = project(input(listOf(events[0].copy(status = ToolEventStatus.COMPLETED, completedAt = 104), events[1], events[2]), active = true)).groups
        assertEquals("One of two searches is still running", PreviewTaskState.ACTIVE, oneLeft.first().state)
        val researchDone = project(input(events.take(2).map { it.copy(status = ToolEventStatus.COMPLETED, completedAt = 104) } + events[2], active = true)).groups
        assertEquals(listOf(PreviewTaskState.COMPLETED, PreviewTaskState.ACTIVE), researchDone.map { it.state })
    }

    @Test fun delegatedToolsKeepTheirOwnTaskAndNeverExposeTheOtherModelsText() {
        val timeline = listOf(
            tool(1),
            tool(2, delegated = true),
            AssistantTimelineItem(AssistantTimelineItemType.NOTICE, "PRIVATE DELEGATED REPLY", progressCheckpoint = true, modelAuthored = true, delegationInvocationId = "d", delegationProfile = "Helper"),
            tool(3)
        )
        val events = listOf(event(1, "web_search"), event(2, "read_url"), event(3, "web_search"))
        val groups = project(input(events, timeline)).groups
        assertEquals(2, groups.size)
        assertEquals("Delegated model: source reading", groups.last().title)
        assertFalse(groups.toString().contains("PRIVATE DELEGATED REPLY"))
    }

    @Test fun queuedRequestsNeverShareSteps() {
        val events = listOf(event(1, "web_search"), event(1, "github_read", run = "run-2"))
        val first = project(input(events, listOf(tool(1)))).groups.single()
        val second = PreviewTaskProjector().project(input(events, listOf(tool(1))).copy(runId = "run-2")).groups.single()
        assertEquals(PreviewObjective.RESEARCH, first.operation.objective)
        assertEquals(PreviewObjective.REPOSITORY, second.operation.objective)
        assertNotEquals(first.id, second.id)
    }

    @Test fun typedWaitsReplaceTheHeadlineAndNothingElseCallsWorkStalled() {
        val wait = requireNotNull(PreviewTaskProjector.wait(AgentRunStatus.WAITING_PROVIDER_LIMIT, ProviderWaitKind.GATEWAY_CAPABILITY, "14:05"))
        val waiting = project(input(investigation, active = true, status = AgentRunStatus.WAITING_PROVIDER_LIMIT).copy(wait = wait)).groups.single()
        assertEquals(PreviewTaskState.WAITING, waiting.state)
        assertEquals("Reconnecting to Gateway · next try at 14:05", waiting.headline)
        assertTrue(waiting.live)
        // The remote job may continue, but this phone is not working on it.
        val remote = PreviewTaskProjector.wait(AgentRunStatus.WAITING_REMOTE_JOB, null)
        val idle = project(input(investigation, status = AgentRunStatus.WAITING_REMOTE_JOB).copy(wait = remote)).groups.single()
        assertEquals("Waiting for the remote job", idle.headline)
        assertFalse(idle.live)
        assertNull(PreviewTaskProjector.wait(AgentRunStatus.RUNNING, null))
        assertEquals("Queued", project(input(active = true, status = AgentRunStatus.QUEUED)).groups.single().headline)
    }

    @Test fun aSavedWaitAfterAFindingKeepsTheFinishedTaskAndItsIdentityWhenItResumes() {
        val timeline = investigation.take(2).map { tool(it.sequence) } + finding("The first report is a duplicate. The second report is new.")
        val wait = PreviewTaskProjector.wait(AgentRunStatus.WAITING_PROVIDER_LIMIT, ProviderWaitKind.PROVIDER)
        val paused = project(input(investigation.take(2), timeline, status = AgentRunStatus.WAITING_PROVIDER_LIMIT).copy(wait = wait)).groups
        assertEquals(listOf(PreviewTaskState.COMPLETED, PreviewTaskState.WAITING), paused.map { it.state })
        assertEquals("The first report is a duplicate. The second report is new.", paused.first().summary?.text)
        assertEquals(wait?.text, paused.last().headline)
        val resumed = project(input(investigation.take(3), timeline + tool(3), active = true)).groups
        assertEquals(paused.map { it.id }, resumed.map { it.id })
        assertEquals(paused.first().summary, resumed.first().summary)
    }

    @Test fun reconnectingReusesTheSameTasksAndTheSameSummary() {
        val timeline = investigation.map { tool(it.sequence) } + finding("Two jobs failed on the same step. The certificate expired yesterday.")
        val projector = PreviewTaskProjector()
        val before = projector.project(input(investigation, timeline))
        val replayed = investigation + investigation.map { it.copy(eventId = "replay-${it.eventId}", sequence = it.sequence + 100) }
        val after = projector.project(input(replayed, timeline + timeline.last()))
        assertEquals(before.groups.map { it.id }, after.groups.map { it.id })
        assertEquals(before.groups.single().activities.map { it.id }, after.groups.single().activities.map { it.id })
        assertEquals(before.groups.single().summary, after.groups.single().summary)
        // A new process builds the identical feed from the saved records alone.
        assertEquals(before, PreviewTaskProjector().project(input(investigation, timeline)))
    }

    @Test fun observationsExplainTheirStepAndToolCountsAreLeftOut() {
        val timeline = listOf(
            tool(1),
            notice("Repository status is ready to review"),
            notice("Located main at 1a2b3c4d"),
            notice("Located main at 1a2b3c4d."),
            notice("Default branch is protected"),
            tool(2),
            notice("Operations: 2/5 complete"),
            notice("10 tool calls finished. Recent work: github issue."),
            notice("Checks: 1/9 complete"),
            notice("Checks: 4/9 complete"),
            notice("Restored 3 saved results. Checking the remaining requirements.")
        )
        val group = project(input(investigation.take(2), timeline)).groups.single()
        assertEquals("Located main at 1a2b3c4d\nDefault branch is protected", group.activities.first().detail)
        assertEquals(listOf("Checks: 4/9 complete"), group.activities.map { it.text }.filter { it.startsWith("Checks") })
        assertTrue(group.activities.any { it.operation == PreviewOperation.CACHE_RETRIEVAL })
        assertFalse(group.activities.any { it.text.startsWith("Operations") || it.text.contains("tool calls finished") })
    }

    @Test fun ordinaryChatsIgnoreDiagnosticNotices() {
        val timeline = listOf(notice("Instant · tool allowance 2"), notice("Preparing the response and checking the available context."), tool(1))
        val group = project(input(listOf(event(1, "web_search")), timeline).copy(stepNotices = false)).groups.single()
        assertEquals(listOf("Searching the web"), group.activities.map { it.text })
    }

    @Test fun ordinaryChatsShowPasswordsThatBelongToTheContent() {
        val projector = PreviewTaskProjector()
        val timeline = listOf(tool(1), finding("The request used Bearer example-token-value for access. The server accepted it yesterday."))
        val input = input(listOf(event(1, "github_read", """{"path":"src/App.kt"}""")), timeline)
        assertFalse("An unknown setting counts as private", projector.project(input).toString().contains("example-token-value"))
        assertTrue(projector.project(input.copy(privateChat = false)).toString().contains("Bearer example-token-value"))
        assertFalse("The same rows stay hidden in a private chat", projector.project(input.copy(privateChat = true)).toString().contains("example-token-value"))

        val signIn = "ghs_" + "a".repeat(36)
        val own = project(input(listOf(event(1, "github_read")), listOf(tool(1), finding("The relay answered with $signIn today. It was refused."))).copy(privateChat = false))
        assertFalse("A sign-in of the app is never content", own.toString().contains(signIn))
    }

    @Test fun credentialsAndProtectedValuesNeverReachAnyVisibleFieldOfAPrivateChat() {
        val secret = "ghp_" + "a".repeat(36)
        val timeline = listOf(tool(1), finding("The request used Bearer $secret for access. Marisol Vega approved the change yesterday."))
        val events = listOf(event(1, "github_read", """{"path":"src/$secret/App.kt"}"""))
        val feed = project(input(events, timeline).copy(privateValues = listOf("Marisol Vega"), privateChat = true))
        assertFalse(feed.toString().contains(secret))
        assertFalse(feed.toString().contains("Marisol Vega"))
        assertFalse(feed.toString().contains("PRIVATE TOOL RESULT"))
    }

    @Test fun reasoningDiagnosticsAndDelegatedNotesNeverBecomePreviews() {
        val hidden = listOf(
            notice("[telemetry] provider=private-host latency=20"),
            notice("Context estimate: 3464 prompt tokens"),
            finding("<think>PRIVATE REASONING about the user</think>"),
            finding("The worker disagreed with the plan. It kept private notes.").copy(delegationProfile = "Private profile"),
            notice("A failure with private details").copy(runError = "HTTP 401 at private-host"),
            AssistantTimelineItem(AssistantTimelineItemType.NOTICE, "An internal note that was never published", progressCheckpoint = false),
            thinking()
        )
        val feed = project(input(listOf(event(1, "web_search")), listOf(tool(1)) + hidden))
        assertEquals(listOf("Searching the web"), feed.groups.flatMap { it.activities }.map { it.text })
        assertEquals(null, feed.groups.single().summary)
        listOf("telemetry", "private", "REASONING", "3464", "internal note").forEach { assertFalse(it, feed.toString().contains(it, ignoreCase = true)) }
    }

    @Test fun fileNamesThatDifferOnlyInCaseStaySeparateSteps() {
        val events = listOf(event(1, "github_read", """{"path":"docs/README.md"}"""), event(2, "github_read", """{"path":"docs/readme.md"}"""))
        val group = project(input(events)).groups.single()
        assertEquals(2, group.activities.size)
        assertEquals(2, group.activities.map { it.text }.toSet().size)
        assertEquals("Neither is a second attempt at the other", listOf(1, 1), group.activities.map { it.attempt })
    }

    @Test fun aHistoryWithoutTimelineMarkersStillShowsItsRecordedTools() {
        val group = project(input(investigation, timeline = emptyList())).groups.single()
        assertEquals(5, group.activities.size)
    }

    @Test fun repeatedObjectivesAreNumbered() {
        val timeline = listOf(tool(2), finding("The first report is a duplicate. The second report is new."), tool(3), finding("The new report affects sign-in. A fix is already open."), tool(4))
        val titles = project(input(investigation.slice(1..3), timeline)).groups.map { it.title }
        assertEquals(titles.distinct(), titles)
    }

    @Test fun longHistoriesStayFastBecauseSettledStepsAreNotResolvedAgain() {
        val events = (1..2000).map { event(it, if (it % 3 == 0) "read_url" else "web_search", """{"url":"https://example.org/$it"}""") }
        val timeline = events.map { tool(it.sequence) }
        val projector = PreviewTaskProjector()
        assertEquals(2000, projector.project(input(events, timeline, active = true)).groups.sumOf { it.activities.size })
        repeat(20) { projector.project(input(events, timeline + thinking(), active = true)) }
        val started = System.nanoTime()
        repeat(20) { projector.project(input(events, timeline + thinking(), active = true)) }
        val average = (System.nanoTime() - started) / 20 / 1_000_000.0
        println("PREVIEW_PROJECTION_2000_STEPS_MS=$average")
        assertTrue("A warm update of 2,000 steps took $average ms", average < 60)
    }
}
