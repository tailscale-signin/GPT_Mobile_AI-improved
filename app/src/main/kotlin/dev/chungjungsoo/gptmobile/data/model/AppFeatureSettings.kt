package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.Serializable

@Serializable
data class AppFeatureSettings(
    val freeCatalogVersion: Int = 0,
    val readiness: dev.chungjungsoo.gptmobile.data.readiness.ReadinessSettings = dev.chungjungsoo.gptmobile.data.readiness.ReadinessSettings(),
    val newChatScores: Boolean = true,
    val newChatPrices: Boolean = true,
    val newChatPriceRefresh: Boolean = true,
    val newChatCommunity: Boolean = false,
    val newChatBackgroundPrices: Boolean = false,
    val manualPrices: List<dev.chungjungsoo.gptmobile.data.pricing.ManualPrice> = emptyList(),
    val compactChatList: Boolean = false,
    val showSettingsOverview: Boolean = false,
    val gatewayPluginEnabled: Boolean = true,
    val localModelsEnabled: Boolean = false,
    val legacyLocalPickerPending: Boolean = false,
    val settingsHome: SettingsHomeConfiguration = SettingsHomeConfiguration(),
    /** Legacy serialized preference; all new Combined runs preserve full contribution coverage. */
    val combinedComprehensive: Boolean = true,
    val voiceProfileUid: String? = null,
    val lastChatProfileUids: List<String> = emptyList(),
    val lastChatMode: String = "STANDARD",
    /** Research purpose persists independently of the current research toggle. */
    val researchChatIds: Set<Int> = emptySet(),
    /** Root chat id to ordered, independently persisted child chat ids. */
    val multiChatWorkspaces: Map<Int, List<Int>> = emptyMap(),
    val smoothStreaming: Boolean = true,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val ultraIntelligenceEnabled: Boolean = false,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val readingComfort: ReadingComfortSettings = ReadingComfortSettings(),
    val centerUnread: Boolean = true,
    val responseAnimation: Boolean = true,
    val edgeFades: Boolean = true,
    val messageTimestamps: Boolean = true,
    val queuedFollowUps: Boolean = true,
    val parallelSearch: Boolean = true,
    val deduplicateSearch: Boolean = true,
    val reuseSearchRequests: Boolean = true,
    val deduplicateSearchContent: Boolean = false,
    val githubConditionalReads: Boolean = true,
    val githubBlobCache: Boolean = true,
    val backgroundGeneration: Boolean = true,
    val responseNotifications: Boolean = true,
    val automaticConversationTitles: Boolean = true,
    val archiveOlderAssistantReplies: Boolean = true,
    val smartSuggestions: Boolean = true,
    val showReasoning: Boolean = true,
    val remoteMcpConnections: Boolean = true,
    val sharedReadOnlyToolCalls: Boolean = true,
    val deviceLocationTool: Boolean = true,
    val providerModelDiscovery: Boolean = true,
    val diagnosticsCollection: Boolean = false,
    val diagnosticNetworkHeaders: Boolean = false,
    val profileAttributionColors: Map<String, ProfileColorIdentity> = emptyMap(),
    val debugShowToolCalls: Boolean = true,
    val debugShowTotalTokens: Boolean = true,
    val debugShowTokenSpeed: Boolean = true,
    val debugShowTimeToFirstToken: Boolean = true,
    val debugShowRuntime: Boolean = true,
    val debugShowHardware: Boolean = true,
    val debugShowNetwork: Boolean = false,
    val debugShowDelegationTrace: Boolean = true,
    val debugShowReviewerTrace: Boolean = true,
    val debugShowMemoryRecall: Boolean = true,
    val debugShowTokenComparison: Boolean = true,
    val debugShowCombinedTextMatches: Boolean = false,
    val openRouterBatchProcessing: Boolean = false,
    val qnnAutomaticFallback: Boolean = true,
    val localCpuThreads: Int = 0,
    val ggufBatchTokens: Int = 256,
    val ggufMicroBatchTokens: Int = 128,
    val ggufPromptThreads: Int = 0,
    val localModelCache: Boolean = true,
    val localSpeculativeDecoding: SpeculativeDecodingMode = SpeculativeDecodingMode.AUTO,
    val localNativeMetrics: Boolean = false,
    @kotlinx.serialization.Transient
    val executionPolicy: dev.chungjungsoo.gptmobile.data.orchestration.ExecutionPolicy = dev.chungjungsoo.gptmobile.data.orchestration.ExecutionPolicy(),
    val assistConfigVersion: Int = 1,
    val localAssist: Boolean = false,
    val localAssistPolicy: dev.chungjungsoo.gptmobile.data.assist.LocalAssistPolicy = dev.chungjungsoo.gptmobile.data.assist.LocalAssistPolicy(),
    val localIdleMinutes: Int = 10,
    val localExecutionPolicy: dev.chungjungsoo.gptmobile.data.localruntime.LocalExecutionPolicy = dev.chungjungsoo.gptmobile.data.localruntime.LocalExecutionPolicy.PROFILE,
    val localExecutionPolicyVersion: Int = 1,
    val localMemoryReserveMb: Int = 768,
    val localContextPreferences: Map<String, dev.chungjungsoo.gptmobile.data.localruntime.LocalContextPreference> = emptyMap(),
    /** Plugin configuration and grants are separate. Saving settings never enables an optional plugin. */
    val pluginExecution: Map<String, PluginExecutionSettings> = emptyMap(),
    val toolPluginStates: Map<String, Boolean> = emptyMap(),
    val researchFeature: dev.chungjungsoo.gptmobile.data.research.feature.ResearchFeatureSettings = dev.chungjungsoo.gptmobile.data.research.feature.ResearchFeatureSettings(),
    val delegation: ModelDelegationSettings = ModelDelegationSettings(),
    val profileBehavior: Map<String, ProfileBehaviorSettings> = emptyMap(),
    val conversationResearch: Map<Int, MultiSearchResearchSelection> = emptyMap(),
    val conversationGitHub: Map<Int, dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext> = emptyMap(),
    /** Explicit preferences are identity and workspace bound; missing preferences use the current default. */
    val githubCopilotConversations: Map<Int, dev.chungjungsoo.gptmobile.data.github.GitHubCopilotConversationPreference> = emptyMap(),
    val githubCopilotDefaultsVersion: Int = 0,
    val conversationGateway: Map<Int, dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedSelection> = emptyMap(),
    /** New, supported work may use a verified owner. Missing on upgrade means enabled. */
    val gatewayAutomatic: Boolean = true,
    /** Endpoint-bound digests of owner identities verified by this phone. Never restored from a backup. */
    val gatewayVerifiedConnections: Map<String, String> = emptyMap(),
    /** Opt-in exclusive execution, scoped to the saved Gateway connection. */
    val gatewayExclusiveConnections: Set<String> = emptySet(),
    /** Profile to original endpoint digest. An edited endpoint cannot silently turn this protection off. */
    val localOnlyGatewayProfiles: Map<String, String> = emptyMap(),
    /** A saved exclusive conversation retains its original connection after settings change. */
    val gatewayExclusiveChats: Map<Int, String> = emptyMap(),
    val githubMainProfiles: Map<String, String> = emptyMap(),
    val githubDefaultProfileUid: String? = null,
    val githubProfileOverrides: Map<String, dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride> = emptyMap(),
    val githubEngineeringSettings: dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringSettings = dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringSettings(),
    val gatewayEngineeringJobs: List<dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringBinding> = emptyList(),
    val githubPrepareIndex: Set<String> = emptySet(),
    val githubDecisionPreferences: Map<Int, dev.chungjungsoo.gptmobile.data.github.GitHubDecisionPreference> = emptyMap(),
    val conversationReasoning: Map<Int, Boolean> = emptyMap(),
    val profileProgressDeadlines: Map<String, dev.chungjungsoo.gptmobile.data.agent.ProgressDeadlineSettings> = emptyMap(),
    val engineeringProfiles: Map<String, dev.chungjungsoo.gptmobile.data.context.EngineeringProfileSettings> = emptyMap(),
    val llamaReasoningModes: Map<String, dev.chungjungsoo.gptmobile.data.context.ReasoningMode> = emptyMap(),
    val llamaReasoningMigrationVersion: Int = 0,
    /** Explicit reasoning permission; absent entries preserve their legacy saved value. */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val profileReasoningPreferences: Map<String, dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference> = emptyMap(),
    val conversationDelegation: Map<Int, ConversationDelegationSettings> = emptyMap(),
    val conversationCombined: Map<Int, ConversationCombinedSettings> = emptyMap(),
    val conversationIdentities: Map<Int, String> = emptyMap(),
    val deferredConversationCombined: Map<String, ConversationCombinedSettings> = emptyMap(),
    /** Settings imported before their conversation; future effort names remain dormant. */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val deferredConversationIntelligenceEffort: Map<String, String> = emptyMap(),
    /** Answer detail imported before its conversation; unknown names remain dormant. */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val deferredConversationAnswerDetail: Map<String, String> = emptyMap(),
    val combinedSettingsJournal: Map<Int, CombinedSettingsSaveOperation> = emptyMap(),
    val combinedSettingsDeletions: Map<Int, String> = emptyMap(),
    val spendBudget: dev.chungjungsoo.gptmobile.data.accounting.SpendBudgetSettings = dev.chungjungsoo.gptmobile.data.accounting.SpendBudgetSettings(),
    val tokenBudget: dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings = dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings(),
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val conversationIntelligenceEffort: Map<Int, dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort> = emptyMap(),
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val conversationAnswerDetail: Map<Int, dev.chungjungsoo.gptmobile.data.agent.ResponseDetail> = emptyMap(),
    val questionFrequency: QuestionFrequency = QuestionFrequency.MORE
) {
    fun withFeature(feature: AppFeature, enabled: Boolean): AppFeatureSettings = when (feature) {
        AppFeature.NEW_CHAT_SCORES -> copy(newChatScores = enabled)
        AppFeature.NEW_CHAT_PRICES -> copy(newChatPrices = enabled)
        AppFeature.NEW_CHAT_PRICE_REFRESH -> copy(newChatPriceRefresh = enabled)
        AppFeature.NEW_CHAT_COMMUNITY -> copy(newChatCommunity = enabled)
        AppFeature.NEW_CHAT_BACKGROUND_PRICES -> copy(newChatBackgroundPrices = enabled)
        AppFeature.COMPACT_CHAT_LIST -> copy(compactChatList = enabled)
        AppFeature.SMOOTH_STREAMING -> copy(smoothStreaming = enabled)
        AppFeature.CENTER_UNREAD -> copy(centerUnread = enabled)
        AppFeature.RESPONSE_ANIMATION -> copy(responseAnimation = enabled)
        AppFeature.EDGE_FADES -> copy(edgeFades = enabled)
        AppFeature.MESSAGE_TIMESTAMPS -> copy(messageTimestamps = enabled)
        AppFeature.QUEUED_FOLLOW_UPS -> copy(queuedFollowUps = enabled)
        AppFeature.PARALLEL_SEARCH -> copy(parallelSearch = true)
        AppFeature.DEDUPLICATE_SEARCH -> copy(deduplicateSearch = enabled)
        AppFeature.REUSE_SEARCH -> copy(reuseSearchRequests = enabled)
        AppFeature.DEDUPLICATE_SEARCH_CONTENT -> copy(deduplicateSearchContent = enabled)
        AppFeature.GITHUB_CONDITIONAL_READS -> copy(githubConditionalReads = enabled)
        AppFeature.GITHUB_BLOB_CACHE -> copy(githubBlobCache = enabled)
        AppFeature.LOCAL_MODEL_CACHE -> copy(localModelCache = enabled)
        AppFeature.LOCAL_NATIVE_METRICS -> copy(localNativeMetrics = enabled)
        AppFeature.LOCAL_ASSIST -> copy(localAssist = enabled)
        AppFeature.BACKGROUND_GENERATION -> copy(backgroundGeneration = enabled)
        AppFeature.RESPONSE_NOTIFICATIONS -> copy(responseNotifications = enabled)
        AppFeature.AUTOMATIC_TITLES -> copy(automaticConversationTitles = enabled)
        AppFeature.ARCHIVE_OLDER_REPLIES -> copy(archiveOlderAssistantReplies = enabled)
        AppFeature.SHOW_REASONING -> copy(showReasoning = enabled)
        AppFeature.SMART_SUGGESTIONS -> copy(smartSuggestions = enabled)
        AppFeature.REMOTE_MCP -> copy(remoteMcpConnections = enabled)
        AppFeature.SHARED_TOOL_CALLS -> copy(sharedReadOnlyToolCalls = enabled)
        AppFeature.DEVICE_LOCATION -> copy(deviceLocationTool = enabled)
        AppFeature.MODEL_DISCOVERY -> copy(providerModelDiscovery = enabled)
        AppFeature.DIAGNOSTICS -> copy(diagnosticsCollection = enabled)
        AppFeature.OPENROUTER_BATCH -> copy(openRouterBatchProcessing = enabled)
        AppFeature.QNN_AUTO_FALLBACK -> copy(qnnAutomaticFallback = enabled)
    }

    /** Group switches only restrict access. Resuming a group cannot grant an individual provider. */
    fun isToolPluginEnabled(pluginId: String): Boolean {
        // Older installations can have explicit provider choices without a group flag.
        // An absent or stale group flag alone must never make Amazon appear enabled.
        if (pluginId == ToolPluginId.AMAZON_ACCESS) {
            return isToolPluginEnabled(ToolPluginId.AMAZON_FREE) || isToolPluginEnabled(ToolPluginId.AMAZON_SEARCH)
        }
        if (toolPluginStates[ToolPluginId.WEB_ACCESS] == false && ToolServiceCatalog.isWebSource(pluginId)) return false
        if (ToolServiceCatalog.isAmazonSource(pluginId)) {
            if (toolPluginStates[ToolPluginId.AMAZON_ACCESS] == false) return false
            if (pluginId != ToolPluginId.AMAZON_FREE && !savedToolPluginState(ToolPluginId.AMAZON_SEARCH)) return false
        }
        return savedToolPluginState(pluginId)
    }

    /** Voice mode stays opt-in. Its entry disappears only after the person has turned it off, not before the first use. */
    val voiceChatTurnedOff: Boolean get() = toolPluginStates[ToolPluginId.VOICE_CHAT] == false

    fun savedToolPluginState(pluginId: String): Boolean = toolPluginStates[pluginId] ?: when (pluginId) {
        ToolPluginId.AMAZON_ACCESS -> isToolPluginEnabled(pluginId)
        else -> pluginId !in ToolPluginId.optInServices
    }

    /** Explicit first activation selects free reads. A pause preserves any existing provider choices. */
    fun withAmazonEnabled(enabled: Boolean): AppFeatureSettings {
        val active = withToolPluginEnabled(ToolPluginId.AMAZON_ACCESS, enabled)
        return if (enabled && !savedToolPluginState(ToolPluginId.AMAZON_SEARCH) && !savedToolPluginState(ToolPluginId.AMAZON_FREE)) {
            active.withToolPluginEnabled(ToolPluginId.AMAZON_FREE, true)
        } else {
            active
        }
    }

    fun withAmazonMethod(automatic: Boolean): AppFeatureSettings =
        withToolPluginEnabled(ToolPluginId.AMAZON_FREE, true).withToolPluginEnabled(ToolPluginId.AMAZON_SEARCH, automatic)

    fun isToolPluginSelected(profileUid: String, pluginId: String): Boolean {
        if (pluginId == ToolPluginId.AMAZON_ACCESS) {
            return isToolPluginSelected(profileUid, ToolPluginId.AMAZON_FREE) || isToolPluginSelected(profileUid, ToolPluginId.AMAZON_SEARCH)
        }
        val choices = profileBehavior[profileUid]?.toolPluginStates
        if (ToolServiceCatalog.isAmazonSource(pluginId)) {
            if (choices?.get(ToolPluginId.AMAZON_ACCESS) == false) return false
            if (pluginId != ToolPluginId.AMAZON_FREE && choices?.get(ToolPluginId.AMAZON_SEARCH) != true) return false
        }
        return choices?.get(pluginId) ?: (pluginId !in ToolPluginId.optInServices)
    }

    /** A profile can restrict an active service, but cannot bypass a global disable. */
    fun isToolPluginEnabledForProfile(profileUid: String, pluginId: String): Boolean =
        if (pluginId == ToolPluginId.AMAZON_ACCESS) {
            // A public-only profile cannot use a connected-only service, or vice versa.
            isToolPluginEnabledForProfile(profileUid, ToolPluginId.AMAZON_FREE) || isToolPluginEnabledForProfile(profileUid, ToolPluginId.AMAZON_SEARCH)
        } else {
            isToolPluginEnabled(pluginId) && isToolPluginSelected(profileUid, pluginId)
        }

    fun withProfileToolPluginEnabled(profileUid: String, pluginId: String, enabled: Boolean): AppFeatureSettings {
        val previous = profileBehavior[profileUid] ?: ProfileBehaviorSettings()
        if (pluginId == ToolPluginId.AMAZON_ACCESS && enabled) {
            // Resume saved grants. A connected-only legacy setup uses the separately labelled
            // SerpApi opt-in. Fresh profiles with public access never opt in to paid requests here.
            val resumed = previous.toolPluginStates + (ToolPluginId.AMAZON_ACCESS to true)
            val choices = when {
                resumed[ToolPluginId.AMAZON_SEARCH] == true -> resumed
                isToolPluginEnabled(ToolPluginId.AMAZON_FREE) -> resumed + (ToolPluginId.AMAZON_FREE to true)
                isToolPluginEnabled(ToolPluginId.AMAZON_SEARCH) -> resumed + (ToolPluginId.AMAZON_SEARCH to true)
                else -> resumed
            }
            return copy(profileBehavior = profileBehavior + (profileUid to previous.copy(toolPluginStates = choices)))
        }
        val behavior = if (pluginId == ToolPluginId.CRAWLERS) {
            previous.withCrawlersEnabled(enabled, (pluginExecution[ToolPluginId.CRAWLERS]?.crawlerNative != false) && isToolPluginEnabled(ToolPluginId.CRAWLERS) && isToolPluginEnabledForProfile(profileUid, ToolPluginId.READ_URL))
        } else {
            previous
        }
        return copy(profileBehavior = profileBehavior + (profileUid to behavior.copy(toolPluginStates = behavior.toolPluginStates + (pluginId to enabled))))
    }

    fun withToolPluginEnabled(pluginId: String, enabled: Boolean): AppFeatureSettings =
        copy(toolPluginStates = toolPluginStates + (pluginId to enabled))

    fun withDebugMetric(metric: DebugMetric, enabled: Boolean): AppFeatureSettings = when (metric) {
        DebugMetric.TOOL_CALLS -> copy(debugShowToolCalls = enabled)
        DebugMetric.TOTAL_TOKENS -> copy(debugShowTotalTokens = enabled)
        DebugMetric.TOKEN_SPEED -> copy(debugShowTokenSpeed = enabled)
        DebugMetric.TIME_TO_FIRST_TOKEN -> copy(debugShowTimeToFirstToken = enabled)
        DebugMetric.RUNTIME -> copy(debugShowRuntime = enabled)
        DebugMetric.HARDWARE -> copy(debugShowHardware = enabled)
        DebugMetric.NETWORK -> copy(debugShowNetwork = enabled)
        DebugMetric.DELEGATION_TRACE -> copy(debugShowDelegationTrace = enabled)
        DebugMetric.REVIEWER_TRACE -> copy(debugShowReviewerTrace = enabled)
        DebugMetric.MEMORY_RECALL -> copy(debugShowMemoryRecall = enabled)
        DebugMetric.TOKEN_COMPARISON -> copy(debugShowTokenComparison = enabled)
        DebugMetric.COMBINED_TEXT_MATCHES -> copy(debugShowCombinedTextMatches = enabled)
    }
}

@Serializable
enum class SpeculativeDecodingMode(val label: String, val enabled: Boolean?) {
    AUTO("Model default", null),
    OFF("Off", false),
    ON("On", true)
}

enum class DebugMetric(val title: String, val description: String) {
    TOOL_CALLS("Tool Calls", "Show tool names, durations, status and failures."),
    TOTAL_TOKENS("Token Totals", "Show prompt, completion and combined token counts."),
    TOKEN_SPEED("Token Speed", "Show live and average tokens generated per second."),
    TIME_TO_FIRST_TOKEN("Time To First Token", "Show latency before the first generated token."),
    RUNTIME("Runtime", "Show active provider, model, local backend and fallback state."),
    HARDWARE("Hardware", "Show memory, thermal and accelerator information."),
    NETWORK("Network", "Show provider latency and connection diagnostics."),
    DELEGATION_TRACE("Delegation Trace", "Show delegated model output in green inside expanded response details."),
    REVIEWER_TRACE("Reviewer Trace", "Show reviewer output in bright yellow inside expanded response details."),
    MEMORY_RECALL("Memory Recall", "Show recalled memory references in pink inside expanded response details."),
    TOKEN_COMPARISON("Token Comparison", "Compare input, output, total tokens and share across every model request in a response."),
    COMBINED_TEXT_MATCHES("Combined Text Matches", "Show quoted wording matches and contributing model badges only in Debug Mode. Hidden by default; does not disable provenance or profile colours.")
}

enum class AppFeature(
    val title: String,
    val description: String
) {
    NEW_CHAT_SCORES("Show Benchmark Scores in New Chat", "Show the selected model’s best compatible test result; never run a benchmark automatically."),
    NEW_CHAT_PRICES("Show Provider Prices in New Chat", "Show listed input and output rates, source, and freshness for the exact selected provider and model."),
    NEW_CHAT_PRICE_REFRESH("Automatically Refresh Provider Prices", "Refresh due public pricing metadata while New Chat is open. This does not make an inference request."),
    NEW_CHAT_COMMUNITY("Use Community Benchmark Fallback", "Read self-reported public scores only when no personal result matches. Never publish your results."),
    NEW_CHAT_BACKGROUND_PRICES("Refresh Prices in the Background", "Check eligible provider catalogues approximately every six hours. Requires visible prices and automatic refresh."),
    COMPACT_CHAT_LIST("Compact Conversation List", "Show a smaller conversation preview while preserving accessible actions."),
    SMOOTH_STREAMING("Follow Streaming Responses", "Keep the latest text visible until you scroll up."),
    CENTER_UNREAD("Center Unread Responses", "Open new replies at their beginning, in the middle of the screen."),
    RESPONSE_ANIMATION("Response Fade-In", "Animate newly generated text."),
    EDGE_FADES("Conversation Edge Fades", "Blend conversation content beneath the header and composer."),
    MESSAGE_TIMESTAMPS("Message Timestamps", "Display sent and received times."),
    QUEUED_FOLLOW_UPS("Live Follow-Up Messages", "Choose Follow up to add text to a running answer. Queued questions always wait for their own turn."),
    PARALLEL_SEARCH("Parallel Search Engines", "Query selected engines concurrently."),
    DEDUPLICATE_SEARCH("Deduplicate Search Results", "Combine matching URLs across engines."),
    REUSE_SEARCH("Reuse Identical Searches", "Reuse authorized successful evidence for up to 30 seconds."),
    DEDUPLICATE_SEARCH_CONTENT("Group Similar Coverage (Trial)", "Group long matching excerpts with corroborating titles. Expand sources to see alternate links."),
    GITHUB_CONDITIONAL_READS("GitHub Conditional Requests", "Reuse unchanged responses with ETag validation."),
    GITHUB_BLOB_CACHE("GitHub Immutable File Cache", "Reuse source files by their content hash."),
    LOCAL_MODEL_CACHE("Local Compiled-Model Cache", "Reuse compiled model resources between loads."),
    LOCAL_ASSIST("Local Assist (Trial)", "Use a warm local worker to select complete research records before remote synthesis. Read-only, bounded, and off by default."),
    LOCAL_NATIVE_METRICS("Native Runtime Metrics", "Collect detailed LiteRT and QNN execution metrics."),
    BACKGROUND_GENERATION(
        "Background Generation",
        "Keep active AI responses running when the app leaves the foreground."
    ),
    RESPONSE_NOTIFICATIONS(
        "Response Notifications",
        "Show a detailed notification when a background AI response finishes."
    ),
    AUTOMATIC_TITLES(
        "Automatic Conversation Titles",
        "Generate one accurate 4–8 word subject for a conversation, then keep it stable."
    ),
    ARCHIVE_OLDER_REPLIES(
        "Archive Older Responses",
        "Collapse assistant replies older than the latest three into expandable history."
    ),
    SHOW_REASONING("Show Reasoning", "Display the thinking text supplied by an AI, with an expandable panel in conversations."),
    SMART_SUGGESTIONS(
        "Smart Response Suggestions",
        "Suggest follow-up questions based on the latest answer. Move from Instant to Ultra for deeper checks, comparisons and challenges to assumptions."
    ),
    REMOTE_MCP(
        "Remote MCP Connections",
        "Allow profiles to discover and call tools from remote MCP servers."
    ),
    SHARED_TOOL_CALLS(
        "Shared Read-Only Tool Calls",
        "Reuse identical safe tool results across AIs in the same conversation turn."
    ),
    DEVICE_LOCATION(
        "Device Location Tool",
        "Allow profiles with the location tool assigned to request phone location."
    ),
    MODEL_DISCOVERY(
        "Provider Model Discovery",
        "Index models from supported remote providers for searchable profile model pickers."
    ),
    DIAGNOSTICS(
        "Network Diagnostics",
        "Record compact network timing and status for debugging. Detailed headers are optional in Debug → Logs; message bodies are excluded. Saved chats retain a small history of task steps even when this is off. Temporary chats do not retain that history."
    ),
    OPENROUTER_BATCH(
        "OpenRouter Batch Processing",
        "Allow asynchronous OpenRouter Batch API jobs for supported workloads."
    ),
    QNN_AUTO_FALLBACK(
        "QNN Automatic Fallback",
        "Automatically switch to LiteRT when Qualcomm QNN cannot load the selected model."
    )
}

object ToolPluginId {
    const val MODEL_DELEGATION = "model_delegation"
    const val LOCAL_MEMORY = "local_memory"
    const val CURRENT_DATE = "current_date"
    const val CALCULATOR = "calculator"
    const val READ_FILES = "read_files"
    const val READ_URL = "read_url"
    const val CRAWLERS = "crawlers"
    const val GITHUB = "github"
    const val AMAZON_SEARCH = "amazon_search"
    const val AMAZON_FREE = "amazon_free"
    const val NEWS = "news"
    const val AIRBNB = "airbnb"
    const val GOOGLE_PLACES = "service:google"
    const val DEEP_RESEARCH = "deep_research"
    const val WEB_ACCESS = "web_sources"
    const val AMAZON_ACCESS = "amazon_access"
    const val WEB_SEARCH = "web_search"
    const val DEVICE_LOCATION = "device_location"
    const val VOICE_CHAT = "voice_chat"
    const val HEALTH_CONNECT = "health_connect"
    const val TRIPO = "tripo_3d"

    val optInServices = setOf(VOICE_CHAT, CRAWLERS, AMAZON_SEARCH, AMAZON_FREE, NEWS, AIRBNB, GOOGLE_PLACES, DEEP_RESEARCH, HEALTH_CONNECT, TRIPO)

    fun nativeOperation(packageId: String, operation: String): String = "native:$packageId:$operation"

    fun connection(connectionUid: String): String = "connection:$connectionUid"
}
