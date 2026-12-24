package dev.chungjungsoo.gptmobile.util

import dev.chungjungsoo.gptmobile.data.database.entity.ACTIVE_REVISION_LATEST
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.dto.ApiState
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiStateFlowExtensionsTest {
    @Test fun rejectedRequestDetailsSurviveFailureWithoutBecomingAnswerOrProgressText() = runBlocking {
        val observation = dev.chungjungsoo.gptmobile.data.context.ExecutionRequestDetails(
            invocationId = "physical-1", role = "primary", physicalRound = 2, contextTokens = 8192, outputTokens = 256,
            configuredOutputTokens = 16384, toolMode = dev.chungjungsoo.gptmobile.data.context.ToolExecutionMode.PROMPT_BRIDGE,
            admitted = false, blocker = "CONTEXT_CAPACITY_EXCEEDED"
        )
        var answer = ""
        var timeline = emptyList<AssistantTimelineItem>()
        val notices = mutableListOf<String>()
        flowOf(ApiState.Notice("", executionRequest = observation), ApiState.Error("Context full", errorCode = "CONTEXT_CAPACITY_EXCEEDED"))
            .collectApiStateUpdates(
                onUpdate = { text, _, items ->
                    answer = text
                    timeline = items
                },
                onNotice = { message, _ -> notices += message }
            )
        assertEquals(observation, timeline.single { it.executionRequest != null }.executionRequest)
        assertTrue(answer.isEmpty())
        assertTrue(notices.isEmpty())
    }

    @Test fun privacyEvidenceSurvivesBufferedChunksWithoutClaimingUnprotectedDuplicates() = runBlocking {
        var content = ""
        var timeline = emptyList<AssistantTimelineItem>()
        val alice = "Alice"
        val proof = dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectionReceipt.create(
            alice,
            listOf(dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectedRange(0, alice.length))
        )
        flowOf(ApiState.Success(alice, privacyProtection = proof), ApiState.Success(" / Alice"), ApiState.Done)
            .collectApiStateUpdates(onUpdate = { text, _, items ->
                content = text
                timeline = items
            })
        val receipt = requireNotNull(timeline.single { it.privacyProtection != null }.privacyProtection)
        assertTrue(receipt.validFor(content))
        assertEquals(listOf(dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectedRange(0, 5)), receipt.ranges)
        assertTrue(receipt.protectedValues(content).isEmpty())
    }

    @Test fun privacyEvidenceUsesFinalUtf16OffsetsAndIgnoresStaleReceipts() = runBlocking {
        var content = ""
        var timeline = emptyList<AssistantTimelineItem>()
        val alice = "Alice"
        val proof = dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectionReceipt.create(
            alice,
            listOf(dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectedRange(0, alice.length))
        )
        flowOf(ApiState.Success("👋 "), ApiState.Success(alice, privacyProtection = proof), ApiState.Success(" wrong", privacyProtection = proof), ApiState.Done)
            .collectApiStateUpdates(onUpdate = { text, _, items ->
                content = text
                timeline = items
            })
        val receipt = requireNotNull(timeline.single { it.privacyProtection != null }.privacyProtection)
        assertTrue(receipt.validFor(content))
        assertEquals(listOf(dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectedRange(3, 8)), receipt.ranges)
        assertEquals(listOf(alice), receipt.protectedValues(content))
    }

    @Test fun replacingAnAnswerClearsItsPrivacyProofEvenWhenTextIsIdentical() = runBlocking {
        var timeline = emptyList<AssistantTimelineItem>()
        val alice = "Alice"
        val proof = dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectionReceipt.create(
            alice,
            listOf(dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectedRange(0, alice.length))
        )
        flowOf(ApiState.Success(alice, privacyProtection = proof), ApiState.GitHubRoundStarted, ApiState.Success(alice), ApiState.Done)
            .collectApiStateUpdates(onUpdate = { _, _, items -> timeline = items })
        assertFalse(timeline.any { it.privacyProtection != null })
    }

    @Test fun partialTerminalRetiresComposingNoticeButKeepsFactsAndTheReport() = runBlocking {
        var answer = ""
        var timeline = emptyList<AssistantTimelineItem>()
        val result = flowOf(
            ApiState.GitHubRoundStarted,
            ApiState.ActivitySummary("The returned checks are still running."),
            ApiState.ProgressCheckpoint("Checks: 47/70 verified"),
            ApiState.ProgressCheckpoint("Putting the response together."),
            ApiState.ProgressCheckpoint("Waiting for approval before committing."),
            ApiState.Success("## Results\n\nRequired checks remain blocked."),
            ApiState.Error("Integration is partial", errorCode = "GITHUB_TASK_INCOMPLETE")
        ).collectApiStateUpdates(onUpdate = { text, _, items ->
            answer = text
            timeline = items
        })
        assertTrue(result is ApiStateFlowOutcome.Failed)
        assertEquals("## Results\n\nRequired checks remain blocked.", answer)
        assertFalse(timeline.any { it.content == "Putting the response together." })
        assertTrue(timeline.any { it.content == "Checks: 47/70 verified" })
        assertTrue(timeline.any { it.content == "Waiting for approval before committing." })
        assertTrue(timeline.any { it.statusSummary })
    }

    @Test fun unchangedCounterCanReactivateAfterAnotherActivityWithoutDuplicatingItsRow() = runBlocking {
        var timeline = emptyList<AssistantTimelineItem>()
        flowOf(
            ApiState.GitHubRoundStarted,
            ApiState.ProgressCheckpoint("Checks: 3/8 verified"),
            ApiState.ProgressCheckpoint("Reading source files"),
            ApiState.ProgressCheckpoint("Checks: 3/8 verified"),
            ApiState.Error("Interrupted")
        ).collectApiStateUpdates(onUpdate = { _, _, items -> timeline = items })
        val counter = timeline.single { it.content.startsWith("Checks:") }
        val activity = timeline.single { it.content == "Reading source files" }
        assertTrue(requireNotNull(counter.progressSequence) > requireNotNull(activity.progressSequence))
        assertTrue(timeline.indexOf(counter) < timeline.indexOf(activity))
    }

    @Test fun previewCanReactivateAfterACounterThatWasUpdatedInItsOriginalSlot() = runBlocking {
        var timeline = emptyList<AssistantTimelineItem>()
        flowOf(
            ApiState.GitHubRoundStarted,
            ApiState.ProgressCheckpoint("Checks: 2/8 verified"),
            ApiState.ProgressCheckpoint("Reading source files"),
            ApiState.ProgressCheckpoint("Checks: 3/8 verified"),
            ApiState.ProgressCheckpoint("Reading source files"),
            ApiState.Error("Interrupted")
        ).collectApiStateUpdates(onUpdate = { _, _, items -> timeline = items })
        val previews = timeline.filter { it.content == "Reading source files" }
        val counter = timeline.single { it.content.startsWith("Checks:") }
        assertEquals(2, previews.size)
        assertTrue(requireNotNull(previews.last().progressSequence) > requireNotNull(counter.progressSequence))
        assertTrue(requireNotNull(previews.first().progressSequence) < requireNotNull(counter.progressSequence))
    }

    @Test fun unverifiedResponseObservationClearsGatewayProofAcrossProviderRounds() = runBlocking {
        val gateway = dev.chungjungsoo.gptmobile.data.database.entity.ResponseSource(dev.chungjungsoo.gptmobile.data.database.entity.ResponseTransport.GATEWAY, profileUid = "same-profile", modelId = "same-model", gatewayVerified = true)
        val unknown = dev.chungjungsoo.gptmobile.data.database.entity.ResponseSource(profileUid = "same-profile", modelId = "same-model")
        var timeline = emptyList<AssistantTimelineItem>()
        var content = ""
        val result = flowOf(
            ApiState.GitHubRoundStarted,
            ApiState.ResponseSourceCaptured(gateway),
            ApiState.Success("Verified first response"),
            ApiState.GitHubRoundStarted,
            ApiState.ResponseSourceCaptured(unknown),
            ApiState.Success("Unverified next response"),
            ApiState.TokenUsage(1, 2, 3),
            ApiState.Error("Interrupted after the second response")
        ).collectApiStateUpdates(onUpdate = { text, _, items ->
            content = text
            timeline = items
        })
        assertTrue(result is ApiStateFlowOutcome.Failed)
        assertEquals("Unverified next response", content)
        val prior = timeline.single { it.progressCheckpoint && it.content == "Verified first response" }
        assertEquals(gateway, prior.responseSource)
        assertTrue(prior.responseSource!!.gatewayVerified)
        val current = timeline.single { it.type == AssistantTimelineItemType.TEXT }
        assertEquals(unknown, current.responseSource)
        assertFalse(current.responseSource!!.gatewayVerified)
        assertEquals(unknown, timeline.last { it.generation != null }.generation?.responseSource)
    }

    @Test fun unverifiedResponseObservationFlushesEarlierVerifiedTextWithoutReclassifyingIt() = runBlocking {
        val gateway = dev.chungjungsoo.gptmobile.data.database.entity.ResponseSource(dev.chungjungsoo.gptmobile.data.database.entity.ResponseTransport.GATEWAY, profileUid = "same-profile", gatewayVerified = true)
        val unknown = dev.chungjungsoo.gptmobile.data.database.entity.ResponseSource(profileUid = "same-profile")
        var timeline = emptyList<AssistantTimelineItem>()
        val result = flowOf(
            ApiState.ResponseSourceCaptured(gateway),
            ApiState.Success("Verified prefix. "),
            ApiState.ResponseSourceCaptured(unknown),
            ApiState.Success("Unverified continuation."),
            ApiState.Done
        ).collectApiStateUpdates(onUpdate = { _, _, items -> timeline = items })
        assertEquals(ApiStateFlowOutcome.Completed, result)
        val text = timeline.filter { it.type == AssistantTimelineItemType.TEXT }
        assertEquals(listOf("Verified prefix. ", "Unverified continuation."), text.map { it.content })
        assertEquals(listOf(gateway, unknown), text.map { it.responseSource })
        assertEquals(listOf(true, false), text.map { it.responseSource!!.gatewayVerified })
    }

    @Test fun sourceReceiptsPreserveMixedTransportAndTerminalTail() = runBlocking {
        val gateway = dev.chungjungsoo.gptmobile.data.database.entity.ResponseSource(dev.chungjungsoo.gptmobile.data.database.entity.ResponseTransport.GATEWAY, profileUid = "gateway-profile")
        val direct = dev.chungjungsoo.gptmobile.data.database.entity.ResponseSource(dev.chungjungsoo.gptmobile.data.database.entity.ResponseTransport.DIRECT, profileUid = "direct-profile")
        var timeline = emptyList<AssistantTimelineItem>()
        var content = ""
        flowOf(
            ApiState.ResponseSourceCaptured(gateway),
            ApiState.Success("gateway "),
            ApiState.ResponseSourceCaptured(direct),
            ApiState.Success("direct tail"),
            ApiState.TokenUsage(1, 2, 3),
            ApiState.Error("interrupted")
        ).collectApiStateUpdates(onUpdate = { text, _, items ->
            content = text
            timeline = items
        })
        assertEquals("gateway direct tail", content)
        assertEquals(listOf(gateway, direct), timeline.filter { it.type == AssistantTimelineItemType.TEXT }.map { it.responseSource })
        assertEquals(direct, timeline.last { it.generation != null }.generation?.responseSource)
    }

    @Test fun recoveredPrefixKeepsItsOriginalSourceWhenContinuationChangesTransport() = runBlocking {
        val gateway = dev.chungjungsoo.gptmobile.data.database.entity.ResponseSource(dev.chungjungsoo.gptmobile.data.database.entity.ResponseTransport.GATEWAY)
        val direct = dev.chungjungsoo.gptmobile.data.database.entity.ResponseSource(dev.chungjungsoo.gptmobile.data.database.entity.ResponseTransport.DIRECT)
        val restored = listOf(AssistantTimelineItem(AssistantTimelineItemType.TEXT, "saved prefix", responseSource = gateway))
        var timeline = emptyList<AssistantTimelineItem>()
        flowOf(ApiState.ResponseSourceCaptured(direct), ApiState.Success("saved "), ApiState.Success("prefix new tail"), ApiState.Done)
            .collectApiStateUpdates(onUpdate = { _, _, items -> timeline = items }, restoredTimeline = restored)
        val text = timeline.filter { it.type == AssistantTimelineItemType.TEXT }
        assertEquals(listOf("saved prefix", " new tail"), text.map { it.content })
        assertEquals(listOf(gateway, direct), text.map { it.responseSource })
    }

    @Test fun githubCountersUpdateOnePersistedRowWithoutGrowingTheTimeline() = runBlocking {
        var timeline = emptyList<AssistantTimelineItem>()
        flowOf(
            ApiState.GitHubRoundStarted,
            ApiState.ProgressCheckpoint("Checks: 1/8 complete. Reading files."),
            ApiState.ProgressCheckpoint("Reading a file."),
            ApiState.ProgressCheckpoint("Checks: 3/8 complete; 1 failed. Checking jobs."),
            ApiState.Error("Interrupted")
        ).collectApiStateUpdates(onUpdate = { _, _, items -> timeline = items })
        val counters = timeline.filter { it.content.startsWith("Checks:") }
        assertEquals(1, counters.size)
        assertEquals("github-check-counts", counters.single().progressId)
        assertTrue(counters.single().content.startsWith("Checks: 3/8"))
        val betweenUpdates = timeline.single { it.content == "Reading a file." }
        assertTrue(timeline.indexOf(counters.single()) < timeline.indexOf(betweenUpdates))
        assertTrue(requireNotNull(counters.single().progressSequence) > requireNotNull(betweenUpdates.progressSequence))
    }

    @Test fun duplicatePreviewsAreSuppressedAcrossSummariesAndCheckpointEvents() = runBlocking {
        var timeline = emptyList<AssistantTimelineItem>()
        flowOf(
            ApiState.GitHubRoundStarted,
            ApiState.ActivitySummary("Locating the implementation.", preview = "Reading the source files."),
            ApiState.ProgressCheckpoint("  Reading   the source files... "),
            ApiState.ActivitySummary("Comparing dependencies.", preview = "Reading the source files."),
            ApiState.ProgressCheckpoint("Inspecting the build results."),
            ApiState.ProgressCheckpoint("Reading the source files."),
            ApiState.Error("Interrupted")
        ).collectApiStateUpdates(onUpdate = { _, _, items -> timeline = items })
        assertEquals(listOf("Reading the source files.", "Inspecting the build results.", "Reading the source files."), timeline.filter { it.progressCheckpoint && !it.statusSummary }.map { it.content })
        assertEquals(2, timeline.count { it.statusSummary })
    }

    @Test fun githubActivitySuppressesUnchangedSummariesWithoutReplacingEarlierUpdates() = runBlocking {
        var timeline = emptyList<AssistantTimelineItem>()
        flowOf(
            ApiState.GitHubRoundStarted,
            ApiState.ActivitySummary("Reading the repository."),
            ApiState.ActivitySummary("Reviewing the results."),
            ApiState.ActivitySummary("Reviewing the results."),
            ApiState.Error("Interrupted")
        ).collectApiStateUpdates(onUpdate = { _, _, items -> timeline = items })
        assertEquals(listOf("Reading the repository.", "Reviewing the results."), timeline.filter { it.progressCheckpoint }.map { it.content })
        assertTrue(timeline.filter { it.progressCheckpoint }.all { it.statusSummary })
        assertEquals(2, timeline.filter { it.progressCheckpoint }.mapNotNull { it.progressId }.distinct().size)
    }

    @Test fun theOpeningAndSummariesAreSavedOnceAndLaterProgressLeavesThemAlone() = runBlocking {
        var timeline = emptyList<AssistantTimelineItem>()
        val opening = ApiState.ProgressCheckpoint("Starting on “Compare phones”", progressId = "preview:opening")
        val summary = ApiState.ProgressCheckpoint("Two phones fit.", modelAuthored = true, progressId = "preview:summary:3")
        flowOf(opening, opening, summary, summary, ApiState.ProgressCheckpoint(" One more is on sale.", modelAuthored = true), ApiState.Success("Answer"), ApiState.Done)
            .collectApiStateUpdates(onUpdate = { _, _, items -> timeline = items })
        assertEquals(listOf(opening.text), timeline.filter { it.progressId == opening.progressId }.map { it.content })
        assertEquals(listOf(summary.text), timeline.filter { it.progressId == summary.progressId }.map { it.content })
        assertEquals("Answer", timeline.last { it.type == AssistantTimelineItemType.TEXT }.content)
    }

    @Test fun admittedAuthoredStateCyclesKeepTheirSequenceAndLineageThroughDisplay() = runBlocking {
        var timeline = emptyList<AssistantTimelineItem>()
        val open = ApiState.ActivitySummary("Issue #2440 is open.", modelAuthored = true, invocationId = "primary")
        val closed = open.copy(text = "Issue #2440 is closed.")
        flowOf(ApiState.GitHubRoundStarted, open, open, closed, open, open, ApiState.Error("Interrupted"))
            .collectApiStateUpdates(onUpdate = { _, _, items -> timeline = items })

        val summaries = timeline.filter { it.statusSummary }
        assertEquals(listOf(open.text, closed.text, open.text), summaries.map { it.content })
        assertEquals(3, summaries.mapNotNull { it.progressSequence }.distinct().size)
        assertEquals(3, summaries.mapNotNull { it.progressId }.distinct().size)
        assertTrue(summaries.all { it.outputLineage == OutputLineage(OutputOrigin.MODEL_TEXT, "primary") })
        assertEquals(summaries.map { it.content }, displayedFindings(timeline))
    }

    @Test fun identicalSummaryTextKeepsSeparateAuthorshipAndSuppressesOnlyUnchangedReplay() = runBlocking {
        var timeline = emptyList<AssistantTimelineItem>()
        val first = ApiState.ActivitySummary("The issue is open.", modelAuthored = true, invocationId = "first-primary")
        val second = first.copy(invocationId = "second-primary")
        flowOf(ApiState.GitHubRoundStarted, first.copy(modelAuthored = false, invocationId = null), first, first, second, second, ApiState.Error("Interrupted"))
            .collectApiStateUpdates(onUpdate = { _, _, items -> timeline = items })

        val summaries = timeline.filter { it.statusSummary }
        assertEquals(listOf(false, true, true), summaries.map { it.modelAuthored })
        assertEquals(listOf(null, "first-primary", "second-primary"), summaries.map { it.outputLineage?.invocationId })
        assertEquals(listOf(null, OutputOrigin.MODEL_TEXT, OutputOrigin.MODEL_TEXT), summaries.map { it.outputLineage?.origin })
        assertEquals(3, summaries.mapNotNull { it.progressSequence }.distinct().size)
    }

    @Test fun admittedRecordedStateCyclesRemainVisibleWithoutModelAttribution() = runBlocking {
        var timeline = emptyList<AssistantTimelineItem>()
        val open = ApiState.ActivitySummary("Issue #2440 is open.")
        val closed = open.copy(text = "Issue #2440 is closed.")
        flowOf(ApiState.GitHubRoundStarted, open, open, closed, open, open, ApiState.Error("Interrupted"))
            .collectApiStateUpdates(onUpdate = { _, _, items -> timeline = items })

        val summaries = timeline.filter { it.statusSummary }
        assertEquals(listOf(open.text, closed.text, open.text), summaries.map { it.content })
        assertTrue(summaries.all { !it.modelAuthored && it.outputLineage == null })
        assertEquals(summaries.map { it.content }, displayedFindings(timeline))
    }

    @Test fun capturedSourcePublicationsKeepIdenticalTextAndInvocationThroughCollectorAndDisplay() = runBlocking {
        var clock = 0L
        var timeline = emptyList<AssistantTimelineItem>()
        val progress = dev.chungjungsoo.gptmobile.data.github.GitHubChatProgress("Review cancellation") { clock }
        val prose = ApiState.ActivitySummary("Reader.kt retries before recording the response. I’ll check cancellation next.", modelAuthored = true, invocationId = "same-invocation", publicationId = "upstream-placeholder")
        val original = prose.copy()
        val publications = mutableListOf<ApiState.ActivitySummary>()
        flow<ApiState> {
            emit(ApiState.GitHubRoundStarted)
            progress.tick().forEach { emit(it) }
            observeCapturedProgressSource(progress, "source-a", "a".repeat(40))
            assertEquals(null, progress.forward(prose))
            clock = 45_000
            val first = progress.tick().filterIsInstance<ApiState.ActivitySummary>().single()
            publications += first
            emit(first)
            emit(first)
            observeCapturedProgressSource(progress, "source-b", "b".repeat(40))
            assertEquals(null, progress.forward(prose))
            clock = 179_999
            assertTrue(progress.tick().none { it is ApiState.ActivitySummary })
            clock = 180_000
            val second = progress.tick().filterIsInstance<ApiState.ActivitySummary>().single()
            publications += second
            emit(second)
            emit(second)
            emit(first)
            observeCapturedProgressSource(progress, "source-b", "b".repeat(40))
            observeCapturedProgressSource(progress, "same-source-b-new-call", "b".repeat(40))
            clock = 315_000
            assertEquals(null, progress.forward(prose))
            assertEquals(null, progress.forward(prose.copy(text = "**Reader.kt** retries before recording the response. I will check cancellation next.")))
            assertEquals(null, progress.forward(first))
            assertTrue(progress.tick().none { it is ApiState.ActivitySummary })
            emit(ApiState.Error("Interrupted"))
        }.collectApiStateUpdates(onUpdate = { _, _, items -> timeline = items })

        val summaries = timeline.filter { it.statusSummary && it.modelAuthored }
        assertEquals(listOf(prose.text, prose.text), summaries.map { it.content })
        assertEquals(2, publications.mapNotNull { it.publicationId }.distinct().size)
        assertTrue(publications.all { it.publicationId != original.publicationId })
        assertEquals(original, prose)
        assertEquals(publications.map { it.publicationId }, summaries.map { it.progressId })
        assertEquals(2, summaries.mapNotNull { it.progressSequence }.distinct().size)
        assertTrue(summaries.all { it.outputLineage == OutputLineage(OutputOrigin.MODEL_TEXT, "same-invocation") })
        assertEquals(summaries.map { it.content }, displayedFindings(timeline))
    }

    @Test fun separateProgressControllersKeepDistinctPublicationsWithoutChangingTheirInput() = runBlocking {
        val prose = ApiState.ActivitySummary("Reader.kt records the response before returning.", modelAuthored = true, invocationId = "same-invocation", publicationId = "upstream-placeholder")
        val original = prose.copy()
        fun publish(id: String): ApiState.ActivitySummary {
            var clock = 0L
            val controller = dev.chungjungsoo.gptmobile.data.github.GitHubChatProgress("Review cancellation") { clock }
            controller.tick()
            observeCapturedProgressSource(controller, id, "a".repeat(40))
            assertEquals(null, controller.forward(prose))
            clock = 45_000
            return controller.tick().filterIsInstance<ApiState.ActivitySummary>().single()
        }
        val first = publish("first-controller-source")
        val second = publish("second-controller-source")
        var timeline = emptyList<AssistantTimelineItem>()
        flowOf(ApiState.GitHubRoundStarted, first, first, ApiState.GitHubRoundStarted, second, second, first, ApiState.Error("Interrupted"))
            .collectApiStateUpdates(onUpdate = { _, _, items -> timeline = items })

        val summaries = timeline.filter { it.statusSummary }
        assertEquals(listOf(prose.text, prose.text), summaries.map { it.content })
        assertEquals(2, summaries.mapNotNull { it.progressId }.distinct().size)
        assertEquals(listOf(first.publicationId, second.publicationId), summaries.map { it.progressId })
        assertTrue(listOf(first, second).all { it.publicationId != null && it.publicationId != original.publicationId })
        assertEquals(original, prose)
        assertEquals(listOf(1L, 2L), summaries.map { it.progressSequence })
        assertTrue(summaries.all { it.outputLineage == OutputLineage(OutputOrigin.MODEL_TEXT, "same-invocation") })
        assertEquals(summaries.map { it.content }, displayedFindings(timeline))
    }

    private fun observeCapturedProgressSource(progress: dev.chungjungsoo.gptmobile.data.github.GitHubChatProgress, id: String, commit: String) {
        fun json(value: String) = kotlinx.serialization.json.Json.parseToJsonElement(value) as kotlinx.serialization.json.JsonObject
        val call = dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.ToolCall(id, "github_read__connection", json("""{"owner":"sample-owner","repo":"project","path":"src/Reader.kt","commit_sha":"$commit","start_line":1,"end_line":4}"""))
        val upstream = dev.chungjungsoo.gptmobile.data.agent.AgentToolResult(
            id,
            dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Json(json("""{"commit_sha":"$commit","items":[{"path":"src/Reader.kt","start_line":1,"end_line":4,"range_complete":true,"content":"The captured source records a response."}]}""")),
            false,
            executionReceipt = json("""{"read_source":"LIVE","parent_result_successful":true,"requires_reconciliation":false,"resource_context":{"owner":"sample-owner","repo":"project"}}""")
        )
        val result = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubResultViews().present("collector-source-test", "github_read", call.name, upstream, call.arguments)
        assertTrue(progress.observeResult(call, result) != null)
        progress.observe(ApiState.GatewayProgressChanged(dev.chungjungsoo.gptmobile.data.dto.openai.response.GatewayProgress(event = "tool_completed", toolName = call.name, toolCallId = id, toolArgs = call.arguments)))
    }

    @Test fun githubSummaryAndPreviewRemainSeparateAcrossStreamingAndFailure() = runBlocking {
        var timeline = emptyList<AssistantTimelineItem>()
        flowOf(
            ApiState.GitHubRoundStarted,
            ApiState.ActivitySummary("I’ll inspect the settings screen.", preview = "Reading the relevant files."),
            ApiState.ProgressCheckpoint("Examining ", modelAuthored = true),
            ApiState.ProgressCheckpoint("the layout.", modelAuthored = true),
            ApiState.ActivitySummary("The source is available; checking the layout.", preview = "Inspecting spacing."),
            ApiState.Error("Interrupted")
        ).collectApiStateUpdates(onUpdate = { _, _, items -> timeline = items })
        val visible = timeline.filter { it.progressCheckpoint }
        assertEquals(listOf(true, false, false, true, false), visible.map { it.statusSummary })
        assertEquals("Examining the layout.", visible[2].content)
        assertEquals("Inspecting spacing.", visible.last().content)
    }

    @Test fun streamedModelProgressPreservesEarlierAutomaticActivity() = runBlocking {
        var timeline = emptyList<AssistantTimelineItem>()
        flowOf(
            ApiState.GitHubRoundStarted,
            ApiState.ActivitySummary("Reading the repository."),
            ApiState.ProgressCheckpoint("Found ", modelAuthored = true),
            ApiState.ProgressCheckpoint("the cause.", modelAuthored = true),
            ApiState.Error("Interrupted")
        ).collectApiStateUpdates(onUpdate = { _, _, items -> timeline = items })
        assertEquals(listOf("Reading the repository.", "Found the cause."), timeline.filter { it.progressCheckpoint }.map { it.content })
        assertTrue(!timeline.first { it.progressCheckpoint }.modelAuthored)
    }

    /** Findings in the order the saved run shows them, through the same engine as the chat. */
    private fun displayedFindings(timeline: List<AssistantTimelineItem>): List<String?> =
        dev.chungjungsoo.gptmobile.data.preview.PreviewTaskProjector()
            .project(dev.chungjungsoo.gptmobile.data.preview.PreviewTaskInput("run", timeline, emptyList(), active = true, stepNotices = true))
            .groups.flatMap { it.activities }.filter { it.finding }.map { it.detail }

    @Test fun githubFinalAnswerReplacesDraftsButKeepsFindingsAndToolReceipts() = runBlocking {
        var answer = ""
        var timeline = emptyList<AssistantTimelineItem>()
        val result = flowOf(
            ApiState.GitHubRoundStarted,
            ApiState.ActivitySummary("The reader drops the last page. The retry flag is ignored.", modelAuthored = true),
            ApiState.ActivitySummary("I have completed 5 repository operations. Reviewing the latest result and the next step."),
            ApiState.ProgressCheckpoint("Locating the relevant repository evidence"),
            ApiState.Success("I found the source and will edit it."),
            ApiState.ToolCall(1),
            ApiState.ProgressCheckpoint("Source inspected"),
            ApiState.GitHubRoundStarted,
            ApiState.Success("Implemented and verified the change."),
            ApiState.Done
        ).collectApiStateUpdates(onUpdate = { text, _, items ->
            answer = text
            timeline = items
        })
        assertEquals(ApiStateFlowOutcome.Completed, result)
        assertEquals("Implemented and verified the change.", answer)
        // The saved run can rebuild its finished task. The superseded draft and stage notices are gone.
        assertEquals(
            listOf("The reader drops the last page. The retry flag is ignored.", "Source inspected"),
            timeline.filter { it.progressCheckpoint || it.statusSummary }.map { it.content }
        )
        assertEquals(1, timeline.count { it.type == AssistantTimelineItemType.TOOL })
        assertEquals(answer, timeline.filter { it.type == AssistantTimelineItemType.TEXT }.joinToString("") { it.content })
    }

    @Test fun githubFailureKeepsProgressAndTheCurrentPartialAnswer() = runBlocking {
        var answer = ""
        var timeline = emptyList<AssistantTimelineItem>()
        val result = flowOf(ApiState.GitHubRoundStarted, ApiState.Success("Inspected sources"), ApiState.GitHubRoundStarted, ApiState.Success("Partial findings"), ApiState.Error("Transport interrupted"))
            .collectApiStateUpdates(onUpdate = { text, _, items ->
                answer = text
                timeline = items
            })
        assertTrue(result is ApiStateFlowOutcome.Failed)
        assertEquals("Partial findings", answer)
        assertTrue(timeline.any { it.progressCheckpoint && it.content == "Inspected sources" })
    }

    @Test fun startingContinuationKeepsTheFullPublicReportUntilReplacementArrives() = runBlocking {
        val report = "# Findings\n\n" + "The selected commit still needs approval before publication.\n".repeat(100)
        var answer = ""
        var timeline = emptyList<AssistantTimelineItem>()
        val result = flow {
            emit(ApiState.GitHubRoundStarted)
            emit(ApiState.Success(report))
            emit(ApiState.GitHubRoundStarted)
            emit(ApiState.Success("\n\n"))
            emit(ApiState.Success("<thi"))
            emit(ApiState.Success("nk>Private continuation reasoning"))
            emit(ApiState.Success("</think>"))
            emit(ApiState.ActivitySummary("I have completed 5 repository operations. Reviewing the latest result and the next step."))
            emit(ApiState.Error("Review the existing Approve & Commit card.", errorCode = "WAITING_FOR_APPROVAL", taskOutcome = "WAITING_FOR_APPROVAL"))
        }.collectApiStateUpdates(onUpdate = { text, _, items ->
            answer = text
            timeline = items
        })
        assertEquals(report, answer)
        assertEquals(report, timeline.filter { it.type == AssistantTimelineItemType.TEXT }.joinToString("") { it.content })
        assertFalse(timeline.any { it.progressCheckpoint && it.content.startsWith("# Findings") })
        assertFalse(timeline.any { it.content.contains("Private continuation reasoning") })
        assertEquals(ApiStateFlowOutcome.Failed("Review the existing Approve & Commit card.", errorCode = "WAITING_FOR_APPROVAL", taskOutcome = "WAITING_FOR_APPROVAL"), result)
    }

    @Test fun retainedReportDoesNotCertifyAnEmptyContinuationAsComplete() = runBlocking {
        var answer = ""
        val result = flowOf(ApiState.GitHubRoundStarted, ApiState.Success("Retained findings"), ApiState.GitHubRoundStarted, ApiState.Done)
            .collectApiStateUpdates(onUpdate = { text, _, _ -> answer = text })
        assertEquals("Retained findings", answer)
        assertTrue(result is ApiStateFlowOutcome.Failed)
    }

    @Test fun automaticSummaryCannotSplitStreamedPublicExplanation() = runBlocking {
        var timeline = emptyList<AssistantTimelineItem>()
        flowOf(
            ApiState.GitHubRoundStarted,
            ApiState.ProgressCheckpoint("The failing check is ", modelAuthored = true),
            ApiState.ActivitySummary("I have completed 5 repository operations. Reviewing the latest result."),
            ApiState.ProgressCheckpoint("Kotlin compilation. Approval is still required before publishing.", modelAuthored = true),
            ApiState.Error("Waiting for approval", errorCode = "WAITING_FOR_APPROVAL")
        ).collectApiStateUpdates(onUpdate = { _, _, items -> timeline = items })
        assertEquals("The failing check is Kotlin compilation. Approval is still required before publishing.", timeline.single { it.progressCheckpoint && it.modelAuthored }.content)
        assertEquals(1, timeline.count { it.statusSummary && !it.modelAuthored })
    }

    @Test fun replacementAnswerKeepsItsBufferedFormattingAndReasoningStaysOutOfItsProjection() = runBlocking {
        val prefix = "\n\n<think>Private continuation reasoning</think>\n\n"
        var answer = ""
        val result = flowOf(
            ApiState.GitHubRoundStarted,
            ApiState.Success("Earlier public findings"),
            ApiState.GitHubRoundStarted,
            ApiState.Success("\n\n"),
            ApiState.Success("<think>Private continuation reasoning</think>\n\n"),
            ApiState.Success("## New findings\n\nApproval is still required."),
            ApiState.Done
        ).collectApiStateUpdates(onUpdate = { text, _, _ -> answer = text })
        assertEquals(ApiStateFlowOutcome.Completed, result)
        assertEquals(prefix + "## New findings\n\nApproval is still required.", answer)
        assertEquals("## New findings\n\nApproval is still required.", dev.chungjungsoo.gptmobile.data.conversation.AnswerProjection.text(answer))
    }

    @Test fun longGithubWorkKeepsEveryProgressPreviewWithStableIds() = runBlocking {
        var timeline = emptyList<AssistantTimelineItem>()
        flow {
            emit(ApiState.GitHubRoundStarted)
            repeat(200) { emit(ApiState.ProgressCheckpoint("Step $it " + "x".repeat(5000))) }
            emit(ApiState.Error("Stopped"))
        }.collectApiStateUpdates(onUpdate = { _, _, items -> timeline = items })
        assertEquals(200, timeline.count { it.progressCheckpoint })
        assertTrue(timeline.filter { it.progressCheckpoint }.all { it.content.length <= 4000 })
        assertEquals(200, timeline.filter { it.progressCheckpoint }.mapNotNull { it.progressId }.distinct().size)
    }

    @Test fun typedProviderLimitSurvivesReducerWithoutLosingPartialOutput() = runBlocking {
        val limit = dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision("TEST", "p", "model", 1000L, "scope", "PROVIDER_RATE_LIMITED", true)
        var answer = ""
        val result = flowOf(ApiState.Success("Retained paragraph"), ApiState.Error("Capacity unavailable", providerLimit = limit), ApiState.Success("Must not appear"))
            .collectApiStateUpdates(onUpdate = { content, _, _ -> answer = content })
        assertEquals(ApiStateFlowOutcome.Failed("Capacity unavailable", limit), result)
        assertEquals("Retained paragraph", answer)
    }

    @Test fun modelProgressIsBatchedWithoutDroppingTheFinalCheckpoint() = runBlocking {
        var updates = 0
        var timeline = emptyList<AssistantTimelineItem>()
        flow {
            repeat(100) { emit(ApiState.ProgressCheckpoint("x", modelAuthored = true)) }
            emit(ApiState.Success("Answer"))
            emit(ApiState.Done)
        }.collectApiStateUpdates(
            onUpdate = { _, _, value ->
                updates++
                timeline = value
            },
            nanoTimeProvider = { 1_000_000_000L },
            publishIntervalMillis = 250
        )
        assertTrue(updates < 10)
        assertEquals("x".repeat(100), timeline.single { it.progressCheckpoint }.content)
    }

    @Test fun firstAnswerPublishesImmediatelyAfterProgressAndPendingSuffixFlushesDuringSilence() = kotlinx.coroutines.test.runTest {
        val frames = mutableListOf<Pair<Long, String>>()
        val scheduler = testScheduler
        val stream = flow {
            emit(ApiState.ProgressCheckpoint("Preparing", modelAuthored = false))
            emit(ApiState.Success("First"))
            kotlinx.coroutines.delay(1)
            emit(ApiState.Success(" suffix"))
            kotlinx.coroutines.delay(500)
            emit(ApiState.Done)
        }
        val outcome = stream.collectApiStateUpdates(
            onUpdate = { content, _, _ -> frames += scheduler.currentTime to content },
            nanoTimeProvider = { (scheduler.currentTime + 1) * 1_000_000 },
            publishIntervalMillis = 250
        )
        assertEquals(ApiStateFlowOutcome.Completed, outcome)
        assertEquals(0L, frames.first { it.second == "First" }.first)
        assertTrue(frames.first { it.second == "First suffix" }.first in 1L..250L)
    }

    @Test fun `permission denial checkpoint survives serialization and counts only new generations`() = runBlocking {
        val block = dev.chungjungsoo.gptmobile.data.agent.recoveryBlock("7:1", "generation-1", "destination", "policy-1", listOf("source:S1:v1"), emptyList(), "RETRY_FAILED_STAGE")
        var saved = emptyList<AssistantTimelineItem>()
        val result = flowOf(ApiState.Error(block.message, recoveryBlock = block), ApiState.Success("Must not appear"))
            .collectApiStateUpdates(onUpdate = { _, _, timeline -> saved = timeline })
        assertTrue(result is ApiStateFlowOutcome.Failed)
        val restored = kotlinx.serialization.json.Json.decodeFromString<AssistantTimelineItem>(kotlinx.serialization.json.Json.encodeToString(AssistantTimelineItem.serializer(), saved.single()))
        assertEquals(block, restored.recoveryBlock)
        assertTrue(restored.profileFailure != null)
        val history = listOf(MessageV2(id = 2, chatId = 7, content = "", platformType = "writer", timeline = listOf(restored)))
        assertEquals(block, dev.chungjungsoo.gptmobile.data.agent.recoveryBlock("7:1", "generation-1", "destination", "policy-1", listOf("source:S1:v1"), history, "RETRY_FAILED_STAGE"))
        val retry = dev.chungjungsoo.gptmobile.data.agent.recoveryBlock("7:1", "generation-2", "destination", "policy-1", listOf("source:S1:v1"), history, "RETRY_FAILED_STAGE")
        assertEquals(block.fingerprint, retry.fingerprint)
        assertEquals(2, retry.attemptCount)
        val changed = dev.chungjungsoo.gptmobile.data.agent.recoveryBlock("7:1", "generation-2", "destination", "policy-2", listOf("source:S1:v1"), history, "RETRY_FAILED_STAGE")
        assertTrue(block.fingerprint != changed.fingerprint)
        assertEquals(1, changed.attemptCount)
    }

    @Test fun taskVerificationPersistsSeparatelyFromProviderFailureAfterAUsableAnswer() = runBlocking {
        for (code in listOf("GITHUB_TASK_INCOMPLETE", "GITHUB_EVIDENCE_REQUIRED")) {
            var saved = emptyList<AssistantTimelineItem>()
            var text = ""
            val result = flowOf(ApiState.Success("Retained provider answer"), ApiState.Error("Acceptance evidence remains incomplete", errorCode = code, taskOutcome = "PARTIAL"))
                .collectApiStateUpdates(onUpdate = { content, _, timeline ->
                    text = content
                    saved = timeline
                })
            assertTrue(result is ApiStateFlowOutcome.Failed)
            assertEquals("Retained provider answer", text)
            assertTrue(saved.none { it.profileFailure != null })
            val row = saved.single { it.taskVerificationFailure != null }
            val restored = kotlinx.serialization.json.Json.decodeFromString<AssistantTimelineItem>(kotlinx.serialization.json.Json.encodeToString(AssistantTimelineItem.serializer(), row))
            assertEquals(if (code == "GITHUB_TASK_INCOMPLETE") "TASK_INCOMPLETE" else "EVIDENCE_REQUIRED", restored.taskVerificationFailure?.category)
            assertEquals("verification", restored.taskVerificationFailure?.phase)
            assertEquals(null, restored.profileFailure)
        }
    }

    @Test fun typedFailurePhaseAndDispatchSurvivePartialAnswerPersistence() = runBlocking {
        var saved = emptyList<AssistantTimelineItem>()
        val details = kotlinx.serialization.json.buildJsonObject {
            put("failed_stage", kotlinx.serialization.json.JsonPrimitive("tool_dispatch"))
            put("dispatched", kotlinx.serialization.json.JsonPrimitive(true))
        }
        val result = flowOf(ApiState.Success("Retained answer"), ApiState.Error("Request timed out", errorCode = "DISPATCH_OUTCOME_UNKNOWN", failureDetails = details))
            .collectApiStateUpdates(onUpdate = { _, _, timeline -> saved = timeline })
        assertTrue(result is ApiStateFlowOutcome.Failed)
        val failure = saved.single { it.profileFailure != null }.profileFailure!!
        assertEquals("TOOL_OUTCOME_UNKNOWN", failure.category)
        assertEquals("tool_dispatch", failure.phase)
        assertEquals(true, failure.dispatched)
        assertFalse(failure.retryAllowed)
    }

    @Test fun structuredFailurePublishesAfterTheLastTextCheckpoint() = runBlocking {
        var saved = emptyList<AssistantTimelineItem>()
        val result = flowOf(ApiState.Success("Partial answer"), ApiState.Error("Rate limited. Next eligible retry: 2026-10-24T00:00:00Z"))
            .collectApiStateUpdates(onUpdate = { _, _, timeline -> saved = timeline })
        assertTrue(result is ApiStateFlowOutcome.Failed)
        val failure = saved.single { it.profileFailure != null }.profileFailure!!
        assertEquals(java.time.Instant.parse("2026-10-24T00:00:00Z").toEpochMilli(), failure.retryAfterMillis)
    }

    @Test
    fun `typed progress deadline survives timeline serialization beside partial answer`() = runBlocking {
        val deadline = dev.chungjungsoo.gptmobile.data.agent.ProgressDeadlineOutcome(
            "GENERATION_STALLED",
            dev.chungjungsoo.gptmobile.data.agent.ObservedProgressStage.ANSWER,
            120_000,
            90_000,
            true,
            2
        )
        var answer = ""
        var saved = emptyList<AssistantTimelineItem>()
        val result = flowOf(ApiState.Success("Partial answer"), ApiState.Error("Generation stalled", deadline))
            .collectApiStateUpdates(onUpdate = { content, _, timeline ->
                answer = content
                saved = timeline
            })
        assertTrue(result is ApiStateFlowOutcome.Failed)
        assertEquals("Partial answer", answer)
        val notice = saved.single { it.progressDeadline != null }
        assertEquals(AssistantTimelineItemType.NOTICE, notice.type)
        val serialized = kotlinx.serialization.json.Json.encodeToString(AssistantTimelineItem.serializer(), notice)
        assertEquals(deadline, kotlinx.serialization.json.Json.decodeFromString<AssistantTimelineItem>(serialized).progressDeadline)
    }

    @Test
    fun `delegate tool origin is retained across start and completion updates`() = runBlocking {
        var saved = emptyList<AssistantTimelineItem>()
        val metrics = dev.chungjungsoo.gptmobile.data.agent.ToolPayloadMetrics(10, 10)
        flowOf(
            ApiState.ToolCall(0),
            ApiState.ToolCall(1, delegated = true),
            ApiState.ToolCall(1, metrics),
            ApiState.Success("Answer"),
            ApiState.Done
        ).collectApiStateUpdates(onUpdate = { _, _, timeline -> saved = timeline })

        val tools = saved.filter { it.type == AssistantTimelineItemType.TOOL }
        assertEquals(2, tools.size)
        assertEquals(false, tools[0].delegatedTool)
        assertEquals(true, tools[1].delegatedTool)
        assertEquals(metrics, tools[1].toolMetrics)
    }

    @Test
    fun `loading summaries update one entry without splitting streamed Markdown`() = runBlocking {
        var saved = emptyList<AssistantTimelineItem>()
        flowOf(
            ApiState.Success("| Column |\n| --- |\n"),
            ApiState.ActivitySummary("Searching"),
            ApiState.Success("| Complete cell |"),
            ApiState.ActivitySummary("Reviewing sources", true),
            ApiState.Done
        ).collectApiStateUpdates(onUpdate = { _, _, timeline -> saved = timeline })
        assertEquals(1, saved.count { it.statusSummary })
        assertEquals("Reviewing sources", saved.single { it.statusSummary }.content)
        assertEquals("| Column |\n| --- |\n| Complete cell |", saved.single { it.type == AssistantTimelineItemType.TEXT }.content)
    }

    @Test
    fun `empty and thinking-only completions produce a visible error`() = runBlocking {
        listOf("", "   ", "<think>Still thinking</think>").forEach { text ->
            val outcome = flowOf(ApiState.Success(text), ApiState.Done).collectApiStateUpdates(onUpdate = { _, _, _ -> })
            assertTrue(outcome is ApiStateFlowOutcome.Failed)
            assertTrue((outcome as ApiStateFlowOutcome.Failed).message.contains("visible answer"))
        }
    }

    @Test
    fun `delegation snapshots are retained separately from the primary answer`() = runBlocking {
        var saved = emptyList<AssistantTimelineItem>()
        var answer = ""
        val outcome = flowOf(
            ApiState.DelegationText("child", "Helper", "", true),
            ApiState.DelegationText("child", "Helper", "Some", true),
            ApiState.DelegationText("child", "Helper", "Some evidence", true),
            ApiState.Success("The final answer"),
            ApiState.Done
        ).collectApiStateUpdates(onUpdate = { content, _, timeline ->
            answer = content
            saved = timeline
        })
        assertEquals(ApiStateFlowOutcome.Completed, outcome)
        assertEquals("The final answer", answer)
        val child = saved.single { it.delegationInvocationId == "child" }
        assertEquals("Some evidence", child.content)
        assertEquals("Helper", child.delegationProfile)
        assertTrue(child.delegationRemote)
    }

    @Test
    fun `progress bubble stays after tenth tool and before followup answer`() = runBlocking {
        var timeline = emptyList<AssistantTimelineItem>()
        flow {
            emit(ApiState.Thinking("First check sources"))
            emit(ApiState.Success("Beginning."))
            repeat(10) { emit(ApiState.ToolCall(it)) }
            emit(ApiState.ProgressCheckpoint("10 calls finished"))
            emit(ApiState.ProgressCheckpoint("I checked sources. ", modelAuthored = true))
            emit(ApiState.ProgressCheckpoint("Next I compare results.", modelAuthored = true))
            emit(ApiState.Success("Answer."))
            emit(ApiState.Thinking("Check followup"))
            emit(ApiState.Success("Followup."))
            emit(ApiState.Done)
        }.collectApiStateUpdates(onUpdate = { _, _, value -> timeline = value })
        val progress = timeline.single { it.progressCheckpoint }
        assertTrue(progress.modelAuthored)
        assertEquals("I checked sources. Next I compare results.", progress.content)
        assertEquals(12, timeline.indexOf(progress))
        assertEquals(listOf(AssistantTimelineItemType.TEXT, AssistantTimelineItemType.THINKING, AssistantTimelineItemType.TEXT), timeline.takeLast(3).map { it.type })
    }

    @Test
    fun `tool completion updates original timeline entry and recall stores references only`() = runBlocking {
        val metrics = dev.chungjungsoo.gptmobile.data.agent.ToolPayloadMetrics(durationMs = 120, resultBytes = 140)
        val reference = dev.chungjungsoo.gptmobile.data.rag.RecalledFactRef("fact-id", "User preference")
        var saved = emptyList<AssistantTimelineItem>()
        flowOf(
            ApiState.MemoryRecalled(listOf(reference)),
            ApiState.ToolCall(0),
            ApiState.Success("Answer"),
            ApiState.ToolCall(0, metrics),
            ApiState.Done
        ).collectApiStateUpdates(onUpdate = { _, _, timeline -> saved = timeline })
        assertEquals(3, saved.size)
        assertEquals(listOf(reference), saved.first().recalledFacts)
        assertEquals("", saved.first().content)
        assertEquals(metrics, saved[1].toolMetrics)
        assertEquals(AssistantTimelineItemType.TEXT, saved.last().type)
        val serialized = kotlinx.serialization.json.Json.encodeToString(kotlinx.serialization.builtins.ListSerializer(AssistantTimelineItem.serializer()), saved)
        assertTrue(serialized.contains("fact-id"))
        val old = kotlinx.serialization.json.Json.decodeFromString<AssistantTimelineItem>("""{"type":"TOOL","toolSequence":1}""")
        assertEquals(null, old.toolMetrics)
        assertTrue(old.recalledFacts.isEmpty())
    }

    @Test
    fun `collectApiStateUpdates publishes provider text and thoughts without UI state`() = runBlocking {
        val updates = mutableListOf<Pair<String, String>>()

        val outcome = flowOf(
            ApiState.Thinking("Checking"),
            ApiState.Success("Final "),
            ApiState.Success("answer"),
            ApiState.Done
        ).collectApiStateUpdates(
            onUpdate = { content, thoughts, _ -> updates += content to thoughts },
            nanoTimeProvider = { 1L }
        )

        assertEquals(ApiStateFlowOutcome.Completed, outcome)
        assertEquals("Final answer" to "Checking", updates.last())
    }

    @Test
    fun `collectApiStateUpdates preserves interleaved reasoning chat and tool chronology`() = runBlocking {
        data class Update(
            val content: String,
            val thoughts: String,
            val timeline: List<AssistantTimelineItem>
        )

        val updates = mutableListOf<Update>()

        flowOf(
            ApiState.Thinking("Check "),
            ApiState.Thinking("sources"),
            ApiState.Success("I will search."),
            ApiState.ToolCall(toolSequence = 0),
            ApiState.Thinking("Compare results."),
            ApiState.Success("First result."),
            ApiState.ToolCall(toolSequence = 1),
            ApiState.Success("Final answer."),
            ApiState.Done
        ).collectApiStateUpdates(
            onUpdate = { content, thoughts, timeline -> updates += Update(content, thoughts, timeline) },
            nanoTimeProvider = { 1L },
            publishIntervalMillis = 0L
        )

        assertEquals("I will search.First result.Final answer.", updates.last().content)
        assertEquals("Check sourcesCompare results.", updates.last().thoughts)
        assertEquals(
            listOf(
                AssistantTimelineItem(AssistantTimelineItemType.THINKING, content = "Check sources"),
                AssistantTimelineItem(AssistantTimelineItemType.TEXT, content = "I will search.", outputLineage = OutputLineage(OutputOrigin.UNKNOWN)),
                AssistantTimelineItem(AssistantTimelineItemType.TOOL, toolSequence = 0),
                AssistantTimelineItem(AssistantTimelineItemType.THINKING, content = "Compare results."),
                AssistantTimelineItem(AssistantTimelineItemType.TEXT, content = "First result.", outputLineage = OutputLineage(OutputOrigin.UNKNOWN)),
                AssistantTimelineItem(AssistantTimelineItemType.TOOL, toolSequence = 1),
                AssistantTimelineItem(AssistantTimelineItemType.TEXT, content = "Final answer.", outputLineage = OutputLineage(OutputOrigin.UNKNOWN))
            ),
            updates.last().timeline
        )
    }

    @Test
    fun `collectApiStateUpdates flushes partial text when canceled`() = runBlocking {
        val updates = mutableListOf<Pair<String, String>>()
        var wasCanceled = false

        try {
            flow {
                emit(ApiState.Success("Partial "))
                emit(ApiState.Success("answer"))
                throw CancellationException("stop")
            }.collectApiStateUpdates(
                onUpdate = { content, thoughts, _ -> updates += content to thoughts },
                nanoTimeProvider = { 1L }
            )
        } catch (_: CancellationException) {
            wasCanceled = true
        }

        assertTrue(wasCanceled)
        assertEquals("Partial answer" to "", updates.last())
    }

    @Test
    fun `collectApiStateUpdates starts high refresh presentation at a bounded cadence`() = runBlocking {
        val updates = mutableListOf<String>()
        var currentTimeNanos = 0L

        flow {
            emit(ApiState.Success("Frame 1"))
            // A partial frame remains buffered until the presentation budget expires.
            currentTimeNanos = 16_000_000L
            emit(ApiState.Success(" (still 1)"))
            currentTimeNanos = 34_000_000L
            emit(ApiState.Success(" + Frame 2"))
            emit(ApiState.Done)
        }.collectApiStateUpdates(
            onUpdate = { content, _, _ -> updates += content },
            nanoTimeProvider = { currentTimeNanos },
            publishIntervalMillis = HIGH_REFRESH_FRAME_INTERVAL_MILLIS
        )

        assertTrue(updates.size >= 2)
        assertEquals("Frame 1 (still 1) + Frame 2", updates.last())
    }

    @Test
    fun `collectApiStateUpdates persists informational notices on the timeline`() = runBlocking {
        data class Update(
            val content: String,
            val thoughts: String,
            val timeline: List<AssistantTimelineItem>
        )

        val updates = mutableListOf<Update>()
        val notices = mutableListOf<Pair<String, Boolean>>()

        flowOf(
            ApiState.Notice("Loading local model…", persistent = false),
            ApiState.Notice("The local platform ignored attachments", persistent = true),
            ApiState.Success("hello"),
            ApiState.Done
        ).collectApiStateUpdates(
            onUpdate = { content, thoughts, timeline -> updates += Update(content, thoughts, timeline) },
            onNotice = { message, persistent -> notices += message to persistent },
            nanoTimeProvider = { 1L },
            publishIntervalMillis = 0L
        )

        assertEquals(
            listOf("Loading local model…" to false, "The local platform ignored attachments" to true),
            notices
        )
        assertEquals(
            listOf(
                AssistantTimelineItem(AssistantTimelineItemType.NOTICE, content = "The local platform ignored attachments"),
                AssistantTimelineItem(AssistantTimelineItemType.TEXT, content = "hello", outputLineage = OutputLineage(OutputOrigin.UNKNOWN))
            ),
            updates.last().timeline
        )
    }

    @Test
    fun `handleStates surfaces nonterminal agent notices`() = runBlocking {
        val notices = mutableListOf<String>()
        val messageFlow = MutableStateFlow(
            ChatViewModel.GroupedMessages(
                userMessages = listOf(MessageV2(content = "Hello", platformType = null)),
                assistantMessages = listOf(listOf(MessageV2(content = "", platformType = "platform-1")))
            )
        )

        val outcome = flowOf(
            ApiState.Notice("Tools unavailable for this model."),
            ApiState.Done
        ).handleStates(
            messageFlow = messageFlow,
            turnIndex = 0,
            platformIdx = 0,
            onLoadingComplete = {},
            onNotice = notices::add
        )

        assertTrue(outcome is ApiStateFlowOutcome.Failed)
        assertEquals(listOf("Tools unavailable for this model."), notices)
        assertTrue(messageFlow.value.assistantMessages.single().single().content.contains("without a visible answer"))
    }

    @Test
    fun `buildAssistantErrorContent returns plain error when no content exists`() {
        assertEquals(
            "Error: Request timed out.",
            buildAssistantErrorContent("", "Request timed out.")
        )
    }

    @Test
    fun `handleStates keeps partial content and appends failure note`() = runBlocking {
        val messageFlow = MutableStateFlow(
            ChatViewModel.GroupedMessages(
                userMessages = listOf(MessageV2(content = "Hello", platformType = null)),
                assistantMessages = listOf(
                    listOf(MessageV2(content = "", platformType = "platform-1"))
                )
            )
        )

        val outcome = flowOf(
            ApiState.Success("Partial answer"),
            ApiState.Error("Request timed out.")
        ).handleStates(
            messageFlow = messageFlow,
            turnIndex = 0,
            platformIdx = 0,
            onLoadingComplete = {}
        )

        val assistantMessage = messageFlow.value.assistantMessages.last().first()
        val assistantContent = assistantMessage.content
        assertTrue(assistantContent.contains("Partial answer"))
        assertTrue(assistantContent.contains("[Response stopped: Request timed out.]"))
        assertEquals(assistantContent, assistantMessage.timeline.filter { it.type == AssistantTimelineItemType.TEXT }.joinToString("") { it.content })
        assertEquals("TIMEOUT", assistantMessage.timeline.single { it.profileFailure != null }.profileFailure?.category)
        assertEquals(ApiStateFlowOutcome.Failed("Request timed out."), outcome)
    }

    @Test
    fun `handleStates flushes buffered content when stream completes without terminal state`() = runBlocking {
        val messageFlow = MutableStateFlow(
            ChatViewModel.GroupedMessages(
                userMessages = listOf(MessageV2(content = "Hello", platformType = null)),
                assistantMessages = listOf(
                    listOf(MessageV2(content = "", platformType = "platform-1"))
                )
            )
        )
        var loadingCompleteCalls = 0

        flowOf(
            ApiState.Success("Partial "),
            ApiState.Success("answer")
        ).handleStates(
            messageFlow = messageFlow,
            turnIndex = 0,
            platformIdx = 0,
            onLoadingComplete = { loadingCompleteCalls += 1 },
            nanoTimeProvider = { 1L }
        )

        assertEquals("Partial answer", messageFlow.value.assistantMessages.last().first().content)
        assertEquals(1, loadingCompleteCalls)
    }

    @Test
    fun `handleStates flushes buffered content and completes loading when collection throws`() = runBlocking {
        val messageFlow = MutableStateFlow(
            ChatViewModel.GroupedMessages(
                userMessages = listOf(MessageV2(content = "Hello", platformType = null)),
                assistantMessages = listOf(
                    listOf(MessageV2(content = "", platformType = "platform-1"))
                )
            )
        )
        var loadingCompleteCalls = 0
        var thrownMessage: String? = null

        try {
            flow {
                emit(ApiState.Success("Partial "))
                emit(ApiState.Success("answer"))
                throw IllegalStateException("boom")
            }.handleStates(
                messageFlow = messageFlow,
                turnIndex = 0,
                platformIdx = 0,
                onLoadingComplete = { loadingCompleteCalls += 1 },
                nanoTimeProvider = { 1L }
            )
        } catch (error: IllegalStateException) {
            thrownMessage = error.message
        }

        assertEquals("boom", thrownMessage)
        assertEquals("Partial answer", messageFlow.value.assistantMessages.last().first().content)
        assertEquals(1, loadingCompleteCalls)
    }

    @Test
    fun `stripAssistantErrorNote removes appended stop note from assistant history`() {
        val content = "Partial answer\n\n[Response stopped: Request timed out.]"

        assertEquals("Partial answer", stripAssistantErrorNote(content))
    }

    @Test
    fun `handleStates updates only the requested turn and platform`() = runBlocking {
        val untouchedTurn = listOf(
            MessageV2(content = "Other platform", platformType = "platform-1"),
            MessageV2(content = "Other turn", platformType = "platform-2")
        )
        val messageFlow = MutableStateFlow(
            ChatViewModel.GroupedMessages(
                userMessages = listOf(
                    MessageV2(content = "Hello", platformType = null),
                    MessageV2(content = "Again", platformType = null)
                ),
                assistantMessages = listOf(
                    listOf(
                        MessageV2(content = "Keep me", platformType = "platform-1"),
                        MessageV2(content = "", platformType = "platform-2")
                    ),
                    untouchedTurn
                )
            )
        )

        flowOf(
            ApiState.Success("Partial answer"),
            ApiState.Error("Request timed out.")
        ).handleStates(
            messageFlow = messageFlow,
            turnIndex = 0,
            platformIdx = 1,
            onLoadingComplete = {}
        )

        assertEquals("Keep me", messageFlow.value.assistantMessages[0][0].content)
        assertTrue(messageFlow.value.assistantMessages[0][1].content.contains("Partial answer"))
        assertEquals(untouchedTurn, messageFlow.value.assistantMessages[1])
    }

    @Test
    fun `handleStates completion timestamps only the requested turn and platform`() = runBlocking {
        val originalTimestamp = 10L
        val untouchedTimestamp = 20L
        val messageFlow = MutableStateFlow(
            ChatViewModel.GroupedMessages(
                userMessages = listOf(
                    MessageV2(content = "Hello", platformType = null),
                    MessageV2(content = "Again", platformType = null)
                ),
                assistantMessages = listOf(
                    listOf(
                        MessageV2(content = "Keep me", platformType = "platform-1", createdAt = untouchedTimestamp),
                        MessageV2(content = "Stamp me", platformType = "platform-2", createdAt = originalTimestamp)
                    ),
                    listOf(
                        MessageV2(content = "Other turn", platformType = "platform-1", createdAt = untouchedTimestamp),
                        MessageV2(content = "Leave me", platformType = "platform-2", createdAt = untouchedTimestamp)
                    )
                )
            )
        )

        val outcome = flowOf(ApiState.Success("Stamp me"), ApiState.Done).handleStates(
            messageFlow = messageFlow,
            turnIndex = 0,
            platformIdx = 1,
            onLoadingComplete = {},
            currentTimeProvider = { 1234L }
        )

        assertEquals(untouchedTimestamp, messageFlow.value.assistantMessages[0][0].createdAt)
        assertEquals(1234L, messageFlow.value.assistantMessages[0][1].createdAt)
        assertEquals(untouchedTimestamp, messageFlow.value.assistantMessages[1][0].createdAt)
        assertEquals(untouchedTimestamp, messageFlow.value.assistantMessages[1][1].createdAt)
        assertEquals(ApiStateFlowOutcome.Completed, outcome)
    }

    @Test
    fun `handleStates reports incomplete when stream ends without terminal state`() = runBlocking {
        val messageFlow = MutableStateFlow(
            ChatViewModel.GroupedMessages(
                userMessages = listOf(MessageV2(content = "Hello", platformType = null)),
                assistantMessages = listOf(
                    listOf(MessageV2(content = "", platformType = "platform-1"))
                )
            )
        )

        val outcome = flowOf(ApiState.Success("Partial answer")).handleStates(
            messageFlow = messageFlow,
            turnIndex = 0,
            platformIdx = 0,
            onLoadingComplete = {}
        )

        assertEquals(ApiStateFlowOutcome.Incomplete, outcome)
    }

    @Test
    fun `handleStates appends retry revision only when stream succeeds`() = runBlocking {
        val messageFlow = MutableStateFlow(
            ChatViewModel.GroupedMessages(
                userMessages = listOf(MessageV2(content = "Hello", platformType = null)),
                assistantMessages = listOf(
                    listOf(
                        MessageV2(
                            content = "",
                            revisions = listOf(AssistantRevision(content = "Older answer", createdAt = 5L)),
                            platformType = "platform-1"
                        )
                    )
                )
            )
        )

        flowOf(
            ApiState.Success("New answer"),
            ApiState.Done
        ).handleStates(
            messageFlow = messageFlow,
            turnIndex = 0,
            platformIdx = 0,
            onLoadingComplete = {},
            nanoTimeProvider = { 1L },
            currentTimeProvider = { 1234L },
            revisionToAppendOnSuccess = AssistantRevision(content = "Previous answer", thoughts = "Previous thoughts", createdAt = 100L)
        )

        val assistantMessage = messageFlow.value.assistantMessages[0][0]
        assertEquals("New answer", assistantMessage.content)
        assertEquals(ACTIVE_REVISION_LATEST, assistantMessage.activeRevisionIndex)
        assertEquals(2, assistantMessage.revisions.size)
        assertEquals("Previous answer", assistantMessage.revisions[0].content)
        assertEquals("Previous thoughts", assistantMessage.revisions[0].thoughts)
        assertEquals("Older answer", assistantMessage.revisions[1].content)
    }

    @Test
    fun `handleStates preserves previous retry revision when stream errors`() = runBlocking {
        val messageFlow = MutableStateFlow(
            ChatViewModel.GroupedMessages(
                userMessages = listOf(MessageV2(content = "Hello", platformType = null)),
                assistantMessages = listOf(
                    listOf(
                        MessageV2(
                            content = "",
                            revisions = listOf(AssistantRevision(content = "Older answer", createdAt = 5L)),
                            platformType = "platform-1"
                        )
                    )
                )
            )
        )

        flowOf(
            ApiState.Success("Partial answer"),
            ApiState.Error("Request timed out.")
        ).handleStates(
            messageFlow = messageFlow,
            turnIndex = 0,
            platformIdx = 0,
            onLoadingComplete = {},
            revisionToAppendOnSuccess = AssistantRevision(content = "Previous answer", createdAt = 100L)
        )

        val assistantMessage = messageFlow.value.assistantMessages[0][0]
        assertTrue(assistantMessage.content.contains("Partial answer"))
        assertEquals(2, assistantMessage.revisions.size)
        assertEquals("Previous answer", assistantMessage.revisions[0].content)
        assertEquals("Older answer", assistantMessage.revisions[1].content)
    }

    @Test fun gatewayModelAndApplicationTailKeepSeparateAuthorshipAfterPersistence() = runBlocking {
        val gateway = dev.chungjungsoo.gptmobile.data.database.entity.ResponseSource(dev.chungjungsoo.gptmobile.data.database.entity.ResponseTransport.GATEWAY, gatewayVerified = true)
        val model = dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.MODEL_TEXT, "primary")
        val application = dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.APPLICATION_REPORT)
        var timeline = emptyList<AssistantTimelineItem>()
        flowOf(ApiState.ResponseSourceCaptured(gateway), ApiState.Success("Model answer. ", model), ApiState.Success("Task paused.", application), ApiState.Done)
            .collectApiStateUpdates(onUpdate = { _, _, items -> timeline = items })
        val restored = kotlinx.serialization.json.Json.decodeFromString<List<AssistantTimelineItem>>(kotlinx.serialization.json.Json.encodeToString(timeline))
        val parts = restored.filter { it.type == AssistantTimelineItemType.TEXT }
        assertEquals(listOf(model, application), parts.map { it.outputLineage })
        assertEquals(listOf(gateway, gateway), parts.map { it.responseSource })
    }

    @Test fun restoredMixedTextKeepsOriginalAuthorshipAndRouteReceipt() = runBlocking {
        val model = OutputLineage(OutputOrigin.MODEL_TEXT, "original-model")
        val report = OutputLineage(OutputOrigin.APPLICATION_REPORT)
        val route = dev.chungjungsoo.gptmobile.data.github.GatewayRouteDecision("run", "profile", "model", dev.chungjungsoo.gptmobile.data.github.GatewayExecutionPolicy.SELECTED_PROFILE, "read", "CLIENT", "READ_OR_PLAN_CLIENT")
        val restored = listOf(
            AssistantTimelineItem(AssistantTimelineItemType.NOTICE, gatewayRoute = route),
            AssistantTimelineItem(AssistantTimelineItemType.TEXT, "Model. ", outputLineage = model),
            AssistantTimelineItem(AssistantTimelineItemType.TEXT, "Report.", outputLineage = report)
        )
        var timeline = emptyList<AssistantTimelineItem>()
        flowOf(ApiState.Success("Model. Report."), ApiState.Done).collectApiStateUpdates(restoredTimeline = restored, onUpdate = { _, _, items -> timeline = items })
        assertEquals(route, timeline.single { it.gatewayRoute != null }.gatewayRoute)
        val text = timeline.filter { it.type == AssistantTimelineItemType.TEXT }
        assertEquals(listOf(OutputOrigin.RETAINED_CONTENT, OutputOrigin.RETAINED_CONTENT), text.map { it.outputLineage?.origin })
        assertEquals(listOf(model, report), text.map { it.retainedOutputLineage })
    }
}
