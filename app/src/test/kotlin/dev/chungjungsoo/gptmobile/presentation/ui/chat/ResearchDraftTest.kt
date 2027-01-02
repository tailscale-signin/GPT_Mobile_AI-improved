package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileSelection
import dev.chungjungsoo.gptmobile.data.research.AcceptedResearchTask
import dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState
import dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord
import dev.chungjungsoo.gptmobile.data.research.ResearchIntelligencePolicy
import dev.chungjungsoo.gptmobile.data.research.ResearchNextAction
import dev.chungjungsoo.gptmobile.data.research.researchHash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchDraftTest {
    @Test fun stoppedOrExpiredAcquisitionUsesAFreshDraftWithoutBypassingReview() {
        val profile = PlatformV2(uid = "a", name = "A", model = "model", apiUrl = "https://example.org/v1")
        val policy = ResearchIntelligencePolicy.freeze(ResearchIntelligenceSettings(enabled = true), profile, listOf(profile), emptySet(), 1000, "permission", 300)
        val task = AcceptedResearchTask(
            taskId = researchHash("task:root"), rootWorkId = "root", chatId = 1, originatingUserMessageId = 1,
            taskText = "Research sources", intent = "REQUIRED", participantUids = listOf("a"), primaryUid = "a",
            settingsRevision = "settings", sourceAuthorityRevision = "scope", acceptedAt = 1000, targetSources = 10,
            researchIntelligencePolicyJson = policy.serializedJson()
        )
        val active = ResearchExecutionRecord.accept(task)
        val stopped = active.transition(active.attempt.attemptId, 0, ResearchAttemptState.CANCELLED, 2000)
        assertTrue(stopped.requiresFreshDraft(3000))
        val retry = stopped.copy(attempt = stopped.attempt.copy(state = ResearchAttemptState.FAILED_NO_EVIDENCE, nextAction = ResearchNextAction.RETRY_ACQUISITION))
        assertFalse(retry.requiresFreshDraft(policy.deadlineAtMillis - 1))
        assertTrue(retry.requiresFreshDraft(policy.deadlineAtMillis))
        listOf(ResearchNextAction.RETRY_DELIVERY, ResearchNextAction.RECONCILE_REQUESTS).forEach { action ->
            assertFalse(retry.copy(attempt = retry.attempt.copy(nextAction = action)).requiresFreshDraft(policy.deadlineAtMillis))
        }
    }

    @Test fun oldDepthSnapsToTheClosestStopWithoutOverridingOtherOptions() {
        val policy = ResearchIntelligenceSettings(wallDeadlineSeconds = 1800)
        val selection = MultiSearchResearchSelection(researchToggle = true, scope = ResearchContentScope.WEB_ONLY, intelligence = policy)
        val medium = selection.withEffortPreset(IntelligenceEffort.MEDIUM).forResearchEditor()
        assertEquals(IntelligenceEffort.MEDIUM, medium.effortPreset)
        assertEquals(8, medium.presetSourceTarget)
        val legacy = listOf(IntelligenceEffort.INSTANT, IntelligenceEffort.FAST, IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO)
        listOf(1, 30, 42, 81, 99).forEachIndexed { index, depth ->
            val original = selection.copy(depth = depth)
            val draft = original.forResearchEditor()
            assertEquals(legacy[index], draft.effortPreset)
            assertEquals(listOf(2, 5, 10, 30, 100)[index], draft.presetSourceTarget)
            assertEquals(ResearchContentScope.WEB_ONLY, draft.scope)
            assertEquals(policy, draft.intelligence)
            assertEquals(depth, original.depth)
            assertNull(original.effortPreset)
        }
    }

    @Test fun explicitResearchEffortWinsAndViewingTheDraftCannotTurnResearchOn() {
        val draft = MultiSearchResearchSelection().withEffortPreset(IntelligenceEffort.INSTANT).copy(researchToggle = false)
        val displayed = draft.forResearchEditor(IntelligenceEffort.PRO)
        assertFalse(displayed.researchToggle)
        assertEquals(IntelligenceEffort.INSTANT, displayed.effortPreset)
        assertEquals(2, displayed.presetSourceTarget)
        assertEquals(1, displayed.depth)
    }

    @Test fun processingRouteUsesTheSavedUidAndRejectsMissingDisabledOrAmbiguousProfiles() {
        val first = PlatformV2(uid = "first", name = "Shared name", model = "model")
        val second = first.copy(uid = "second")
        val policy = ResearchIntelligenceSettings(defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, first.uid))
        assertNull(policy.researchRouteIssue(listOf(first, second)))
        assertNotNull(policy.researchRouteIssue(listOf(second)))
        assertNotNull(policy.researchRouteIssue(listOf(first.copy(enabled = false), second)))
        assertNotNull(policy.researchRouteIssue(listOf(first, first)))
        assertTrue(policy.researchRouteIssue(listOf(first.copy(model = " ")))?.startsWith("Processing ·") == true)
        assertNotNull(policy.copy(schemaVersion = Int.MAX_VALUE).researchRouteIssue(listOf(first)))
        assertNull(ResearchIntelligenceSettings().researchRouteIssue(emptyList()))
    }

    @Test fun gatewayPreflightIncludesTheReportWriterButNotAnOptionalFallback() {
        val chat = RetrievalProfileSelection(RetrievalProfileMode.ACTIVE_CHAT)
        val gateway = RetrievalProfileSelection(RetrievalProfileMode.GATEWAY)
        val policy = ResearchIntelligenceSettings(defaultProfile = chat)
        assertNull(policy.researchGatewayRoute())
        assertNull(policy.copy(fallbackProfile = gateway).researchGatewayRoute())
        assertEquals(gateway, policy.copy(writerProfile = gateway).researchGatewayRoute())
        assertEquals(gateway, policy.copy(defaultProfile = gateway, writerProfile = chat).researchGatewayRoute())
        assertEquals(gateway, policy.copy(defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.DEVICE_LOCAL), writerProfile = gateway).researchGatewayRoute())
    }

    @Test fun deviceProcessingAndWritingNeedAnEnabledLocalModel() {
        val local = RetrievalProfileSelection(RetrievalProfileMode.DEVICE_LOCAL)
        val active = PlatformV2(uid = "active", name = "Remote", model = "remote")
        val device = active.copy(uid = "device", compatibleType = ClientType.LITERT_LM, model = "local")
        val policy = ResearchIntelligenceSettings(defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.ACTIVE_CHAT), writerProfile = local)
        for (profiles in listOf(listOf(active), listOf(device.copy(enabled = false)), listOf(device.copy(model = " ")))) {
            assertTrue(policy.researchRouteIssue(profiles)?.startsWith("Who answers ·") == true)
            assertTrue(policy.copy(defaultProfile = local).researchRouteIssue(profiles)?.startsWith("Processing ·") == true)
        }
        assertNull(policy.researchRouteIssue(listOf(active, device)))
        assertNull(policy.copy(defaultProfile = local).researchRouteIssue(listOf(active, device)))
    }

    @Test fun savedWriterMustResolveBeforeAcceptingThePlan() {
        val active = PlatformV2(uid = "active", name = "Shared name", model = "model")
        val writer = active.copy(uid = "writer")
        val policy = ResearchIntelligenceSettings(
            defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.ACTIVE_CHAT),
            writerProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, writer.uid)
        )
        listOf(emptyList(), listOf(writer, writer), listOf(writer.copy(enabled = false)), listOf(writer.copy(model = " "))).forEach { candidates ->
            assertTrue(policy.researchRouteIssue(candidates + active)?.startsWith("Who answers ·") == true)
        }
        assertNull(policy.researchRouteIssue(listOf(active, writer)))
        assertNull(policy.copy(writerProfile = policy.defaultProfile).researchRouteIssue(listOf(active)))
    }
}
