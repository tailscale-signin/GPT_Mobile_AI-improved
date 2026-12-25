package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.ResearchPolicyProvenance
import dev.chungjungsoo.gptmobile.data.model.ResearchReviewRequirement
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileSelection
import dev.chungjungsoo.gptmobile.data.model.RetrievalStrategy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchIntelligencePolicyTest {
    private val active = PlatformV2(uid = "active", name = "Chat", model = "gpt-4.1", apiUrl = "https://api.openai.com/v1")
    private val gateway = PlatformV2(uid = "gateway", name = "Gateway", compatibleType = ClientType.LLAMA, apiUrl = "http://192.168.1.4:8080/v1", model = "qwen3-8b")
    private val profiles = listOf(active, gateway)
    private fun freeze(settings: ResearchIntelligenceSettings? = ResearchIntelligenceSettings(), candidates: List<PlatformV2> = profiles, verified: Set<String> = setOf(gateway.uid), privateSources: Boolean = false) =
        ResearchIntelligencePolicy.freeze(settings, active, candidates, verified, 1000, "permission-1", sourceGoal = 300, privateSourcesOnly = privateSources)

    @Test fun freshDefaultsFreezeSharedLimitsAndSeparateSourceGoal() {
        val policy = freeze()
        assertTrue(policy.enabled)
        assertEquals(gateway.uid, policy.worker.profileUid)
        assertEquals(policy.worker, policy.examiner)
        assertEquals(policy.worker, policy.writer)
        assertNull(policy.fallback)
        assertEquals(8, policy.acquisitionWorkers)
        assertEquals(2, policy.inferenceSlots)
        assertEquals(100, policy.pageAttemptLimit)
        assertEquals(300, policy.sourceGoal)
        assertEquals(500_000L, policy.cloudBudgetMicros)
        assertEquals(RetrievalStrategy.ADAPTIVE, policy.strategy)
        assertEquals(901_000L, policy.deadlineAtMillis)
        assertEquals(20, policy.completionReservePercent)
    }

    @Test fun automaticEffortIsFrozenWithoutChangingLegacyPolicyEncoding() {
        val legacy = freeze()
        assertFalse(legacy.serializedJson().contains("automaticEffort"))
        val policy = legacy.copy(automaticEffort = dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO)
        assertEquals(policy, ResearchIntelligencePolicy.decode(policy.serializedJson()))
        assertEquals(dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO, policy.automaticEffortFor("Investigate historical studies"))
        for (task in listOf("Use 10 peer-reviewed sources", "Use 100+ sources", "Papers: 20", "Compare five studies")) {
            assertTrue(hasExplicitResearchSourceGoal(task))
            assertNull(policy.automaticEffortFor(task))
        }
    }

    @Test fun legacyHasExplicitCompatibilityIdentityAndDoesNotInstallNewRouting() {
        val policy = freeze(null)
        assertFalse(policy.enabled)
        assertEquals(ResearchPolicyProvenance.LEGACY_UNKNOWN, policy.provenance)
        assertEquals(active.uid, policy.worker.profileUid)
    }

    @Test fun privateAddressWithoutVerifiedCapabilityCannotBecomeGatewayOrActiveFallback() {
        val policy = freeze(verified = emptySet())
        assertFalse(policy.worker.available)
        assertNull(policy.worker.profileUid)
        assertNull(policy.fallback)
        assertFalse(policy.writer.available)
    }

    @Test fun selectedUidSurvivesRenameButNotRemovalAmbiguityDisablementOrModelChange() {
        val accepted = freeze().worker
        assertEquals(gateway.uid, accepted.currentProfile(listOf(gateway.copy(name = "Renamed")))?.uid)
        assertNull(accepted.currentProfile(listOf(gateway.copy(uid = "replacement", name = gateway.name))))
        assertNull(accepted.currentProfile(listOf(gateway, gateway.copy(id = 3))))
        assertNull(accepted.currentProfile(listOf(gateway.copy(enabled = false))))
        assertNull(accepted.currentProfile(listOf(gateway.copy(model = "other-model"))))
    }

    @Test fun roundTripKeepsRoutesBudgetAndDeadlineAfterSettingsChange() {
        val accepted = freeze()
        val encoded = accepted.serializedJson()
        val different = freeze(ResearchIntelligenceSettings(defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.ACTIVE_CHAT), cloudBudgetMicros = 0, wallDeadlineSeconds = 60))
        val restored = ResearchIntelligencePolicy.decode(encoded)
        assertEquals(accepted, restored)
        assertEquals(accepted.digest(), restored.digest())
        assertTrue(restored.digest() != different.digest())
        assertEquals(gateway.uid, restored.writer.profileUid)
        assertEquals(500_000L, restored.cloudBudgetMicros)
    }

    @Test fun cloudFallbackAndWriterRequireExplicitAcceptedSelections() {
        val selection = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, active.uid)
        val accepted = freeze(ResearchIntelligenceSettings(fallbackProfile = selection, writerProfile = selection))
        assertEquals(active.uid, accepted.fallback?.profileUid)
        assertEquals(active.uid, accepted.routeForRole(ResearchModelRole.WRITER)?.profileUid)
        assertEquals(gateway.uid, accepted.worker.profileUid)
    }

    @Test fun privateEvidenceBlocksCloudWorkerExaminerReviewerAndWriter() {
        val selection = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, active.uid)
        val accepted = freeze(ResearchIntelligenceSettings(defaultProfile = selection, examinerProfile = selection, reviewerProfile = selection, writerProfile = selection), privateSources = true)
        for (role in ResearchModelRole.entries) assertFalse(accepted.routeForRole(role)?.available == true)
    }

    @Test fun sameCanonicalModelCannotSatisfyRequiredReviewThroughDifferentProfile() {
        val alias = active.copy(uid = "reviewer", name = "Independent-looking name", model = "gpt-4.1-2025-04-14")
        val accepted = freeze(
            ResearchIntelligenceSettings(
                defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, active.uid),
                reviewerProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, alias.uid),
                reviewRequirement = ResearchReviewRequirement.REQUIRED_INDEPENDENT
            ),
            profiles + alias
        )
        assertFalse(accepted.independentReviewAvailable)
        assertEquals("INDEPENDENT_REVIEWER_UNAVAILABLE", accepted.reviewer?.unavailableReason)
    }

    @Test fun distinctCanonicalReviewerCanSatisfySelectionButDoesNotAssertCompletedReview() {
        val reviewer = active.copy(uid = "reviewer", model = "gpt-4o")
        val accepted = freeze(
            ResearchIntelligenceSettings(defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.ACTIVE_CHAT), reviewerProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, reviewer.uid), reviewRequirement = ResearchReviewRequirement.REQUIRED_INDEPENDENT),
            profiles + reviewer
        )
        assertTrue(accepted.independentReviewAvailable)
        assertEquals("openai/gpt-4o", accepted.reviewer?.modelKey)
    }

    @Test fun unsupportedCeilingsAndInvalidFallbackCannotBeAccepted() {
        for (settings in listOf(ResearchIntelligenceSettings(acquisitionWorkers = 9), ResearchIntelligenceSettings(inferenceSlots = 3), ResearchIntelligenceSettings(cloudBudgetMicros = -1), ResearchIntelligenceSettings(fallbackProfile = RetrievalProfileSelection()))) {
            assertTrue(runCatching { freeze(settings) }.isFailure)
        }
    }

    @Test fun differentSelectionNamesResolvingToOneUidDoNotCreateASecondFallback() {
        val policy = freeze(ResearchIntelligenceSettings(fallbackProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, gateway.uid)))
        assertTrue(policy.worker.available)
        assertFalse(policy.fallback?.available == true)
        assertEquals("FALLBACK_SAME_ROUTE", policy.fallback?.unavailableReason)
    }

    @Test fun unsupportedSavedPreferencesFreezeAsInactiveAndNeverBecomeLegacy() {
        val future = kotlinx.serialization.json.Json.decodeFromString<ResearchIntelligenceSettings>("""{"schemaVersion":99,"secretFutureRoute":{"opaque":true}}""")
        val policy = freeze(future)
        assertFalse(policy.enabled)
        assertEquals(ResearchPolicyProvenance.UNSUPPORTED_FUTURE, policy.provenance)
        assertEquals("RESEARCH_POLICY_UNSUPPORTED", policy.worker.unavailableReason)
        assertFalse(policy.worker.available)
        assertEquals(0L, policy.cloudBudgetMicros)
        assertTrue(policy.unsupportedSettingsDigest?.length == 64)
        assertFalse(policy.serializedJson().contains("secretFutureRoute"))
    }
}
