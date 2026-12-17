package dev.chungjungsoo.gptmobile.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.chungjungsoo.gptmobile.data.agent.tool.AgentToolResolver
import dev.chungjungsoo.gptmobile.data.agent.tool.DelegationRecoveryInteractions
import dev.chungjungsoo.gptmobile.data.context.ContextBuilder
import dev.chungjungsoo.gptmobile.data.conversation.ConversationTitleSummarizer
import dev.chungjungsoo.gptmobile.data.database.dao.AgentPersistenceDao
import dev.chungjungsoo.gptmobile.data.database.dao.AgentRunDao
import dev.chungjungsoo.gptmobile.data.database.dao.ChatPlatformModelV2Dao
import dev.chungjungsoo.gptmobile.data.database.dao.ChatRoomV2Dao
import dev.chungjungsoo.gptmobile.data.database.dao.MessageV2Dao
import dev.chungjungsoo.gptmobile.data.localruntime.LocalRuntime
import dev.chungjungsoo.gptmobile.data.network.AnthropicAPI
import dev.chungjungsoo.gptmobile.data.network.GoogleAPI
import dev.chungjungsoo.gptmobile.data.network.GroqAPI
import dev.chungjungsoo.gptmobile.data.network.OpenAIAPI
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.repository.AttachmentUploadCoordinator
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.ChatRepositoryImpl
import dev.chungjungsoo.gptmobile.data.repository.LocalModelRepository
import dev.chungjungsoo.gptmobile.data.repository.ModelCatalogRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolEventRecorder
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object ChatRepositoryModule {

    @Provides
    @Singleton
    fun provideConversationTitleSummarizer(
        openAIAPI: OpenAIAPI,
        groqAPI: GroqAPI,
        googleAPI: GoogleAPI
    ): ConversationTitleSummarizer = ConversationTitleSummarizer(
        openAIAPI = openAIAPI,
        groqAPI = groqAPI,
        googleAPI = googleAPI
    )

    @Provides
    @Singleton
    fun provideChatRepository(
        @ApplicationContext context: Context,
        chatRoomV2Dao: ChatRoomV2Dao,
        messageV2Dao: MessageV2Dao,
        chatPlatformModelV2Dao: ChatPlatformModelV2Dao,
        agentPersistenceDao: AgentPersistenceDao,
        agentRunDao: AgentRunDao,
        settingRepository: SettingRepository,
        openAIAPI: OpenAIAPI,
        groqAPI: GroqAPI,
        anthropicAPI: AnthropicAPI,
        googleAPI: GoogleAPI,
        attachmentUploadCoordinator: AttachmentUploadCoordinator,
        contextBuilder: ContextBuilder,
        agentToolResolver: AgentToolResolver,
        toolEventRecorder: ToolEventRecorder,
        localRuntime: LocalRuntime,
        localModelRepository: LocalModelRepository,
        modelCatalogRepository: ModelCatalogRepository,
        @DeviceSocModel deviceSocModel: String,
        titleSummarizer: ConversationTitleSummarizer,
        factVault: FactVaultRepository,
        knowledge: dev.chungjungsoo.gptmobile.data.knowledge.MemoryDocumentRepository,
        toolApprovals: dev.chungjungsoo.gptmobile.data.permissions.ToolApprovalManager,
        invocationLedger: dev.chungjungsoo.gptmobile.data.accounting.InvocationLedger,
        delegationRecovery: DelegationRecoveryInteractions,
        database: dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2,
        memoryEnrichment: dev.chungjungsoo.gptmobile.data.memory.MemoryEnrichmentQueue,
        conversationDeletion: dev.chungjungsoo.gptmobile.data.privacy.ConversationDeletion,
        workspace: dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRepository,
        amazonMedia: dev.chungjungsoo.gptmobile.data.amazon.AmazonProductMediaCache,
        researchSessions: dev.chungjungsoo.gptmobile.data.research.ResearchSessionStore,
        examinationBarrier: javax.inject.Provider<dev.chungjungsoo.gptmobile.data.research.feature.CombinedExaminationBarrier>,
        toolStatistics: dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolStatisticsRepository,
        openRouterSettingsRepository: dev.chungjungsoo.gptmobile.data.repository.OpenRouterSettingsRepository,
        delegationActivity: dev.chungjungsoo.gptmobile.data.delegation.DelegationActivityStore,
        openRouterModelRepository: dev.chungjungsoo.gptmobile.data.repository.OpenRouterModelRepository,
        researchRecall: dev.chungjungsoo.gptmobile.data.research.memory.ResearchRecallProvider,
        localAssistPreparation: dev.chungjungsoo.gptmobile.data.assist.LocalAssistPreparation,
        memoryPreview: dev.chungjungsoo.gptmobile.data.readiness.MemoryPreviewCoordinator,
        combinedBudgets: dev.chungjungsoo.gptmobile.data.agent.CombinedTurnBudgetStore,
        combinedDecisions: dev.chungjungsoo.gptmobile.data.agent.CombinedCollectionDecisionStore,
        gitHubDecisions: dev.chungjungsoo.gptmobile.data.github.GitHubChatDecisions,
        gitHubDecisionNotifications: dev.chungjungsoo.gptmobile.data.github.GitHubDecisionNotifications,
        engineeringMemory: dev.chungjungsoo.gptmobile.data.github.GitHubEngineeringMemory,
        privacyPreflight: dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterPrivacyPreflight,
        gatewayAPI: dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAPI,
        gatewayConversations: dev.chungjungsoo.gptmobile.data.github.GatewayConversationRepository,
        gatewayEngineering: dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringRepository,
        reasoningCapabilities: dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityRepository,
        gitHubApprovalState: dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore,
        privacyMode: PrivacyModeStore,
        repositoryTaskContext: dev.chungjungsoo.gptmobile.data.github.GitHubTaskContextPreparation,
        modelPreparation: dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationRepository,
        conversationSearch: dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchRepository,
        retrievalRuntimeFactory: dev.chungjungsoo.gptmobile.data.retrieval.RetrievalRuntimeFactory,
        researchRuntimeFactory: dev.chungjungsoo.gptmobile.data.research.ResearchRuntimeFactory,
        searchEvidenceStore: dev.chungjungsoo.gptmobile.data.research.ScopedSearchEvidenceStore,
        knownGatewayProfiles: dev.chungjungsoo.gptmobile.data.github.GatewayKnownProfileStore
    ): ChatRepository = ChatRepositoryImpl(
        context = context,
        chatRoomV2Dao = chatRoomV2Dao,
        messageV2Dao = messageV2Dao,
        chatPlatformModelV2Dao = chatPlatformModelV2Dao,
        agentPersistenceDao = agentPersistenceDao,
        agentRunDao = agentRunDao,
        settingRepository = settingRepository,
        openAIAPI = openAIAPI,
        groqAPI = groqAPI,
        anthropicAPI = anthropicAPI,
        googleAPI = googleAPI,
        attachmentUploadCoordinator = attachmentUploadCoordinator,
        contextBuilder = contextBuilder,
        agentToolResolver = agentToolResolver,
        toolEventRecorder = toolEventRecorder,
        localRuntime = localRuntime,
        localModelRepository = localModelRepository,
        modelCatalogRepository = modelCatalogRepository,
        deviceSocModel = deviceSocModel,
        titleSummarizer = titleSummarizer,
        factVault = factVault,
        knowledge = knowledge,
        toolApprovals = toolApprovals,
        invocationLedger = invocationLedger,
        delegationRecovery = delegationRecovery,
        pendingPromptDao = database.pendingPromptDao(),
        memoryEnrichment = memoryEnrichment,
        conversationDeletion = conversationDeletion,
        workspace = workspace,
        amazonMedia = amazonMedia,
        researchSessions = researchSessions,
        examinationBarrier = examinationBarrier,
        openRouterModelRepository = openRouterModelRepository,
        toolStatistics = toolStatistics,
        delegationActivity = delegationActivity,
        openRouterSettingsRepository = openRouterSettingsRepository,
        researchRecall = researchRecall,
        localAssistPreparation = localAssistPreparation,
        memoryPreview = memoryPreview,
        combinedBudgets = combinedBudgets,
        combinedDecisions = combinedDecisions,
        gitHubDecisions = gitHubDecisions,
        gitHubDecisionNotifications = gitHubDecisionNotifications,
        engineeringMemory = engineeringMemory,
        privacyPreflight = privacyPreflight,
        gatewayAPI = gatewayAPI,
        gatewayConversations = gatewayConversations,
        gatewayEngineering = gatewayEngineering,
        reasoningCapabilities = reasoningCapabilities,
        gitHubApprovalState = gitHubApprovalState,
        privacyMode = privacyMode,
        repositoryTaskContext = repositoryTaskContext,
        modelPreparation = modelPreparation,
        conversationSearch = conversationSearch,
        retrievalRuntimeFactory = retrievalRuntimeFactory,
        searchEvidenceStore = searchEvidenceStore,
        knownGatewayProfiles = knownGatewayProfiles,
        researchRuntimeFactory = researchRuntimeFactory
    )
}
