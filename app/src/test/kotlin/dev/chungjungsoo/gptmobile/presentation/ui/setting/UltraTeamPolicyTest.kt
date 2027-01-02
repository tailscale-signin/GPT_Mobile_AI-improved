package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.delegation.DelegationAdmissionResolver
import dev.chungjungsoo.gptmobile.data.delegation.DelegationFallback
import dev.chungjungsoo.gptmobile.data.delegation.DelegationPolicyResolver
import dev.chungjungsoo.gptmobile.data.delegation.DelegationReviewMode
import dev.chungjungsoo.gptmobile.data.delegation.ScopedPermission
import dev.chungjungsoo.gptmobile.data.delegation.UltraAgentPolicy
import dev.chungjungsoo.gptmobile.data.delegation.WorkerSelectionMode
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ConversationDelegationSettings
import dev.chungjungsoo.gptmobile.data.model.FeatureSettingsJson
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.UltraAgentSettings
import dev.chungjungsoo.gptmobile.data.model.delegationFor
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UltraTeamPolicyTest {
    private val writer = PlatformV2(uid = "writer", name = "Writer", apiUrl = "https://api.openai.com/v1", model = "gpt-5")
    private val helper = writer.copy(uid = "helper", name = "Helper", model = "gpt-4.1")
    private val reviewer = writer.copy(uid = "review", name = "Check", model = "gpt-4o")
    private val profiles = listOf(writer, helper, reviewer)
    private val policy = ModelDelegationSettings(enabled = true, approvedWorkerUids = listOf(helper.uid))
        .withRemoteWorkersAllowed(true).normalized()
    private val owner = ProfileBehaviorSettings(delegationEnabled = true)
    private val features = AppFeatureSettings(delegation = policy, profileBehavior = mapOf(writer.uid to owner))

    @Test fun savedSearchLimitsCanOnlyNarrowInAParticipatingProfileOrChat() {
        val exact = policy.copy(maxSearchQueries = 1, searchResultsPerEngine = 3, maxPages = 0, crawlDepth = 0, maxPageCharacters = 1201)
        val scoped = features.copy(delegation = exact, profileBehavior = mapOf(writer.uid to owner.copy(researchDepthOverride = 100)))
        val high = ConversationDelegationSettings(enabled = true, researchDepth = 100)
        for (resolved in listOf(scoped.delegationFor(writer.uid), high.applyTo(exact), DelegationPolicyResolver.resolve(scoped, writer.uid, high))) {
            assertEquals(100, resolved.strategy)
            assertEquals(1, resolved.maxSearchQueries)
            assertEquals(3, resolved.searchResultsPerEngine)
            assertEquals(0, resolved.maxPages)
            assertEquals(0, resolved.crawlDepth)
            assertEquals(1201, resolved.maxPageCharacters)
        }
        assertEquals(4, high.copy(researchDepth = 0).applyTo(policy).maxPages)
        assertEquals(14, exact.withStrategy(100).maxPages)
    }

    @Test fun zeroPagesPreventsCrawlerAdmissionAndRevokesAnExistingReadPlan() {
        val team = UltraAgentSettings(enabled = true, allowReadOnlyTools = true)
        val base = policy.copy(approvedWorkerUids = null)
        val demand = UltraAgentPolicy.Demand(research = false, tools = false, suppliedPage = true)
        val before = UltraAgentPolicy.resolve(base, team, writer, profiles, demand).policy
        val limited = base.copy(maxPages = 0)
        val after = UltraAgentPolicy.resolve(limited, team, writer, profiles, demand).policy
        assertTrue(before.taskPlan.steps.any { it.id == "crawler" })
        assertTrue(before.taskPlan.ultraReads)
        assertFalse(UltraAgentPolicy.stillAllowed(before, limited, team))
        assertTrue(after.enabled)
        assertFalse(after.taskPlan.steps.any { it.id == "crawler" })
        assertFalse(after.taskPlan.ultraReads)
    }

    @Test fun legacySpecialistDenialMigratesOnceWithoutGrantingOtherWritersOrCloudAccess() {
        val id = ToolPluginId.MODEL_DELEGATION
        val connection = ToolPluginId.connection("work")
        val legacy = owner.copy(delegationCloudPermission = ScopedPermission.DENY, toolPluginStates = mapOf(id to false, connection to false))
        val saved = features.copy(profileBehavior = mapOf(writer.uid to legacy, reviewer.uid to owner))
        val raw = FeatureSettingsJson.merge(null, features, saved)
        val restored = FeatureSettingsJson.decode(raw)
        val migrated = restored.profileBehavior.getValue(writer.uid)
        assertFalse(migrated.delegationEnabled)
        assertEquals(mapOf(connection to false), migrated.toolPluginStates)
        val resumed = restored.withToolPluginEnabled(id, false).withToolPluginEnabled(id, true)
        assertTrue(resumed.delegationFor(reviewer.uid).enabled)
        val override = ConversationDelegationSettings(enabled = true, targetProfileUid = helper.uid)
        assertFalse(DelegationPolicyResolver.resolve(resumed, writer.uid, override).enabled)
        val optedIn = resumed.copy(profileBehavior = resumed.profileBehavior + (writer.uid to migrated.copy(delegationEnabled = true)))
        val next = FeatureSettingsJson.decode(FeatureSettingsJson.merge(raw, restored, optedIn))
        assertTrue(next.delegationFor(writer.uid).enabled)
        assertEquals(ScopedPermission.DENY, next.delegationFor(writer.uid).cloudPermission)
        assertFalse(next.isToolPluginEnabledForProfile(writer.uid, connection))
    }

    @Test fun serviceAndProfileDenialsPreventDispatchEvenWithAnExplicitChatOverride() {
        val id = ToolPluginId.MODEL_DELEGATION
        val chat = ConversationDelegationSettings(enabled = true, targetProfileUid = helper.uid, cloudPermission = ScopedPermission.ALLOW)
        val blocked = features.withToolPluginEnabled(id, false)
        val sharedOff = features.withProfileToolPluginEnabled(writer.uid, id, false)
        val denied = sharedOff.copy(profileBehavior = mapOf(writer.uid to owner.copy(delegationEnabled = false)))
        for (state in listOf(blocked, sharedOff, denied, denied.withToolPluginEnabled(id, true))) {
            val saved = FeatureSettingsJson.merge(null, features, state)
            val restored = FeatureSettingsJson.decode(saved)
            assertFalse(DelegationPolicyResolver.resolve(restored, writer.uid, chat).enabled)
            assertEquals(policy, restored.delegation)
        }
        val restricted = features.copy(profileBehavior = mapOf(writer.uid to owner.copy(delegationCloudPermission = ScopedPermission.DENY)))
        val local = DelegationPolicyResolver.resolve(restricted, writer.uid, chat)
        assertTrue(local.enabled)
        assertFalse(local.remoteWorkersAllowed())
        assertNull(DelegationAdmissionResolver.resolve(local, profiles, writer).worker)
        assertTrue(DelegationPolicyResolver.resolve(features, writer.uid, chat).remoteWorkersAllowed())
    }

    @Test fun automaticReviewUsesADistinctModelAndPreviewReflectsTheSameDecision() {
        val required = policy.copy(reviewerEnabled = true, reviewMode = DelegationReviewMode.REQUIRED)
        val roles = DelegationAdmissionResolver.resolve(required, profiles, writer)
        assertEquals(helper, roles.worker)
        assertEquals(reviewer, roles.reviewer)
        assertFalse(roles.blocked)
        val preview = DelegationPolicyResolver.preview(required, profiles, writer)
        assertTrue(preview.contains("reviewer: Check"))
        assertFalse(preview.contains("pauses preparation"))
        assertTrue(DelegationAdmissionResolver.resolve(required, listOf(writer, helper), writer).blocked)
    }

    @Test fun missingHelperUsesOnlyAuthorizedFallbackAndAnEmptyFixedSelectionNeverSwitches() {
        val selected = policy.copy(selectionMode = WorkerSelectionMode.FIXED, targetProfileUid = "removed")
        for (mode in DelegationFallback.entries) {
            val config = selected.copy(fallbackPolicy = mode, fallbackToAnotherProfile = mode == DelegationFallback.APPROVED_ORDER)
            val allowed = mode == DelegationFallback.APPROVED_ORDER
            val expected = if (allowed) helper else null
            assertEquals(expected, DelegationAdmissionResolver.resolve(config, profiles, writer).worker)
            assertEquals(allowed, DelegationPolicyResolver.preview(config, profiles, writer).contains("Helper: Helper"))
            assertNull(DelegationAdmissionResolver.resolve(config.copy(targetProfileUid = ""), profiles, writer).worker)
        }
    }

    @Test fun reservedGatewaysAreExcludedFromAutomaticAndPinnedSelectionAfterRestoringSettings() {
        val gateway = helper.copy(apiUrl = "http://localhost:8080/v1", model = "gateway-model")
        val key = gatewayExclusiveConnectionKey(gateway.uid, gateway.apiUrl)
        val withGateway = features.copy(gatewayExclusiveConnections = setOf(key))
        val saved = FeatureSettingsJson.merge(null, features, withGateway)
        val scoped = FeatureSettingsJson.decode(saved).delegationFor(writer.uid)
        assertFalse(saved.contains("reservedGatewayConnections"))
        val choices = listOf(gateway, writer, reviewer)
        assertNull(DelegationAdmissionResolver.resolve(scoped, choices, writer).worker)
        assertNull(DelegationAdmissionResolver.resolve(scoped.copy(targetProfileUid = gateway.uid), choices, writer).worker)
        assertEquals(gateway, DelegationAdmissionResolver.resolve(features.delegationFor(writer.uid), choices, writer).worker)
    }
}
