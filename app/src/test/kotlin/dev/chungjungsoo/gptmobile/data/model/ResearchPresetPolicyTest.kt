package dev.chungjungsoo.gptmobile.data.model

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.research.ResearchIntelligencePolicy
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
        IntelligenceEffort.MEDIUM to 8,
        IntelligenceEffort.BALANCED to 10,
        IntelligenceEffort.DEEP to 30,
        IntelligenceEffort.PRO to 100,
        IntelligenceEffort.ULTRA to 100
    )

    @Test
    fun newResearchFollowsTheSelectedChatProfileAcrossDepthsAndInstallationVersions() {
        val first = PlatformV2(uid = "first", name = "Same name", model = "first-model")
        val chosen = first.copy(uid = "chosen", model = "chosen-model")
        val oldDefault = ResearchIntelligenceSettings(wallDeadlineSeconds = 1200)
        val fresh = ResearchFeatureSettings()
        assertEquals(RetrievalProfileMode.ACTIVE_CHAT, fresh.intelligence?.defaultProfile?.mode)
        for (settings in listOf(fresh, fresh.copy(intelligence = null), fresh.copy(intelligence = oldDefault))) {
            val features = AppFeatureSettings(researchFeature = settings)
            for (effort in IntelligenceEffort.entries.take(6)) {
                val launch = MultiSearchResearchSelection().withEffortPreset(effort)
                val resolved = ResearchIntelligenceResolver.resolve(features, 1, ChatMcpToolConfig(research = launch))
                val policy = ResearchIntelligencePolicy.freeze(resolved.settings, chosen, listOf(first, chosen), emptySet(), 1000)
                assertEquals(RetrievalProfileMode.ACTIVE_CHAT, policy.worker.selection.mode)
                assertEquals(chosen.uid, policy.worker.profileUid)
                assertEquals(policy.worker, policy.examiner)
                assertEquals(policy.worker, policy.writer)
                assertNull(policy.fallback)
                assertFalse(policy.cloudProcessingAllowed)
                assertEquals(settings.intelligence?.wallDeadlineSeconds ?: 900, resolved.settings?.wallDeadlineSeconds)
            }
        }
        assertEquals(RetrievalProfileMode.GATEWAY, oldDefault.defaultProfile.mode)
    }

    @Test
    fun restoredDefaultsFollowTheSelectedProfileWithoutMovingExplicitOrAcceptedGatewayWork() {
        val first = PlatformV2(uid = "one", name = "Same", model = "one")
        val second = first.copy(uid = "two", model = "two")
        val gateway = first.copy(uid = "gateway", compatibleType = ClientType.LLAMA, model = "private", apiUrl = "http://192.168.1.2:8090")
        val profiles = listOf(gateway, second, first)
        val verified = setOf(gateway.uid)
        val previous = ResearchIntelligenceSettings(wallDeadlineSeconds = 1200, pageAttemptLimit = 140, cloudBudgetMicros = 250_000L)
        val accepted = ResearchIntelligencePolicy.freeze(previous, first, profiles, verified, 1000).serializedJson()
        val plugin = mapOf(ToolPluginId.DEEP_RESEARCH to true)
        assertEquals(IntelligenceEffort.entries.take(6).toSet(), targets.keys)
        for ((level, target) in targets) {
            for (active in listOf(first, second)) {
                val launch = MultiSearchResearchSelection(scope = ResearchContentScope.WEB_ONLY).withEffortPreset(level)
                for (settings in listOf(previous, previous.explicit())) {
                    val saved = launch.copy(intelligence = settings)
                    val original = AppFeatureSettings(
                        toolPluginStates = plugin,
                        profileBehavior = mapOf(active.uid to ProfileBehaviorSettings(toolPluginStates = plugin)),
                        conversationResearch = mapOf(5 to saved)
                    )
                    val restored = FeatureSettingsJson.decode(Json.encodeToString(original))
                    for (draft in listOf(launch, restored.conversationResearch.getValue(5))) {
                        assertNull(researchReadinessReason(draft, restored, active.uid, true))
                        assertNotNull(researchReadinessReason(draft, restored, active.uid, false))
                        val sourceGoal = effectiveResearchPlan(restored, active.uid, draft).sourceGoal
                        assertEquals(target, sourceGoal)
                        val resolved = ResearchIntelligenceResolver.resolve(restored, 5, ChatMcpToolConfig(research = draft))
                        val policy = ResearchIntelligencePolicy.freeze(resolved.settings, active, profiles, verified, 2000, sourceGoal = sourceGoal)
                        val expectedWorker = if (settings.provenance == ResearchPolicyProvenance.EXPLICIT) gateway else active
                        assertEquals(expectedWorker.uid, policy.worker.profileUid)
                        assertEquals(expectedWorker.model, policy.worker.model)
                        assertEquals(active.uid, policy.writer.profileUid)
                        assertEquals(target, policy.sourceGoal)
                        assertEquals(1_200_000L, policy.deadlineAtMillis - policy.acceptedAtMillis)
                        assertEquals(140, policy.pageAttemptLimit)
                        assertEquals(250_000L, policy.cloudBudgetMicros)
                        assertFalse(policy.cloudProcessingAllowed)
                        assertEquals(policy, ResearchIntelligencePolicy.decode(policy.serializedJson()))
                    }
                    assertEquals(saved, restored.conversationResearch.getValue(5))
                }
            }
        }
        assertEquals(gateway.uid, ResearchIntelligencePolicy.decode(accepted).worker.profileUid)
        assertEquals(accepted, ResearchIntelligencePolicy.decode(accepted).serializedJson())
    }

    @Test
    fun queuedBriefKeepsReviewedProcessingWriterAndDeadlineAfterDefaultsChange() {
        val selected = PlatformV2(uid = "selected", name = "Same name", model = "selected-model")
        val replacement = selected.copy(uid = "replacement", model = "other-model")
        val saved = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, replacement.uid)
        val alternate = ResearchIntelligenceSettings(defaultProfile = saved, writerProfile = saved, wallDeadlineSeconds = 2400).explicit()
        val initial = ResearchIntelligenceSettings.forNewResearch().copy(wallDeadlineSeconds = 600)
        for (level in IntelligenceEffort.entries.take(6)) {
            val draft = MultiSearchResearchSelection().withEffortPreset(level)
            val queued = draft.withReviewedDefaults(initial)
            val restored = Json.decodeFromString<MultiSearchResearchSelection>(Json.encodeToString(queued))
            val changed = AppFeatureSettings(
                researchFeature = ResearchFeatureSettings(intelligence = alternate),
                conversationResearch = mapOf(7 to draft.copy(intelligence = alternate))
            )
            val resolved = ResearchIntelligenceResolver.resolve(changed, 7, ChatMcpToolConfig(research = restored))
            val policy = ResearchIntelligencePolicy.freeze(resolved.settings, selected, listOf(selected, replacement), emptySet(), 1000)
            assertEquals(selected.uid, policy.worker.profileUid)
            assertEquals(selected.uid, policy.writer.profileUid)
            assertEquals(600, resolved.settings?.wallDeadlineSeconds)
            assertEquals(level, restored.effortPreset)
            assertEquals(targets[level], restored.presetSourceTarget)
            assertNull(draft.intelligence)
            assertEquals(alternate, draft.copy(intelligence = alternate).withReviewedDefaults(initial).intelligence)
        }
    }

    @Test
    fun aFrozenDefaultCannotOverrideChangedPaperPermissionsOrRoutes() {
        val current = MultiSearchResearchSelection(scope = ResearchContentScope.PAPERS_ONLY).withEffortPreset(IntelligenceEffort.PRO)
        val defaults = ResearchIntelligenceSettings.forNewResearch()
        val queued = current.withReviewedDefaults(defaults)
        val linked = queued.copy(continuation = ResearchContinuation("report", 2, "2:1", "question"))
        assertTrue(current.matchesResearchTurn(linked, defaults))
        assertTrue(current.matchesResearchTurn(queued, null))
        assertFalse(current.copy(researchToggle = false).matchesResearchTurn(queued, defaults))
        assertFalse(current.copy(scope = ResearchContentScope.WEB_ONLY).matchesResearchTurn(queued, defaults))
        assertFalse(current.copy(gatewayConnectionUid = "other").matchesResearchTurn(queued, defaults))
        assertFalse(current.copy(enabledProviders = setOf("other")).matchesResearchTurn(queued, defaults))
        assertFalse(current.matchesResearchTurn(queued, ResearchIntelligenceSettings().explicit()))
        assertFalse(current.matchesResearchTurn(queued, defaults.copy(cloudBudgetMicros = 0)))
        assertFalse(current.withEffortPreset(IntelligenceEffort.ULTRA).matchesResearchTurn(queued, defaults))
        val legacy = current.copy(effortPreset = null)
        assertEquals(legacy, legacy.withReviewedDefaults(defaults))
        assertNull(current.copy(researchToggle = false).withReviewedDefaults(defaults).intelligence)
    }

    @Test
    fun explicitResearchProcessingWinsOverTheInheritedChatProfile() {
        val launch = MultiSearchResearchSelection().withEffortPreset(IntelligenceEffort.PRO)
        val gateway = ResearchIntelligenceSettings(defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.GATEWAY)).explicit()
        val chosen = gateway.copy(defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, "worker"))
        val features = AppFeatureSettings(
            researchFeature = ResearchFeatureSettings(intelligence = gateway),
            conversationResearch = mapOf(4 to launch.copy(intelligence = chosen))
        )
        fun selected(id: Int, task: MultiSearchResearchSelection = launch) =
            ResearchIntelligenceResolver.resolve(features, id, ChatMcpToolConfig(research = task)).settings?.defaultProfile
        assertEquals(gateway.defaultProfile, selected(3))
        assertEquals(chosen.defaultProfile, selected(4))
        assertEquals(gateway.defaultProfile, selected(4, launch.copy(intelligence = gateway)))
    }

    @Test
    fun changingProcessingKeepsTheSelectedAnswererUnlessAWriterWasChosen() {
        val answerer = PlatformV2(uid = "chat", name = "Chat", model = "chat-model")
        val worker = answerer.copy(uid = "processing", model = "reader")
        val writer = answerer.copy(uid = "custom", model = "writer")
        val profiles = listOf(worker, answerer, writer)
        val settings = ResearchIntelligenceSettings(defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, worker.uid)).explicit()
        fun freeze(preferences: ResearchIntelligenceSettings, combined: String? = null): ResearchIntelligencePolicy {
            val launch = MultiSearchResearchSelection(intelligence = preferences).withEffortPreset(IntelligenceEffort.BALANCED)
            val resolved = ResearchIntelligenceResolver.resolve(AppFeatureSettings(), 1, ChatMcpToolConfig(research = launch), combinedWriterUid = combined)
            return ResearchIntelligencePolicy.freeze(resolved.settings, answerer, profiles, emptySet(), 1000)
        }
        val changedClock = freeze(settings.copy(wallDeadlineSeconds = 1200))
        assertEquals(worker.uid, changedClock.worker.profileUid)
        assertEquals(answerer.uid, changedClock.writer.profileUid)
        assertEquals(writer.uid, freeze(settings, writer.uid).writer.profileUid)
        val explicit = settings.copy(writerProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, writer.uid))
        assertEquals(writer.uid, freeze(explicit, answerer.uid).writer.profileUid)
    }

    @Test
    fun gatewayProbesStayWithinTheSelectedRoutes() {
        val current = ResearchIntelligenceSettings(defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.ACTIVE_CHAT))
        assertTrue(current.needsGatewayProbe("main", "main"))
        assertFalse(current.needsGatewayProbe("other", "main"))
        val saved = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, "other")
        assertTrue(current.copy(writerProfile = saved).needsGatewayProbe("other", "main"))
        assertFalse(current.copy(defaultProfile = saved).needsGatewayProbe("main", "main"))
        assertTrue(current.copy(fallbackProfile = RetrievalProfileSelection()).needsGatewayProbe("other", "main"))
        assertFalse(current.copy(defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.DEVICE_LOCAL)).needsGatewayProbe("main", "main"))
    }

    @Test
    fun everyScopeAndProfileSharesOneGoalIndependentOfTimeAndOldManualLimits() {
        val limits = ResearchUserLimits(maxRequests = 7, maxActiveMillis = 180_000)
        val defaults = DeepResearchSettings(customSourceTarget = 321, sourceSafetyCap = 1, userLimits = limits, reviewEvidence = false)
        val features = AppFeatureSettings(delegation = ModelDelegationSettings(deepResearch = defaults))
        for (effort in IntelligenceEffort.entries.take(6)) {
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
    fun disabledGlobalResearchIntelligenceStopsEveryPresetBeforeStartingEvenWithSavedRunOptions() {
        val plugin = mapOf(ToolPluginId.DEEP_RESEARCH to true)
        val features = AppFeatureSettings(toolPluginStates = plugin, profileBehavior = mapOf("a" to ProfileBehaviorSettings(toolPluginStates = plugin)))
        val off = features.copy(researchFeature = ResearchFeatureSettings(intelligence = ResearchIntelligenceSettings(enabled = false)))
        val legacy = features.copy(researchFeature = ResearchFeatureSettings(intelligence = null))
        val web = MultiSearchResearchSelection(scope = ResearchContentScope.WEB_ONLY, intelligence = ResearchIntelligenceSettings.forNewResearch())
        for (effort in IntelligenceEffort.entries.take(6)) {
            val launch = web.withEffortPreset(effort)
            assertEquals("Enable Research intelligence in settings", researchReadinessReason(launch, off, "a", true))
            assertNull(researchReadinessReason(launch, legacy, "a", true))
            assertNull(researchReadinessReason(launch, features, "a", true))
        }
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
