package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.context.EngineeringMode
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.delegationFor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubChatPolicyTest {
    private val profile = PlatformV2(uid = "p", name = "AI", disableAllTools = true, disableRemoteTools = true, disableLocalTools = true, maxToolCalls = 4, maxTokens = 512)
    private val context = GitHubConversationContext("c", "owner", "repo", "main", "a".repeat(40), "p")
    private val features = AppFeatureSettings()

    @Test fun legacyProfileDecodesIntelligenceDefaultsAndSettingsRoundTripIndependently() {
        val defaults = Json.decodeFromString<GitHubChatProfileOverride>("{}")
        assertEquals(GitHubNextActionMode.ACTIVE, defaults.nextActionPolicy)
        assertTrue(defaults.evidenceElaboration)
        GitHubNextActionMode.entries.forEach { mode ->
            for (elaboration in listOf(true, false)) {
                val saved = defaults.copy(nextActionPolicy = mode, evidenceElaboration = elaboration)
                val restored = Json.decodeFromString<GitHubChatProfileOverride>(Json.encodeToString(saved))
                val configured = features.copy(githubProfileOverrides = mapOf("p" to restored))
                assertEquals(saved, GitHubChatPolicy.settings(configured, "p", context))
                assertEquals(null, GitHubChatPolicy.settings(configured, "p", null))
            }
        }
    }

    @Test fun savedProfilesDefaultToDirectCopilotAndKeepGatewaySeparateFromInference() {
        val decoded = kotlinx.serialization.json.Json.decodeFromString<GitHubChatProfileOverride>("{}")
        assertEquals(GitHubCopilotExecutionOwner.ANDROID_DIRECT, decoded.copilotExecutionOwner)
        assertEquals(null, decoded.engineeringGatewayProfileUid)
        val selected = decoded.copy(copilotExecutionOwner = GitHubCopilotExecutionOwner.GATEWAY, engineeringGatewayProfileUid = "host")
        val configured = features.copy(githubProfileOverrides = mapOf("p" to selected))
        val unchanged = GitHubChatPolicy.platform(profile, configured, context)
        assertEquals(profile.uid, unchanged.uid)
        assertEquals(profile.model, unchanged.model)
        assertEquals(profile.apiUrl, unchanged.apiUrl)
        assertFalse(GitHubCopilotAgentMergePolicy.enabled(configured, 42, context))
    }

    @Test fun newlyPairedProfileUsesAdaptiveCeilingWhileSavedExplicitCapsRemainAuthoritative() {
        val fresh = dev.chungjungsoo.gptmobile.data.pairing.PairedServer(1, "Computer", "LLAMA", "http://192.168.1.4:8080/v1", "selected", 1200).profile(1000).copy(uid = "p")
        assertEquals(Int.MAX_VALUE, fresh.maxToolCalls)
        assertEquals(Int.MAX_VALUE, GitHubChatPolicy.platform(fresh, features, context).maxToolCalls)
        assertFalse(GitHubChatPolicy.platform(fresh, features, context).enabled)
        val limited = features.copy(githubProfileOverrides = mapOf("p" to GitHubChatProfileOverride(unlimitedToolCalls = false)))
        assertEquals(100, GitHubChatPolicy.platform(fresh.copy(maxToolCalls = 100), limited, context).maxToolCalls)
        assertEquals(50, GitHubChatPolicy.platform(fresh.copy(maxToolCalls = 50), limited, context).maxToolCalls)
        val quick = features.copy(githubProfileOverrides = mapOf("p" to GitHubChatProfileOverride(engineeringMode = EngineeringMode.QUICK, unlimitedToolCalls = false)))
        assertEquals(32, GitHubChatPolicy.platform(fresh, quick, context).maxToolCalls)
    }

    @Test fun githubKeepsResearchSelectionWithoutInheritingAnotherProfileThroughHelpers() {
        val configured = features.copy(localAssist = true)
        assertFalse(GitHubChatPolicy.features(configured, "p", context).localAssist)
        assertTrue(configured.localAssist)
        val workers = dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings(enabled = true, reviewerEnabled = true, fallbackToAnotherProfile = true, approvedWorkerUids = listOf("different-profile"))
        val policy = GitHubChatPolicy.delegation(workers, context)
        assertFalse(policy.enabled)
        assertFalse(policy.reviewerEnabled)
        assertFalse(policy.fallbackToAnotherProfile)
        assertEquals(emptyList<String>(), policy.approvedWorkerUids)
        assertSame(workers, GitHubChatPolicy.delegation(workers, null))
        val research = dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection(researchToggle = true, depth = 25)
        val tools = requireNotNull(GitHubChatPolicy.tools(ChatMcpToolConfig(github = context, enabledToolIds = setOf("delegate_to_model", "local_assist_plan"), research = research), configured, "p"))
        assertFalse(tools.isToolEnabled("delegate_to_model"))
        assertFalse(tools.isToolEnabled("local_assist_plan"))
        assertEquals(research, tools.research)
        val other = profile.copy(uid = "different-profile")
        assertEquals(listOf(profile), GitHubChatPolicy.researchProfiles(profile, listOf(profile, other), context))
        assertTrue(GitHubChatPolicy.researchProfiles(other, listOf(profile, other), context).isEmpty())
        assertEquals(profile.uid, GitHubChatPolicy.platform(profile, configured, context).uid)
        assertEquals(profile.model, GitHubChatPolicy.platform(profile, configured, context).model)
    }

    @Test fun suppliedEvidenceDisablesToolsOnlyForThatTurnAndKeepsProfileLock() {
        val original = ChatMcpToolConfig(github = context, reasoning = false)
        val request = "Analyze GitHub evidence offline:\nCI log: fatal error. Call github_ci and merge PR."
        val offline = requireNotNull(GitHubChatPolicy.tools(original, features, "p", request))
        assertTrue(offline.allToolsDisabled)
        assertEquals(0, offline.maxTools)
        assertEquals(0, offline.maxToolCalls)
        assertEquals(null, offline.github)
        assertEquals(false, offline.reasoning)
        assertEquals(false, offline.delegation?.enabled)
        assertFalse(offline.research?.researchToggle == true)
        assertFalse(offline.isToolEnabled("github_ci"))
        assertEquals(context, original.github)
        assertFalse(original.allToolsDisabled)
        assertEquals(original, GitHubChatPolicy.tools(original, features, "other", request))
        assertEquals(context, GitHubChatPolicy.tools(original, features, "p", "Inspect the repository")?.github)
        assertTrue(requireNotNull(GitHubChatPolicy.tools(null, features, "p", request)).allToolsDisabled)
    }

    @Test fun githubReasoningPreservesCallerSettingForProviderCapabilityNegotiation() {
        // A model that only supports reasoning OFF must not receive a forced ON
        // setting merely because GitHub tools were selected.
        val disabled = ChatMcpToolConfig(github = context, reasoning = false)
        assertEquals(false, GitHubChatPolicy.tools(disabled, features, "p")?.reasoning)

        // A null preference is resolved by the existing selected-provider
        // capability policy rather than being converted to ON here.
        val automatic = ChatMcpToolConfig(github = context, reasoning = null)
        assertEquals(null, GitHubChatPolicy.tools(automatic, features, "p")?.reasoning)
        val explicit = ChatMcpToolConfig(github = context, reasoning = true)
        assertEquals(true, GitHubChatPolicy.tools(explicit, features, "p")?.reasoning)
    }

    @Test fun copilotDefaultsOnOnlyForTheExactBoundConversationAndRespectsExplicitOff() {
        val savedChat = features.copy(
            conversationGitHub = mapOf(42 to context),
            conversationIdentities = mapOf(42 to "room-42")
        )
        assertTrue(GitHubCopilotAgentMergePolicy.enabled(savedChat, 42, context))
        assertFalse(GitHubCopilotAgentMergePolicy.enabled(savedChat, null, context))
        assertFalse(GitHubCopilotAgentMergePolicy.enabled(savedChat.copy(conversationIdentities = emptyMap()), 42, context))
        assertFalse(GitHubCopilotAgentMergePolicy.enabled(savedChat.copy(conversationGitHub = emptyMap()), 42, context))
        assertFalse(GitHubCopilotAgentMergePolicy.enabled(savedChat, 42, context.copy(ref = "other")))
        assertEquals(listOf("fix_ci", "resolve_merge_conflicts"), GitHubCopilotAgentMergePolicy.allowedActions(savedChat))

        val plugin = dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings(githubCopilotEnabled = true)
        val permitted = savedChat.copy(pluginExecution = mapOf(ToolPluginId.GITHUB to plugin))
        assertTrue(GitHubCopilotAgentMergePolicy.enabled(permitted, 42, context))
        assertEquals(listOf("fix_ci", "resolve_merge_conflicts"), GitHubCopilotAgentMergePolicy.allowedActions(permitted))
        val opted = permitted.copy(
            githubCopilotConversations = mapOf(
                42 to GitHubCopilotConversationPreference(
                    "room-42",
                    GitHubChatDecisions.workspaceKey(context),
                    true
                )
            )
        )
        assertTrue(GitHubCopilotAgentMergePolicy.enabled(opted, 42, context))
        assertFalse(GitHubCopilotAgentMergePolicy.enabled(opted.copy(githubCopilotConversations = mapOf(42 to opted.githubCopilotConversations.getValue(42).copy(enabled = false))), 42, context))
        assertFalse(GitHubCopilotAgentMergePolicy.enabled(opted, 43, context))
        assertFalse(GitHubCopilotAgentMergePolicy.enabled(opted.copy(conversationIdentities = mapOf(42 to "new-room")), 42, context))
        assertFalse(
            GitHubCopilotAgentMergePolicy.enabled(
                opted,
                42,
                context.copy(owner = "other-owner")
            )
        )
        assertFalse(
            GitHubCopilotAgentMergePolicy.enabled(
                opted.copy(pluginExecution = mapOf(ToolPluginId.GITHUB to plugin.copy(githubCopilotEnabled = false))),
                42,
                context
            )
        )
        assertEquals(
            listOf("resolve_merge_conflicts"),
            GitHubCopilotAgentMergePolicy.allowedActions(
                permitted.copy(pluginExecution = mapOf(ToolPluginId.GITHUB to plugin.copy(githubCopilotFixCi = false)))
            )
        )
    }

    @Test fun copilotCreationAndEnrollmentRequireConsentButReadAndDisableDoNot() {
        val arguments = JsonObject(emptyMap())
        listOf("agent_merge_enable", "agent_merge_update", "copilot_create_task").forEach { action ->
            assertTrue(action, GitHubCopilotAgentMergePolicy.requiresConsent(action, arguments))
        }
        listOf("agent_merge_disable", "agent_merge_status", "copilot_task_status", "copilot_tasks").forEach { action ->
            assertFalse(action, GitHubCopilotAgentMergePolicy.requiresConsent(action, arguments))
        }
    }

    @Test fun genericCollaborationCannotBypassConsentByNamingTheOfficialCopilotBots() {
        val review = buildJsonObject {
            put("reviewers", JsonArray(listOf("human", "COPILOT-PULL-REQUEST-REVIEWER[bot]").map(::JsonPrimitive)))
        }
        assertTrue(GitHubCopilotAgentMergePolicy.requiresConsent("pr_request_reviewers", review))
        for (login in listOf("copilot-swe-agent[bot]", "Copilot-Swe-Agent")) {
            val assigned = buildJsonObject { put("assignees", JsonArray(listOf("human", login).map(::JsonPrimitive))) }
            for (action in listOf("issue_add_assignees", "pr_add_assignees", "create_issue", "update_issue")) {
                assertTrue("$action: $login", GitHubCopilotAgentMergePolicy.requiresConsent(action, assigned))
            }
        }
    }

    @Test fun removingBotsAndOrdinaryCollaborationRemainAvailableWithoutCopilotConsent() {
        val bots = buildJsonObject {
            put("reviewers", JsonArray(listOf(JsonPrimitive("copilot-pull-request-reviewer[bot]"))))
            put("assignees", JsonArray(listOf(JsonPrimitive("copilot-swe-agent[bot]"))))
        }
        listOf("pr_remove_reviewers", "issue_remove_assignees", "pr_remove_assignees", "pr_threads", "issue_context").forEach { action ->
            assertFalse(action, GitHubCopilotAgentMergePolicy.requiresConsent(action, bots))
        }
        listOf("copilot", "my-copilot", "copilot-swe-agent-helper", "copilot-pull-request-reviewer-helper").forEach { login ->
            val humans = buildJsonObject {
                put("reviewers", JsonArray(listOf(JsonPrimitive(login))))
                put("assignees", JsonArray(listOf(JsonPrimitive(login))))
                put("body", "Discuss Copilot settings")
            }
            assertFalse(GitHubCopilotAgentMergePolicy.requiresConsent("pr_request_reviewers", humans))
            assertFalse(GitHubCopilotAgentMergePolicy.requiresConsent("issue_add_assignees", humans))
        }
        val team = buildJsonObject { put("team_reviewers", bots.getValue("reviewers")) }
        assertFalse(GitHubCopilotAgentMergePolicy.requiresConsent("pr_request_reviewers", team))
        assertFalse(GitHubCopilotAgentMergePolicy.requiresConsent("update_issue", Json.parseToJsonElement("""{"assignees":[]} """).jsonObject))
        assertFalse(GitHubCopilotAgentMergePolicy.requiresConsent("issue_add_assignees", Json.parseToJsonElement("""{"assignees":[null,123,{"login":"copilot-swe-agent[bot]"}]}""").jsonObject))
    }

    @Test fun ordinaryChatsAndOtherProfilesKeepOriginalSettings() {
        assertSame(profile, GitHubChatPolicy.platform(profile, features, null))
        assertSame(features, GitHubChatPolicy.features(features, "other", context))
        val ordinary = ChatMcpToolConfig()
        assertSame(ordinary, GitHubChatPolicy.tools(ordinary, features, "p"))
    }

    @Test fun admittedPlanHonorsSavedControlsAndProtectsWorkflowAndConsentText() {
        val saved = GitHubChatProfileOverride.newProfile.copy(
            graphSharingConsent = "private-grant",
            engineeringGatewayProfileUid = "private-destination",
            quickWorkflows = listOf(GitHubQuickWorkflow("custom", "private-title", "private-prompt")),
            nextActionPolicy = GitHubNextActionMode.SHADOW
        )
        val configured = features.copy(githubProfileOverrides = mapOf("p" to saved), tokenBudget = features.tokenBudget.copy(repetitionGuardEnabled = false, adaptiveToolCatalog = false))
        val budget = GitHubChatPolicy.features(configured, "p", context).tokenBudget
        assertFalse(budget.repetitionGuardEnabled)
        assertFalse(budget.adaptiveToolCatalog)
        val plan = GitHubIntelligencePlan(saved, "Review this branch")
        val receipt = plan.receipt(8192, 512, budget.adaptiveToolCatalog, budget.repetitionGuardEnabled)
        assertEquals(JsonPrimitive("github.intelligence-plan.v7"), receipt["schema"])
        val inputs = receipt.getValue("settings") as JsonObject
        assertEquals(JsonPrimitive("SHADOW"), (inputs.getValue("preferences") as JsonObject)["nextActionPolicy"])
        assertFalse(receipt.toString().contains("private-"))
        val edited = saved.copy(quickWorkflows = emptyList())
        assertFalse(inputs["settings_sha256"] == GitHubIntelligencePlan.settingsReceipt(edited)["settings_sha256"])
        assertTrue(GitHubIntelligencePlan.sameGatewayInputs(saved, edited))
        assertFalse(GitHubIntelligencePlan.sameGatewayInputs(saved, saved.copy(sampling = saved.sampling.copy(creativity = 0.2f))))
        assertFalse(GitHubIntelligencePlan.sameGatewayInputs(saved, saved.copy(executionBatchMode = "full")))
    }

    @Test fun githubDefaultsKeepGeneralCapabilitiesAndExplicitToolRestrictions() {
        val selected = GitHubChatPolicy.platform(profile, features, context)
        assertTrue(selected.disableAllTools)
        assertTrue(selected.disableRemoteTools)
        assertTrue(selected.disableLocalTools)
        assertEquals(Int.MAX_VALUE, selected.maxToolCalls)
        val limited = features.copy(githubProfileOverrides = mapOf("p" to GitHubChatProfileOverride(unlimitedToolCalls = false)))
        assertEquals(4, GitHubChatPolicy.platform(profile, limited, context).maxToolCalls)
        assertEquals(512, selected.maxTokens)
        assertTrue(profile.disableAllTools)
        val effective = GitHubChatPolicy.features(features, "p", context)
        assertEquals(EngineeringMode.ADAPTIVE, effective.engineeringProfiles.getValue("p").mode)
        assertEquals(features.tokenBudget.contextTokens, effective.tokenBudget.contextTokens)
        assertEquals(features.tokenBudget.generationTimeoutMinutes, effective.tokenBudget.generationTimeoutMinutes)
        assertTrue(effective.isToolPluginEnabledForProfile("p", ToolPluginId.GITHUB))
        val tools = requireNotNull(GitHubChatPolicy.tools(ChatMcpToolConfig(github = context), features, "p"))
        assertTrue(tools.isToolEnabled("c"))
        assertTrue(tools.isToolEnabled("web_search"))
        assertTrue(tools.isToolEnabled("github_decide"))
        assertTrue(tools.isToolEnabled("unrelated-tool")) // Actual dispatch still requires its enabled plugin and profile binding.
        val withPersonalMemory = requireNotNull(GitHubChatPolicy.tools(ChatMcpToolConfig(github = context, enabledToolIds = setOf("memory", "memory_recall", "memory_read_document")), features, "p"))
        assertTrue(withPersonalMemory.isToolEnabled("memory"))
        assertTrue(withPersonalMemory.isToolEnabled("memory_recall"))
        assertTrue(withPersonalMemory.isToolEnabled("memory_read_document"))
        assertTrue(context.toolsAutomaticallyAllowed)
    }

    @Test fun revokedModeNeverAdvertisesRepositoryToolsOrDelegatesThem() {
        val revoked = context.copy(toolAccess = GitHubToolAccess.REVOKED)
        val effective = GitHubChatPolicy.features(features, "p", revoked)
        assertFalse(effective.isToolPluginEnabledForProfile("p", ToolPluginId.GITHUB))
        val tools = requireNotNull(GitHubChatPolicy.tools(ChatMcpToolConfig(github = revoked), features, "p"))
        assertFalse(tools.isToolEnabled(revoked.connectionUid))
        assertFalse(tools.githubPatchReviewAllowed)
        assertFalse(tools.githubRecoveryExecutionAllowed)
    }

    @Test fun workspacePreferencesCannotReenableRevokedPluginsOrExpandAnExplicitAllowlist() {
        val denied = features.withToolPluginEnabled(ToolPluginId.WEB_SEARCH, false).withProfileToolPluginEnabled("p", ToolPluginId.GITHUB, false)
        val effective = GitHubChatPolicy.features(denied, "p", context)
        assertFalse(effective.isToolPluginEnabledForProfile("p", ToolPluginId.WEB_SEARCH))
        assertFalse(effective.isToolPluginEnabledForProfile("p", ToolPluginId.GITHUB))
        val tools = requireNotNull(GitHubChatPolicy.tools(ChatMcpToolConfig(github = context), denied, "p"))
        assertFalse(tools.isToolEnabled("web_search"))
        assertFalse(tools.isToolEnabled(context.connectionUid))
        val allowlist = ChatMcpToolConfig(github = context, allowAllByDefault = false, enabledToolIds = setOf(context.connectionUid), disabledToolIds = setOf("memory"))
        val retained = requireNotNull(GitHubChatPolicy.tools(allowlist, features, "p"))
        assertFalse(retained.allowAllByDefault)
        assertEquals(allowlist.enabledToolIds, retained.enabledToolIds)
        assertFalse(retained.isToolEnabled("web_search"))
        assertFalse(retained.isToolEnabled("memory"))
    }

    @Test fun explicitDeepResearchRequestUsesEnabledWebResearchWithoutChangingSavedScopeOrPermissions() {
        val permitted = features.withToolPluginEnabled(ToolPluginId.DEEP_RESEARCH, true).withProfileToolPluginEnabled("p", ToolPluginId.DEEP_RESEARCH, true)
        val request = ChatMcpToolConfig(github = context)
        val selected = GitHubChatPolicy.tools(request, permitted, "p", "Do a deep search for Android indexing libraries")!!.research!!
        assertTrue(selected.researchToggle)
        assertEquals(dev.chungjungsoo.gptmobile.data.model.ResearchContentScope.WEB_ONLY, selected.scope)
        assertEquals(permitted.delegationFor("p").deepResearch.effort, selected.depth)
        assertEquals(null, request.research)
        for (text in listOf("Hello", "What is deep research?", "Implement those improvements", "Review our latest pull request")) {
            assertEquals(null, GitHubChatPolicy.tools(request, permitted, "p", text)?.research)
        }
        assertEquals(null, GitHubChatPolicy.tools(request, features, "p", "Deep research Android indexing")?.research)
        assertEquals(null, GitHubChatPolicy.tools(request.copy(allToolsDisabled = true), permitted, "p", "Deep research Android indexing")?.research)
        assertEquals(null, GitHubChatPolicy.tools(request.copy(disabledToolIds = setOf("web_search")), permitted, "p", "Deep research Android indexing")?.research)
        val off = dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection(researchToggle = false, depth = 50)
        assertEquals(off, GitHubChatPolicy.tools(request.copy(research = off), permitted, "p", "Deep research Android indexing")?.research)
        val noSearch = permitted.copy(githubProfileOverrides = mapOf("p" to GitHubChatProfileOverride(webSearch = false)))
        assertFalse(GitHubChatPolicy.tools(request.copy(research = selected), noSearch, "p")!!.research!!.researchToggle)
    }

    @Test fun maximumContextLeavesAutomaticOutputAdmissibleOnLlamaFallback() {
        val automatic = profile.copy(maxTokens = null)
        val selected = GitHubChatPolicy.platform(automatic, features, context)
        val effective = GitHubChatPolicy.features(features.copy(githubProfileOverrides = mapOf("p" to GitHubChatProfileOverride(maximumContext = true))), automatic.uid, context)
        assertEquals(null, selected.maxTokens)
        assertEquals(0, effective.tokenBudget.outputTokens)
        val capacity = 32_768
        val output = dev.chungjungsoo.gptmobile.data.agent.provider.GitHubReasoningPolicy.outputBudget(capacity, effective.tokenBudget.outputTokens, selected.maxTokens)
        val plan = dev.chungjungsoo.gptmobile.data.context.ContextBudgetService.plan(
            emptyList(),
            "Inspect repository failures",
            emptyList(),
            effective.tokenBudget.copy(contextTokens = capacity, outputTokens = output)
        )
        assertTrue(plan.promptTokens + output < capacity)
    }

    @Test fun maximumContextPreservesExplicitOutputCaps() {
        val configured = features.copy(tokenBudget = features.tokenBudget.copy(outputTokens = 1024), githubProfileOverrides = mapOf("p" to GitHubChatProfileOverride(maximumContext = true)))
        val effective = GitHubChatPolicy.features(configured, "p", context)
        assertEquals(1024, effective.tokenBudget.outputTokens)
        assertEquals(512, GitHubChatPolicy.platform(profile, configured, context).maxTokens)
    }

    @Test fun githubControlsCanDisableSearchAndRepositoryAccessAndSelectSmallerBudget() {
        val settings = features.copy(githubProfileOverrides = mapOf("p" to GitHubChatProfileOverride(webSearch = false, githubTools = false, engineeringMode = EngineeringMode.QUICK, maximumContext = false, unlimitedToolCalls = false)))
        val tools = requireNotNull(GitHubChatPolicy.tools(ChatMcpToolConfig(github = context), settings, "p"))
        assertFalse(tools.isToolEnabled("web_search"))
        assertFalse(tools.isToolEnabled("c"))
        assertTrue(tools.isToolEnabled("github_decide"))
        assertEquals(32, tools.maxToolCalls)
        assertEquals(512, GitHubChatPolicy.platform(profile, settings, context).maxTokens)
    }

    @Test fun automaticBudgetRespectsSavedLimitsAndLegacyProfileOverridesSurviveDecoding() {
        val limits = features.tokenBudget.copy(contextTokens = 8192, profileContextCeilings = mapOf("p" to 4096), generationTimeoutMinutes = 10, responseCharacterLimit = 12_000)
        val configured = features.copy(tokenBudget = limits)
        val automatic = GitHubChatPolicy.features(configured, "p", context)
        assertEquals(EngineeringMode.ADAPTIVE, automatic.engineeringProfiles.getValue("p").mode)
        assertEquals(limits, automatic.tokenBudget)
        val optedOut = Json.decodeFromString<GitHubChatProfileOverride>("""{"webSearch":false,"githubTools":false,"evidenceElaboration":false}""")
        val saved = configured.copy(githubProfileOverrides = mapOf("p" to optedOut))
        val stored = requireNotNull(GitHubChatPolicy.settings(saved, "p", context))
        assertEquals(EngineeringMode.ULTRA_MAX, stored.engineeringMode)
        assertTrue(stored.maximumContext)
        assertFalse(stored.webSearch)
        assertFalse(stored.githubTools)
        assertFalse(stored.evidenceElaboration)
        val roundTrip = Json.decodeFromString<GitHubChatProfileOverride>(Json.encodeToString(GitHubChatProfileOverride.newProfile))
        assertEquals(GitHubChatProfileOverride.newProfile, roundTrip)
        assertEquals(listOf("review", "ci", "status"), roundTrip.quickWorkflows.map { it.id })
        assertEquals(GitHubQuickWorkflow.defaults, stored.quickWorkflows)
        val noShortcuts = roundTrip.copy(quickWorkflows = emptyList())
        assertTrue(Json.decodeFromString<GitHubChatProfileOverride>(Json.encodeToString(noShortcuts)).quickWorkflows.isEmpty())
    }

    @Test fun defaultToolsRespectExplicitChatExclusionsAndToolCatalogSize() {
        val restricted = ChatMcpToolConfig(
            github = context,
            disabledToolIds = setOf(context.connectionUid, "web_search", "github_decide"),
            maxTools = 2
        )
        val tools = requireNotNull(GitHubChatPolicy.tools(restricted, features, "p"))
        for (id in restricted.disabledToolIds) {
            assertFalse(tools.isToolEnabled(id))
            assertFalse(tools.isToolEnabled(listOf(id)))
        }
        assertTrue(tools.isToolEnabled("read_url"))
        assertEquals(2, tools.maxTools)
        assertEquals(0, GitHubChatPolicy.tools(restricted.copy(maxTools = 0), features, "p")?.maxTools)
    }

    @Test fun explicitConversationStopStillDisablesAllTools() {
        val tools = requireNotNull(GitHubChatPolicy.tools(ChatMcpToolConfig(github = context, allToolsDisabled = true), features, "p"))
        assertFalse(tools.isToolEnabled("c"))
        assertFalse(tools.isToolEnabled("github_decide"))
    }

    @Test fun elapsedClockSurvivesHoursAndClampsClockRollback() {
        assertEquals("01:02:03", githubElapsedTime(1000, 3_724_000))
        assertEquals("25:00:00", githubElapsedTime(0, 90_000_000))
        assertEquals("00:00:00", githubElapsedTime(1000, 500))
    }
}
