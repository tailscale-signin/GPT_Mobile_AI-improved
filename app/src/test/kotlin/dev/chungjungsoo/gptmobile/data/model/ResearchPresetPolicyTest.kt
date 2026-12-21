package dev.chungjungsoo.gptmobile.data.model

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchFeatureSettings
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchIntelligenceResolver
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchSettingsOrigin
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchPresetPolicyTest {
    private val targets = mapOf(
        IntelligenceEffort.INSTANT to 2,
        IntelligenceEffort.FAST to 5,
        IntelligenceEffort.BALANCED to 10,
        IntelligenceEffort.DEEP to 30,
        IntelligenceEffort.PRO to 100,
        IntelligenceEffort.ULTRA to 100
    )

    @Test
    fun everyScopeAndProfileSharesOneGoalIndependentOfTimeAndOldManualLimits() {
        val limits = ResearchUserLimits(maxRequests = 7, maxActiveMillis = 180_000)
        val defaults = DeepResearchSettings(customSourceTarget = 321, sourceSafetyCap = 1, userLimits = limits, reviewEvidence = false)
        val features = AppFeatureSettings(delegation = ModelDelegationSettings(deepResearch = defaults))
        for (effort in IntelligenceEffort.entries) {
            for (scope in ResearchContentScope.entries) {
                val goal = targets.getValue(effort)
                val launch = MultiSearchResearchSelection(scope = scope).withEffortPreset(effort)
                val first = effectiveResearchPlan(features, "first", launch)
                val extended = launch.copy(intelligence = ResearchIntelligenceSettings(wallDeadlineSeconds = 7200))
                val second = effectiveResearchPlan(features, "second", extended)
                assertTrue(first.active)
                assertEquals(goal, launch.presetSourceTarget)
                assertEquals(goal, first.settings.maxPages)
                assertEquals(goal, first.settings.customSourceTarget)
                assertEquals(goal, first.sourceGoal)
                assertEquals(scope, first.settings.contentScope)
                assertEquals(first.fingerprint, second.fingerprint)
                assertEquals(limits, second.limits)
                assertTrue(second.settings.reviewEvidence)
                assertEquals(7200, extended.applyTo(features.delegation).preparationTimeoutSeconds)
                assertEquals(launch, Json.decodeFromString<MultiSearchResearchSelection>(Json.encodeToString(launch)))
            }
        }
        assertEquals(321, features.delegation.deepResearch.customSourceTarget)
    }

    @Test
    fun explicitLaunchWinsOverSavedRoutingAndEnablesVerificationWithoutAddingPermissions() {
        val previous = ResearchIntelligenceSettings(enabled = false, wallDeadlineSeconds = 120)
        val route = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, "selected")
        val features = AppFeatureSettings(conversationResearch = mapOf(4 to MultiSearchResearchSelection(intelligence = previous)))
        val selection = MultiSearchResearchSelection(
            intelligence = previous.copy(defaultProfile = route, verification = false, cloudBudgetMicros = 0, wallDeadlineSeconds = 540)
        ).withEffortPreset(IntelligenceEffort.FAST)
        val resolved = ResearchIntelligenceResolver.resolve(features, 4, ChatMcpToolConfig(research = selection))
        val policy = requireNotNull(resolved.settings).validated()
        assertEquals(ResearchSettingsOrigin.TASK_OVERRIDE, resolved.origin)
        assertTrue(policy.enabled)
        assertTrue(policy.verification)
        assertEquals(540, policy.wallDeadlineSeconds)
        assertEquals(route, policy.defaultProfile)
        assertEquals(0L, policy.cloudBudgetMicros)
        assertFalse(selection.applyTo(features.delegation).remoteWorkersAllowed())
        assertEquals(previous, features.conversationResearch.getValue(4).intelligence)
    }

    @Test
    fun firstLaunchOnAnOlderInstallationStartsManagedResearchButLeavesOldChatPolicyUntouched() {
        val features = AppFeatureSettings(researchFeature = ResearchFeatureSettings(intelligence = null))
        val legacy = MultiSearchResearchSelection(researchToggle = true, depth = 50)
        val encoded = Json { encodeDefaults = true }.encodeToString(legacy)
        assertFalse(encoded.contains("effortPreset"))
        assertFalse(encoded.contains("continuation"))
        assertEquals(90, effectiveResearchPlan(features, "first", legacy).sourceGoal)
        assertNull(ResearchIntelligenceResolver.resolve(features, 1, ChatMcpToolConfig(research = legacy)).settings)
        val instant = legacy.withEffortPreset(IntelligenceEffort.INSTANT)
        assertTrue(instant.depth > 0)
        assertTrue(requireNotNull(ResearchIntelligenceResolver.resolve(features, 1, ChatMcpToolConfig(research = instant)).settings).enabled)
        val off = instant.copy(researchToggle = false)
        assertEquals(features.delegation, off.applyTo(features.delegation))
        assertNull(ResearchIntelligenceResolver.resolve(features, 1, ChatMcpToolConfig(research = off)).settings)
    }

    @Test
    fun preflightProtectsTheWriterAndMandatoryReviewWindowBeforeDispatch() {
        val plugin = mapOf(ToolPluginId.DEEP_RESEARCH to true)
        val features = AppFeatureSettings(toolPluginStates = plugin, profileBehavior = mapOf("a" to ProfileBehaviorSettings(toolPluginStates = plugin)))
        val web = MultiSearchResearchSelection(scope = ResearchContentScope.WEB_ONLY).withEffortPreset(IntelligenceEffort.INSTANT)
        fun reason(seconds: Int, requirement: ResearchReviewRequirement = ResearchReviewRequirement.PREFERRED_INDEPENDENT) =
            researchReadinessReason(web.copy(intelligence = ResearchIntelligenceSettings(wallDeadlineSeconds = seconds, reviewRequirement = requirement)), features, "a", true)
        assertEquals(900, ResearchIntelligenceSettings().wallDeadlineSeconds)
        assertNotNull(reason(60))
        assertNull(reason(120))
        assertNotNull(reason(180, ResearchReviewRequirement.REQUIRED_INDEPENDENT))
        assertNull(reason(240, ResearchReviewRequirement.REQUIRED_INDEPENDENT))
        assertNull(reason(7200))
        assertNotNull(reason(7201))
    }

    @Test
    fun presetCannotBypassNetworkPluginProfileOrAcademicPermissions() {
        val plugin = mapOf(ToolPluginId.DEEP_RESEARCH to true)
        val behavior = ProfileBehaviorSettings(toolPluginStates = plugin, academicSourcesAllowed = false)
        val settings = AppFeatureSettings(toolPluginStates = plugin, profileBehavior = mapOf("a" to behavior))
        val launch = MultiSearchResearchSelection().withEffortPreset(IntelligenceEffort.PRO)
        val web = launch.copy(scope = ResearchContentScope.WEB_ONLY)
        assertNull(researchReadinessReason(web, settings, "a", true))
        assertNotNull(researchReadinessReason(launch, settings, "a", true))
        assertNotNull(researchReadinessReason(web, settings, "a", false))
        assertNotNull(researchReadinessReason(web, settings.copy(toolPluginStates = mapOf(ToolPluginId.DEEP_RESEARCH to false)), "a", true))
        assertNotNull(researchReadinessReason(web, settings.copy(profileBehavior = mapOf("a" to behavior.copy(researchEnabledOverride = false))), "a", true))
        assertNotNull(researchReadinessReason(web.copy(intelligence = ResearchIntelligenceSettings(schemaVersion = 9)), settings, "a", true))
        assertNull(researchReadinessReason(launch, settings.copy(profileBehavior = mapOf("a" to behavior.copy(academicSourcesAllowed = true))), "a", true))
    }
}
