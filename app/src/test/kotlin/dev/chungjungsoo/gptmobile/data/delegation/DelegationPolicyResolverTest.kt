package dev.chungjungsoo.gptmobile.data.delegation

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.ConversationDelegationSettings
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DelegationPolicyResolverTest {
    @Test fun automaticFallbackRequiresExplicitPolicyAndPinnedHelperConsent() {
        val pinned = ModelDelegationSettings(targetProfileUid = "chosen-helper")
        assertTrue(DelegationPolicyResolver.allowsAutomaticFallback(pinned))
        assertTrue(DelegationPolicyResolver.allowsAutomaticFallback(pinned.copy(fallbackPolicy = DelegationFallback.APPROVED_ORDER)))
        for (policy in listOf(DelegationFallback.NONE, DelegationFallback.ASK)) {
            assertFalse(DelegationPolicyResolver.allowsAutomaticFallback(pinned.copy(fallbackPolicy = policy)))
            assertFalse(DelegationPolicyResolver.allowsAutomaticFallback(pinned.copy(targetProfileUid = "", fallbackPolicy = policy)))
        }
        assertFalse(DelegationPolicyResolver.allowsAutomaticFallback(pinned.copy(fallbackToAnotherProfile = false)))
        assertFalse(DelegationPolicyResolver.allowsAutomaticFallback(pinned.copy(fallbackToAnotherProfile = false, fallbackPolicy = DelegationFallback.APPROVED_ORDER)))
        assertTrue(DelegationPolicyResolver.allowsAutomaticFallback(pinned.copy(targetProfileUid = "", fallbackToAnotherProfile = false)))
    }

    @Test fun conversationPinCannotInheritAnAutomaticSwitchFromGlobalPolicy() {
        val defaults = ModelDelegationSettings(enabled = true, fallbackPolicy = DelegationFallback.APPROVED_ORDER)
        val pinned = ConversationDelegationSettings(true, "chosen-helper").applyTo(defaults)
        assertFalse(DelegationPolicyResolver.allowsAutomaticFallback(pinned))
    }

    @Test fun narrowerScopesNeverEnableAMasterOrGrantCloudPermission() {
        val features = AppFeatureSettings(delegation = ModelDelegationSettings(enabled = false))
        val chat = ConversationDelegationSettings(true, allowRemoteWorker = true, cloudPermission = ScopedPermission.ALLOW)
        assertFalse(DelegationPolicyResolver.resolve(features, "primary", chat).enabled)
        assertFalse(DelegationPolicyResolver.resolve(features, "primary", chat).remoteWorkersAllowed())
        val global = features.copy(delegation = features.delegation.copy(enabled = true).withRemoteWorkersAllowed(true))
        assertFalse(DelegationPolicyResolver.resolve(global, "primary", chat).enabled)
        val participating = global.copy(profileBehavior = mapOf("primary" to ProfileBehaviorSettings(delegationEnabled = true)))
        assertTrue(DelegationPolicyResolver.resolve(participating, "primary", chat).enabled)
        assertFalse(DelegationPolicyResolver.resolve(participating, "primary", chat.copy(cloudPermission = ScopedPermission.DENY)).remoteWorkersAllowed())
    }

    @Test fun missingFixedTargetNeverBecomesAutomatic() {
        val defaults = ModelDelegationSettings(enabled = true).normalized()
        val fixed = ConversationDelegationSettings(true, selectionMode = WorkerSelectionMode.FIXED)
        assertFalse(fixed.applyTo(defaults).enabled)
    }

    @Test fun migrationPreservesLegacyEffectiveCapsThenExplicitCapsWin() {
        val old = ModelDelegationSettings(processingOwnership = 0, maxLocalModelCalls = 2, allowRemoteWorkers = true)
        val migrated = old.normalized()
        assertEquals(old.effectiveLocalModelCalls(), migrated.effectiveLocalModelCalls())
        assertTrue(migrated.remoteWorkersAllowed())
        assertEquals(2, migrated.copy(maxLocalModelCalls = 2).withDelegationAmount(100).effectiveLocalModelCalls())
    }

    @Test fun approvedOrderAndModelIndependenceUseIdentity() {
        val first = PlatformV2(uid = "a", name = "Same label", model = "model-a", apiUrl = "http://localhost:8080")
        val second = first.copy(uid = "b", model = "model-b")
        val excluded = first.copy(uid = "c", model = "model-c")
        val policy = ModelDelegationSettings(approvedWorkerUids = listOf("b", "a"))
        assertEquals(listOf("b", "a"), DelegationPolicyResolver.ranked(listOf(first, second, excluded), policy).map { it.uid })
        assertFalse(DelegationPolicyResolver.sameModel(first, second))
        assertTrue(DelegationPolicyResolver.sameModel(first, first.copy(uid = "alias")))
        assertEquals(ModelIndependence.UNKNOWN, CanonicalModelIdentity.independence(first, first.copy(uid = "alias")))
        assertFalse(DelegationPolicyResolver.sameModel(first, first.copy(uid = "other-deployment", apiUrl = "http://localhost:9090")))
    }

    @Test fun implicitServerModelsAreOnlyAllowedOnPrivateEndpointsWithoutRequiredReview() {
        val policy = ModelDelegationSettings(enabled = true).withRemoteWorkersAllowed(true).normalized()
        val required = policy.copy(reviewerEnabled = true, reviewMode = DelegationReviewMode.REQUIRED)
        for (type in listOf(ClientType.LLAMA, ClientType.OLLAMA)) {
            val local = PlatformV2(name = "Private server", compatibleType = type, apiUrl = "http://localhost:8080")
            val remote = local.copy(apiUrl = "https://example.org")
            assertEquals(listOf(local), DelegationPolicyResolver.ranked(listOf(local), policy))
            assertEquals(listOf(DelegationBlockReason.MODEL_INDEPENDENCE_UNKNOWN), DelegationPolicyResolver.reasons(local, required))
            assertEquals(listOf(DelegationBlockReason.MISSING_MODEL), DelegationPolicyResolver.reasons(remote, policy))
        }
    }

    @Test fun requiredReviewSkipsUnidentifiedHelpersWithoutOverridingFixedSelection() {
        val writer = PlatformV2(uid = "writer", name = "Writer", model = "gpt-4.1")
        val alias = writer.copy(uid = "alias", name = "Unresolved", model = "private-model", apiUrl = "http://localhost:8080")
        val blank = alias.copy(uid = "blank", model = " ")
        val helper = writer.copy(uid = "worker", name = "Helper", model = "gpt-5-mini")
        val reviewer = writer.copy(uid = "reviewer", name = "Reviewer", model = "gpt-5")
        val profiles = listOf(blank, alias, helper, reviewer)
        val policy = ModelDelegationSettings(
            enabled = true,
            approvedWorkerUids = listOf(blank.uid, alias.uid, helper.uid),
            reviewMode = DelegationReviewMode.REQUIRED
        ).withRemoteWorkersAllowed(true).normalized()
        assertEquals(listOf(DelegationBlockReason.MISSING_MODEL), DelegationPolicyResolver.reasons(blank, policy))
        assertEquals(listOf(DelegationBlockReason.MODEL_INDEPENDENCE_UNKNOWN), DelegationPolicyResolver.reasons(alias, policy))
        val automatic = DelegationAdmissionResolver.resolve(policy, profiles, writer)
        assertFalse(automatic.blocked)
        assertEquals(helper, automatic.worker)
        assertEquals(reviewer, automatic.reviewer)
        assertTrue(DelegationPolicyResolver.preview(policy, profiles, writer).contains("Helper: Helper"))
        val fixed = policy.copy(targetProfileUid = alias.uid, fallbackPolicy = DelegationFallback.NONE)
        val blocked = DelegationAdmissionResolver.resolve(fixed, profiles, writer)
        assertTrue(blocked.blocked)
        assertNull(blocked.worker)
        val bestEffort = DelegationAdmissionResolver.resolve(policy.copy(reviewMode = DelegationReviewMode.BEST_EFFORT), profiles, writer)
        assertFalse(bestEffort.blocked)
        assertEquals(alias, bestEffort.worker)
        assertNull(bestEffort.reviewer)
    }

    @Test fun templatesRoundTripAllGlobalOutputLimitsAndRetainReviewPolicy() {
        val defaults = ModelDelegationSettings(
            enabled = true,
            targetProfileUid = "chosen",
            reviewerProfileUid = "reviewer",
            approvedWorkerUids = listOf("another"),
            reviewMode = DelegationReviewMode.REQUIRED,
            templateRole = DelegationTemplate.Role.DOCUMENT_EXTRACTION
        ).withRemoteWorkersAllowed(false).normalized()
        for (output in listOf(64, 65, 127, 128, 4096)) {
            val original = defaults.copy(maxOutputTokens = output)
            val template = DelegationTemplate.decode(DelegationTemplate.encode(DelegationTemplate.from(original)))
            assertEquals(original, template.applyTo(original))
            val applied = template.copy(inputTokens = 1500, reviewRequested = false).applyTo(original)
            assertEquals(original.copy(maxInputTokensPerDelegate = 1500, chunkSizeTokens = 1500, retryChunkSizeTokens = 1500), applied)
            val off = original.copy(reviewerEnabled = false, reviewMode = DelegationReviewMode.OFF)
            assertEquals(off, template.copy(reviewRequested = true).applyTo(off))
        }
        for (invalid in listOf(63, 4097)) {
            assertTrue(runCatching { DelegationTemplate.decode("""{"role":"RESEARCH","outputTokens":$invalid}""") }.isFailure)
        }
    }

    @Test fun importedTemplateIsStrictAndCannotCarryPermissions() {
        val template = DelegationTemplate(role = DelegationTemplate.Role.RESEARCH)
        val original = ModelDelegationSettings(enabled = false, targetProfileUid = "fixed", cloudPermission = ScopedPermission.DENY)
        val applied = DelegationTemplate.decode(DelegationTemplate.encode(template)).applyTo(original)
        assertFalse(applied.enabled)
        assertFalse(applied.remoteWorkersAllowed())
        assertEquals("fixed", applied.targetProfileUid)
        assertTrue(runCatching { DelegationTemplate.decode("""{"schema":1,"role":"RESEARCH","allowRemoteWorkers":true}""") }.isFailure)
    }
}
