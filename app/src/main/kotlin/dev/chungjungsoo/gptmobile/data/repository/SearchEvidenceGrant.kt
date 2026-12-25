package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchMergePolicy
import dev.chungjungsoo.gptmobile.data.agent.tool.selectionId
import dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority
import dev.chungjungsoo.gptmobile.data.database.dao.AgentPersistenceDao
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.knowledge.MemoryDocumentRepository
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.EndpointLocality
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.endpointLocality
import dev.chungjungsoo.gptmobile.data.model.excludesMemory
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayExclusiveTurn
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey
import dev.chungjungsoo.gptmobile.data.privacy.PrivateTurn
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.research.UniversalEvidenceMemory
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext

/** Only opt-in, public, built-in web research can leave its original request scope. */
internal class SearchEvidenceGrant(
    private val settings: SettingRepository,
    private val chats: AgentPersistenceDao,
    private val knowledge: MemoryDocumentRepository,
    private val facts: FactVaultRepository
) {
    suspend fun capture(
        message: MessageV2,
        profile: PlatformV2,
        tools: ChatMcpToolConfig?,
        engines: List<ResolvedAgentTool>,
        policy: SearchMergePolicy
    ): UniversalEvidenceMemory.Access? {
        if (message.id <= 0 ||
            message.chatId <= 0 ||
            message.attachments.isNotEmpty() ||
            tools?.isToolEnabled("deep_research") == false ||
            tools?.isToolEnabled("web_search") == false ||
            tools?.voiceResponsePolicy != null ||
            !policy.reuseIdenticalRequests ||
            engines.isEmpty() ||
            engines.any { it.connectionUid != null || !it.shareableReadOnly || it.realToolName != "web_search" || it.requiresPrivateServiceConsent } ||
            UniversalEvidenceMemory.topic(message.content) == null
        ) {
            return null
        }
        return try {
            val boundary = knowledge.scopeForChat(message.chatId).key
            val owner = current(message.chatId, message.id, profile.uid, boundary, message.content) ?: return null
            val scope = SearchEvidenceScope.create(0, "public-previews-v1", boundary, engines.map { it.selectionId() to it.authorizationIdentity }, policy)
            UniversalEvidenceMemory.Access(owner, scope) { candidate ->
                candidate == current(candidate.chatId, candidate.messageId, candidate.profileUid, boundary)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun current(chatId: Int, messageId: Int, uid: String, boundary: String, expected: String? = null): UniversalEvidenceMemory.Owner? {
        if (currentCoroutineContext()[GatewayExclusiveTurn] != null || currentCoroutineContext()[PrivateTurn.Key] != null) return null
        val live = settings.getFeatureSettings()
        if (!live.researchFeature.enabled ||
            !live.researchFeature.researchMemory ||
            !live.reuseSearchRequests ||
            !live.sharedReadOnlyToolCalls ||
            !live.isToolPluginEnabledForProfile(uid, ToolPluginId.WEB_SEARCH) ||
            !live.isToolPluginEnabledForProfile(uid, ToolPluginId.DEEP_RESEARCH) ||
            live.pluginExecution[ToolPluginId.WEB_SEARCH]?.retrievalIntelligence?.caching == false ||
            chatId in live.gatewayExclusiveChats ||
            chatId in live.conversationGitHub
        ) {
            return null
        }
        val room = chats.getChatRoom(chatId) ?: return null
        if (room.isTemporary ||
            room.privacyModeEnabled ||
            room.privacyModeLocked ||
            room.conversationMode != ConversationMode.STANDARD ||
            uid !in room.activePlatform
        ) {
            return null
        }
        val scope = knowledge.scopeForChat(chatId)
        val sourceKey = "$chatId:$messageId"
        if (scope.key != boundary ||
            scope.isTemporary ||
            scope.privacyLocked ||
            chatId in scope.privateChatIds ||
            sourceKey in scope.excludedSources
        ) {
            return null
        }
        val profile = settings.fetchPlatformV2s().singleOrNull { it.uid == uid } ?: return null
        if (!profile.enabled ||
            profile.excludesMemory() ||
            profile.disableAllTools ||
            profile.disableLocalTools ||
            profile.disableRemoteTools ||
            gatewayExclusiveConnectionKey(uid, profile.apiUrl) in live.gatewayExclusiveConnections ||
            settings.providerActivationRequired(profile)
        ) {
            return null
        }
        val memory = facts.recallConsent()
        val policy = memory.settings
        // A LAN Gateway is still a separate machine. Sharing research with it
        // requires the same remote-recall consent as any external provider.
        val leavesDevice = profile.compatibleType != ClientType.LITERT_LM && endpointLocality(profile.apiUrl) != EndpointLocality.ON_DEVICE
        if (!memory.enabled ||
            !policy.learningEnabled ||
            !policy.recallEnabled ||
            !policy.semanticRecall ||
            policy.sameChatOnly ||
            policy.reviewBeforeRecall ||
            chatId in memory.suppressedChats ||
            "$boundary:$sourceKey" in memory.suppressedMessages ||
            leavesDevice &&
            (!policy.allowCloudRecall || !live.researchFeature.shareResearchRecall)
        ) {
            return null
        }
        val source = chats.recoveryMessage(messageId) ?: return null
        if ((expected != null && source.content != expected) ||
            source.chatId != chatId ||
            source.platformType != null ||
            source.attachments.isNotEmpty() ||
            UniversalEvidenceMemory.topic(source.content) == null
        ) {
            return null
        }
        val suppressedHash = researchHash(source.content.trim().trimEnd('.', '!').lowercase(java.util.Locale.ROOT))
        if ("$boundary:$suppressedHash" in memory.suppressedEvidence) return null
        val revision = researchHash(
            listOf(
                boundary,
                room.createdAt,
                source.createdAt,
                researchHash(source.content),
                ConfiguredDispatchAuthority.profileRevision(profile),
                ConfiguredDispatchAuthority.policyRevision(live, uid, chatId),
                settings.providerPermissionRevision(profile)
            ).joinToString("\n")
        )
        return UniversalEvidenceMemory.Owner(chatId, messageId, uid, revision)
    }
}
