package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.dto.ApiState
import dev.chungjungsoo.gptmobile.data.photos.PhotoGroup
import dev.chungjungsoo.gptmobile.data.photos.PhotoHit
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppAssistedSearchAcquisitionTest {
    @Test fun reportFollowUpUsesTheSameApprovedReaderAndFeedsTheFinalWriter() = runBlocking { cases().reportFollowUpUsesTheSameApprovedReaderAndFeedsTheFinalWriter() }

    @Test fun providerCacheAndRevocationDoNotTrainFreshEngineTiming() = runBlocking { cases().providerCacheAndRevocationDoNotTrainFreshEngineTiming() }

    @Test fun progressDeliveryCannotRestartAnyModesPageAcquisitionDeadline() = runBlocking { cases().progressDeliveryCannotRestartAnyModesPageAcquisitionDeadline() }

    @Test fun topicProgressCannotDispatchAfterUltrasOriginalAcquisitionDeadline() = runBlocking { cases().topicProgressCannotDispatchAfterUltrasOriginalAcquisitionDeadline() }

    @Test fun topicRaceKeepsFourUsefulLeadsFromCancellingAnUncoveredObjective() = runBlocking { cases().topicRaceKeepsFourUsefulLeadsFromCancellingAnUncoveredObjective() }

    @Test fun unfinishedOptionalPhotosCannotDelayReadyTextEvidence() = runBlocking { cases().unfinishedOptionalPhotosCannotDelayReadyTextEvidence() }

    @Test fun completedOptionalPhotosAreRetainedWithoutAnotherWait() = runBlocking { cases().completedOptionalPhotosAreRetainedWithoutAnotherWait() }

    @Test fun optionalPhotoCancellationClosesTheOwnedWorker() = runBlocking { cases().optionalPhotoCancellationClosesTheOwnedWorker() }

    @Test fun visualLandmarkPhotosKeepTheirBoundedCompletionWindow() = runBlocking { cases().visualLandmarkPhotosKeepTheirBoundedCompletionWindow() }

    @Test fun explicitPhotoRequestsKeepTheirOwnAuthorizedPhotoPath() = runBlocking { cases().explicitPhotoRequestsKeepTheirOwnAuthorizedPhotoPath() }

    @Test fun completedOptionalPhotoPublishesReadyAndOneRealTraceTerminal() = runBlocking {
        val fixture = photoTrace()
        val completed = CompletableDeferred<Unit>()
        var attempts = 0
        val delivered = mutableListOf<ApiState>()
        val photos = listOf(
            PhotoGroup(
                "Orion Example",
                listOf(
                    PhotoHit(
                        title = "Public portrait",
                        thumbnail = "https://example.org/preview",
                        page = "https://example.org/portrait",
                        creator = "Fixture",
                        license = "CC0",
                        licenseUrl = "https://example.org/license",
                        provider = "fixture"
                    )
                )
            )
        )
        val response = AppAssistedSearch.withEditorialPhotoResearch(
            "Is Orion Example dead?", IntelligenceEffort.ULTRA, fixture.tool, fixture.trace, "ready-photo",
            { delivered += it }, { true },
            { _, call ->
                completed.complete(Unit)
                AgentToolResult(call.callId, ToolResultContent.Text("Photo work completed"), false, photos = photos)
            },
            onPhotoAttempt = { attempts++ },
            prepare = { publish ->
                publish(photoTraceLeads())
                completed.await()
                publish(photoTraceLeads())
                yield()
                "Supported text evidence"
            }
        )
        assertEquals("Supported text evidence", response.first)
        assertEquals(1, attempts)
        assertTrue(response.second)
        assertEquals(photos, delivered.filterIsInstance<ApiState.ToolCall>().single { it.photos.isNotEmpty() }.photos)
        coVerify(exactly = 1) { fixture.recorder.startTool(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { fixture.recorder.finishTool(any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) {
            fixture.recorder.finishTool("photo-event", match { !it.isError && it.photos == photos }, any(), any(), any())
        }
    }

    @Test fun cancellationDuringPhotoStartClosesOneUnsentRealTrace() = runBlocking {
        val fixture = photoTrace()
        var executions = 0
        lateinit var running: Deferred<Pair<String?, Boolean>>
        coEvery { fixture.recorder.startTool(any(), any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            running.cancel()
            fixture.event
        }
        running = async(start = CoroutineStart.LAZY) {
            AppAssistedSearch.withEditorialPhotoResearch(
                "Is Orion Example dead?", IntelligenceEffort.ULTRA, fixture.tool, fixture.trace, "cancel-start-photo", {}, { true },
                { _, _ ->
                    executions++
                    error("Cancelled start must not dispatch photo transport")
                },
                prepare = { publish ->
                    publish(photoTraceLeads())
                    "Supported text evidence"
                }
            )
        }
        running.start()
        running.join()
        assertTrue(running.isCancelled)
        assertEquals(0, executions)
        coVerify(exactly = 1) { fixture.recorder.startTool(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { fixture.recorder.finishTool(any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) {
            fixture.recorder.finishTool(
                "photo-event",
                match { result ->
                    result.isError &&
                        !result.dispatched &&
                        result.errorCode == "CANCELLED" &&
                        result.executionReceipt == buildJsonObject { put("optional_photo_cancelled", result.callId) }
                },
                any(),
                any(),
                any()
            )
        }
    }

    @Test fun cancellationDuringPhotoStartProgressClosesOneUnsentRealTrace() = runBlocking {
        val fixture = photoTrace()
        var executions = 0
        var attempts = 0
        val running = async {
            AppAssistedSearch.withEditorialPhotoResearch(
                "Is Orion Example dead?", IntelligenceEffort.ULTRA, fixture.tool, fixture.trace, "cancel-progress-photo",
                { throw CancellationException("Progress collector closed") }, { true },
                { _, _ ->
                    executions++
                    error("Cancelled progress must not dispatch photo transport")
                },
                onPhotoAttempt = { attempts++ },
                prepare = { publish ->
                    publish(photoTraceLeads())
                    "Supported text evidence"
                }
            )
        }
        running.join()
        assertTrue(running.isCancelled)
        assertEquals(0, executions)
        assertEquals(1, attempts)
        coVerify(exactly = 1) { fixture.recorder.startTool(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { fixture.recorder.finishTool(any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) {
            fixture.recorder.finishTool("photo-event", match { it.isError && !it.dispatched && it.errorCode == "CANCELLED" }, any(), any(), any())
        }
    }

    @Test fun cancellationDuringPhotoTerminalProgressCannotFinishTheRealTraceTwice() = runBlocking {
        val fixture = photoTrace()
        val completed = CompletableDeferred<Unit>()
        var deliveries = 0
        val running = async {
            AppAssistedSearch.withEditorialPhotoResearch(
                "Is Orion Example dead?", IntelligenceEffort.ULTRA, fixture.tool, fixture.trace, "cancel-terminal-photo",
                { if (++deliveries == 2) throw CancellationException("Terminal collector closed") }, { true },
                { _, call ->
                    completed.complete(Unit)
                    AgentToolResult(call.callId, ToolResultContent.Text("Completed photo attempt"), false)
                },
                prepare = { publish ->
                    publish(photoTraceLeads())
                    completed.await()
                    yield()
                    "Supported text evidence"
                }
            )
        }
        running.join()
        assertTrue(running.isCancelled)
        assertEquals(2, deliveries)
        coVerify(exactly = 1) { fixture.recorder.startTool(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { fixture.recorder.finishTool(any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) {
            fixture.recorder.finishTool("photo-event", match { !it.isError && it.dispatched }, any(), any(), any())
        }
    }

    private data class PhotoTraceFixture(
        val recorder: ToolEventRecorder,
        val event: ToolEvent,
        val tool: ResolvedAgentTool,
        val trace: ToolTraceSession
    )

    private fun photoTrace(): PhotoTraceFixture {
        val recorder = mockk<ToolEventRecorder>()
        val event = mockk<ToolEvent>(relaxed = true)
        every { event.eventId } returns "photo-event"
        every { event.sequence } returns 0
        coEvery { recorder.startTool(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns event
        coEvery { recorder.finishTool(any(), any(), any(), any(), any()) } returns event
        val implementation = object : AgentTool {
            override val definition = AgentToolDefinition(
                "show_photos",
                "Authorized photo fixture",
                buildJsonObject {
                    put("type", "object")
                    put("properties", JsonObject(emptyMap()))
                }
            )
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult =
                error("The execution callback owns photo work")
        }
        val tool = ResolvedAgentTool(implementation, null, null, "show_photos", "show_photos")
        return PhotoTraceFixture(recorder, event, tool, ToolTraceSession("photo-run", listOf(tool), recorder, AtomicInteger()))
    }

    private fun photoTraceLeads() = listOf("https://apnews.com/article/orion", "https://www.wwe.com/orion").map { url ->
        buildJsonObject {
            put("url", url)
            put("title", "Wrestler Orion Example has died")
            put("snippet", "The public wrestler Orion Example died on July 24, 2025, aged 71.")
        }
    }

    @Test fun traceDeliveryCannotRenewTheParentAcquisitionDeadline() = runBlocking { cases().traceDeliveryCannotRenewTheParentAcquisitionDeadline() }

    @Test fun cancellingPipelinedAcquisitionSettlesEveryAssignmentAndReleasesReaders() = runBlocking { cases().cancellingPipelinedAcquisitionSettlesEveryAssignmentAndReleasesReaders() }

    @Test fun pipelinedPagesNeverBecomeReusableSearchPreviews() = runBlocking { cases().pipelinedPagesNeverBecomeReusableSearchPreviews() }

    @Test fun ultraAssignmentsReadBeforeSiblingSearchCompletesAndShareDuplicatePages() = runBlocking { cases().ultraAssignmentsReadBeforeSiblingSearchCompletesAndShareDuplicatePages() }

    @Test fun ultraAssignmentDeniedReaderStopsLaterAcquisitionAndRetainsPreviews() = runBlocking { cases().ultraAssignmentDeniedReaderStopsLaterAcquisitionAndRetainsPreviews() }

    @Test fun ultraAssignmentsUseAnAdmittedAlternateOnlyForReachabilityFailure() = runBlocking { cases().ultraAssignmentsUseAnAdmittedAlternateOnlyForReachabilityFailure() }

    @Test fun topicInterleavingKeepsOpenedPageAtItsOriginalCitationPosition() = cases().topicInterleavingKeepsOpenedPageAtItsOriginalCitationPosition()

    @Test fun ultraGapCrawlerRetainsOnlyInScopePageCaptures() = runBlocking { cases().ultraGapCrawlerRetainsOnlyInScopePageCaptures() }

    @Test fun challengedRecoveryKeepsEarlierPagesAndPreventsAnotherDispatch() = runBlocking { cases().challengedRecoveryKeepsEarlierPagesAndPreventsAnotherDispatch() }

    @Test fun equivalentStatusTurnsReuseOnlyFreshAuthorizedPreviews() = runBlocking { cases().equivalentStatusTurnsReuseOnlyFreshAuthorizedPreviews() }

    @Test fun undatedCachedStatusKeepsEvidenceWithoutBypassingTheWriter() = runBlocking { cases().undatedCachedStatusKeepsEvidenceWithoutBypassingTheWriter() }

    @Test fun highAndAboveOpenIndependentNarrowLeadsTogetherWithBoundedWindows() = runBlocking { cases().highAndAboveOpenIndependentNarrowLeadsTogetherWithBoundedWindows() }

    @Test fun proFollowupCanUseTheRemainingTotalWindowAfterOneQuery() = runBlocking { cases().proFollowupCanUseTheRemainingTotalWindowAfterOneQuery() }

    @Test fun oneAcquisitionDeadlineStopsFollowupSearchAndPagesWithoutDiscardingSources() = runBlocking { cases().oneAcquisitionDeadlineStopsFollowupSearchAndPagesWithoutDiscardingSources() }

    private fun cases() = AppSearchAcquisitionCases {
        mockk<ToolTraceSession>().also { trace ->
            coEvery { trace.start(any()) } returns mockk<ToolEvent>(relaxed = true)
            coEvery { trace.finish(any(), any()) } returns null
        }
    }

    @Test fun shortPublicQuestionFindsUnpromptedWarningsPeersAndFans() = runBlocking { cases().shortPublicQuestionFindsUnpromptedWarningsPeersAndFans() }

    @Test fun cachedInstantEvidenceStillLeadsToAContextSearchFromHighUp() = runBlocking { cases().cachedInstantEvidenceStillLeadsToAContextSearchFromHighUp() }

    @Test fun higherLevelsRunTheirOwnDifferentSearchesAfterAnEarlierTurnAgreed() = runBlocking { cases().higherLevelsRunTheirOwnDifferentSearchesAfterAnEarlierTurnAgreed() }

    @Test fun laterSearchesLeaveOutPublishersThatAlreadyFillTheList() = runBlocking { cases().laterSearchesLeaveOutPublishersThatAlreadyFillTheList() }

    @Test fun recoveryAddsToThisTurnsPagesInsteadOfReplacingThem() = runBlocking { cases().recoveryAddsToThisTurnsPagesInsteadOfReplacingThem() }

    @Test fun ultraSharesLimitedSlotsAcrossTopicsInPlanOrder() = runBlocking { cases().ultraSharesLimitedSlotsAcrossTopicsInPlanOrder() }

    @Test fun ultraPinnedQueryCannotFanOutOrSpendMoreOnEquivalentVariants() = runBlocking { cases().ultraPinnedQueryCannotFanOutOrSpendMoreOnEquivalentVariants() }

    @Test fun ultraRecoveryPreservesCitationsAndUpgradesPreviewsAtCapacity() = runBlocking { cases().ultraRecoveryPreservesCitationsAndUpgradesPreviewsAtCapacity() }

    @Test fun ultraAdvisorsSeeComplementaryBoundedPassagesAndRejectStaleText() = cases().ultraAdvisorsSeeComplementaryBoundedPassagesAndRejectStaleText()

    @Test fun ultraRecoveryRequiresDeliveredEvidenceAndLiveBudget() = cases().ultraRecoveryRequiresDeliveredEvidenceAndLiveBudget()

    @Test fun ultraCoversMoreThanProInAboutTheSameTimeWithoutMoreModelInput() = runBlocking { cases().ultraCoversMoreThanProInAboutTheSameTimeWithoutMoreModelInput() }

    @Test fun secondReaderTerminalOutcomesStopAcquisitionAndRejectUnsettledText() = runBlocking { cases().secondReaderTerminalOutcomesStopAcquisitionAndRejectUnsettledText() }

    @Test fun pageAccessRefusalOverridesTransportLabelsAndSuccessfulWrappers() = runBlocking { cases().pageAccessRefusalOverridesTransportLabelsAndSuccessfulWrappers() }

    @Test fun nativeReadDeadlineLeavesTimeForAnAuthorizedSecondReader() = runBlocking { cases().nativeReadDeadlineLeavesTimeForAnAuthorizedSecondReader() }

    @Test fun secondReaderIsUsedOnlyWhenAPageCouldNotBeReached() = runBlocking { cases().secondReaderIsUsedOnlyWhenAPageCouldNotBeReached() }

    @Test fun proPacketSharesCapacityAndPreservesDisputedFigures() = cases().proPacketSharesCapacityAndPreservesDisputedFigures()

    @Test fun instantPreviewsReachProAfterRestartWithoutGrantPromotion() = runBlocking { cases().instantPreviewsReachProAfterRestartWithoutGrantPromotion() }

    @Test fun randomizedEffortOrderRecoversOnlyEligibleEvidence() = runBlocking { cases().randomizedEffortOrderRecoversOnlyEligibleEvidence() }

    @Test fun parallelSearchUsesUnspentSlotsForOtherApprovedEnginesBeforeRetry() = runBlocking { cases().parallelSearchUsesUnspentSlotsForOtherApprovedEnginesBeforeRetry() }

    @Test fun hostOnCooldownLeavesLastReadForAnotherPublisher() = runBlocking { cases().hostOnCooldownLeavesLastReadForAnotherPublisher() }

    @Test fun localDenialsKeepTheFinalPhysicalPageForAnotherPublisher() = runBlocking { cases().localDenialsKeepTheFinalPhysicalPageForAnotherPublisher() }

    @Test fun nestedReadTimeoutPreservesSiblingAndCallerCancellation() = runBlocking { cases().nestedReadTimeoutPreservesSiblingAndCallerCancellation() }

    @Test fun preflightHealthAndUnsentRequestsPreserveBothPhysicalSlots() = runBlocking { cases().preflightHealthAndUnsentRequestsPreserveBothPhysicalSlots() }

    @Test fun healthyColdEngineGetsEnoughTimeAndCooldownExpires() = runBlocking { cases().healthyColdEngineGetsEnoughTimeAndCooldownExpires() }

    @Test fun proReadsTwoOriginsAndStopsAfterUsefulCorroboration() = runBlocking { cases().proReadsTwoOriginsAndStopsAfterUsefulCorroboration() }

    @Test fun authorizedReaderSurvivesProviderSchemaDeferralAndOwnsAcquisition() = runBlocking { cases().authorizedReaderSurvivesProviderSchemaDeferralAndOwnsAcquisition() }

    @Test fun insufficientFocusedLookupsReachHealthyThirdEngineWithinSharedEffort() = runBlocking { cases().insufficientFocusedLookupsReachHealthyThirdEngineWithinSharedEffort() }

    @Test fun adequateFocusedEvidenceAvoidsUnneededWorkAtEveryEffort() = runBlocking { cases().adequateFocusedEvidenceAvoidsUnneededWorkAtEveryEffort() }

    @Test fun aggregatePreservesDeclaredSourceOriginForAcquisitionAssessment() = runBlocking { cases().aggregatePreservesDeclaredSourceOriginForAcquisitionAssessment() }

    @Test fun appOwnsLegacyAcquisitionWithoutAnEffortOverride() = runBlocking { cases().appOwnsLegacyAcquisitionWithoutAnEffortOverride() }

    @Test fun readerHistorySeparatesNavigationOriginsFromPublishers() = runBlocking { cases().readerHistorySeparatesNavigationOriginsFromPublishers() }

    @Test fun readerFailuresKeepIndependentAlternativesWithinLimits() = runBlocking { cases().readerFailuresKeepIndependentAlternativesWithinLimits() }

    @Test fun readerStopsOnSharedBudgetAndAuthorityInvalidation() = runBlocking { cases().readerStopsOnSharedBudgetAndAuthorityInvalidation() }

    @Test fun exhaustedReaderCallsStopBeforeTheNextTraceAfterTimeout() = runBlocking { cases().exhaustedReaderCallsStopBeforeTheNextTraceAfterTimeout() }

    @Test fun proInvestigatesPageOnlyConflictsOnceAndKeepsTheDispute() = runBlocking { cases().proInvestigatesPageOnlyConflictsOnceAndKeepsTheDispute() }

    @Test fun proStopsRepeatedCopiesWithoutCountingThemAsIndependent() = runBlocking { cases().proStopsRepeatedCopiesWithoutCountingThemAsIndependent() }

    @Test fun taskSensitiveDepthGrowsAndStopsAfterEnoughEvidence() = runBlocking { cases().taskSensitiveDepthGrowsAndStopsAfterEnoughEvidence() }

    @Test fun constrainedPageBudgetCannotBecomeACompletedBroadInvestigation() = runBlocking { cases().constrainedPageBudgetCannotBecomeACompletedBroadInvestigation() }

    @Test fun readFailuresAndBudgetStopsRemainExplicitEvidenceGaps() = runBlocking { cases().readFailuresAndBudgetStopsRemainExplicitEvidenceGaps() }

    @Test fun unavailableReaderDoesNotClaimReadOrIndependentVerification() = runBlocking { cases().unavailableReaderDoesNotClaimReadOrIndependentVerification() }

    @Test fun offlineRequestCannotReachAggregateOrReader() = runBlocking { cases().offlineRequestCannotReachAggregateOrReader() }

    @Test fun scopedSearchNeverPromotesLocalMaterialOrARestrictedFollowup() = cases().scopedSearchNeverPromotesLocalMaterialOrARestrictedFollowup()

    @Test fun normalizedRetrievalEnvelopeDeliversSourcesAndCapturedPageEvidence() = runBlocking { cases().normalizedRetrievalEnvelopeDeliversSourcesAndCapturedPageEvidence() }

    @Test fun settledSearchFailuresProduceQualifiedPartialPackets() = runBlocking { cases().settledSearchFailuresProduceQualifiedPartialPackets() }

    @Test fun spentSearchAllowanceNeverLooksLikeMissingEnginesOrDispatchesAgain() = runBlocking { cases().spentSearchAllowanceNeverLooksLikeMissingEnginesOrDispatchesAgain() }

    @Test fun searchAllowanceFailureNamesTheLimitAndPreservesTheOriginalCause() = runBlocking { cases().searchAllowanceFailureNamesTheLimitAndPreservesTheOriginalCause() }

    @Test fun searchRecoveryVetoesAndUnresolvedDebtSurviveTheChatBoundary() = runBlocking { cases().searchRecoveryVetoesAndUnresolvedDebtSurviveTheChatBoundary() }

    @Test fun unresolvedSearchSourcesNeverBecomeReusableInstantEvidence() = runBlocking { cases().unresolvedSearchSourcesNeverBecomeReusableInstantEvidence() }

    @Test fun unresolvedPartialSourcesStopProVerificationAndPageReadsBeforeTheWriter() = runBlocking { cases().unresolvedPartialSourcesStopProVerificationAndPageReadsBeforeTheWriter() }

    @Test fun settledEmptyAggregateKeepsNoResultsGuidance() = runBlocking { cases().settledEmptyAggregateKeepsNoResultsGuidance() }

    @Test fun smallWriterPacketKeepsBothSourcesWhenVerificationRunsOut() = runBlocking { cases().smallWriterPacketKeepsBothSourcesWhenVerificationRunsOut() }

    @Test fun verificationDebtPreservesChildCauseAndBlocksPageAcquisition() = runBlocking { cases().verificationDebtPreservesChildCauseAndBlocksPageAcquisition() }

    @Test fun pageDebtStopsFurtherReadsAndPreservesEarlierEvidence() = runBlocking { cases().pageDebtStopsFurtherReadsAndPreservesEarlierEvidence() }

    @Test fun laterReconciliationEvictsReusablePreviewsAcrossEffortLevels() = runBlocking { cases().laterReconciliationEvictsReusablePreviewsAcrossEffortLevels() }

    @Test fun normalizedRetrievalSourcesRemainEligibleForAuthorizedInstantReuse() = runBlocking { cases().normalizedRetrievalSourcesRemainEligibleForAuthorizedInstantReuse() }

    @Test fun contextFittingUsesRequestedSourceLimitAndDeeperPassages() {
        cases().contextFittingUsesRequestedSourceLimitAndDeeperPassages()
    }

    @Test fun trustedReadOnlyPartialSearchUsesOnlySettledSourcesWithoutCachingOrReplay() = runBlocking { cases().trustedReadOnlyPartialSearchUsesOnlySettledSourcesWithoutCachingOrReplay() }

    @Test fun unresolvedTimeoutCannotRetainSuccessfulSiblingsAcrossSearches() = runBlocking { cases().unresolvedTimeoutCannotRetainSuccessfulSiblingsAcrossSearches() }

    @Test fun mixedEffectsRevocationAndUnsupportedReceiptsCannotUsePartialReadEvidence() = runBlocking { cases().mixedEffectsRevocationAndUnsupportedReceiptsCannotUsePartialReadEvidence() }

    @Test fun cancellationAfterReadAggregationCannotPublishLatePartialEvidence() = runBlocking { cases().cancellationAfterReadAggregationCannotPublishLatePartialEvidence() }

    @Test fun typedCompactionRetainsConcurrentUnicodeAndCapacityFixtures() = cases().typedCompactionRetainsConcurrentUnicodeAndCapacityFixtures()

    @Test fun tinyEvidenceCapacityNeverThrowsOrExceedsItsAcceptedBound() = cases().tinyEvidenceCapacityNeverThrowsOrExceedsItsAcceptedBound()

    @Test fun blankPageTextKeepsPreviewAndCompleteQualifiedClaimAheadOfDiscovery() = cases().blankPageTextKeepsPreviewAndCompleteQualifiedClaimAheadOfDiscovery()

    @Test fun excerptsPreserveAdjacentTextAndWholeSentences() = cases().excerptsPreserveAdjacentTextAndWholeSentences()

    @Test fun tightWriterCapacityKeepsCitationsBeforeOptionalAnswerStyle() = runBlocking { cases().tightWriterCapacityKeepsCitationsBeforeOptionalAnswerStyle() }

    @Test fun cachedEvidenceCapacityFailureKeepsSourcesAndNeverOpensTheWriter() = runBlocking { cases().cachedEvidenceCapacityFailureKeepsSourcesAndNeverOpensTheWriter() }

    @Test fun manyShortSentencesStayBoundedWithoutRepeatedPacketRendering() = cases().manyShortSentencesStayBoundedWithoutRepeatedPacketRendering()

    @Test fun anExactPreviewFitDoesNotSpendSpaceOnAnUnusedPartialMarker() {
        cases().anExactPreviewFitDoesNotSpendSpaceOnAnUnusedPartialMarker()
    }

    @Test fun unfitPagePassageKeepsItsPreviewWithoutClaimingAPageRead() = runBlocking { cases().unfitPagePassageKeepsItsPreviewWithoutClaimingAPageRead() }

    @Test fun malformedAndFailedPageBodiesCannotBecomeEvidence() = runBlocking { cases().malformedAndFailedPageBodiesCannotBecomeEvidence() }

    @Test fun completedPageCaptureClearsPreviewTruncationButRetainsRealPageLimits() = runBlocking { cases().completedPageCaptureClearsPreviewTruncationButRetainsRealPageLimits() }

    @Test fun evidenceCharacterAllowanceHonorsUtf8AndContextCeilings() {
        cases().evidenceCharacterAllowanceHonorsUtf8AndContextCeilings()
    }
}
