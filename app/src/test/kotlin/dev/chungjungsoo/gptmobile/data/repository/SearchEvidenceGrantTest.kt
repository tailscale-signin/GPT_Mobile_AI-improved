package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchMergePolicy
import dev.chungjungsoo.gptmobile.data.database.dao.AgentPersistenceDao
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.knowledge.MemoryDocumentRepository
import dev.chungjungsoo.gptmobile.data.knowledge.MemoryScope
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayExclusiveTurn
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchFeatureSettings
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchEvidenceGrantTest {
    @Test fun savedRouteMessageAndBothRecallPermissionsAreRechecked() = runBlocking {
        val settings = mockk<SettingRepository>()
        val chats = mockk<AgentPersistenceDao>()
        val documents = mockk<MemoryDocumentRepository>()
        val facts = mockk<FactVaultRepository>()
        val profile = PlatformV2(name = "Gateway", uid = "gateway", apiUrl = "http://192.168.10.1:8080", model = "model")
        val message = MessageV2(id = 11, chatId = 7, content = "Search for ceramic turbine manufacturing", platformType = null)
        val room = ChatRoomV2(id = 7, title = "Room", enabledPlatform = listOf(profile.uid))
        val flags = AppFeatureSettings(researchFeature = ResearchFeatureSettings(researchMemory = true, shareResearchRecall = true))
            .withToolPluginEnabled(ToolPluginId.DEEP_RESEARCH, true)
            .withToolPluginEnabled(ToolPluginId.WEB_SEARCH, true)
            .withProfileToolPluginEnabled(profile.uid, ToolPluginId.DEEP_RESEARCH, true)
            .withProfileToolPluginEnabled(profile.uid, ToolPluginId.WEB_SEARCH, true)
        val memory = FactVaultSnapshot(enabled = true)
        val engine = ResolvedAgentTool(mockk(), null, "Web", "web_search", "web_search", shareableReadOnly = true, operationEffect = ToolOperationEffect.READ_ONLY)
        coEvery { settings.fetchPlatformV2s() } returns listOf(profile)
        coEvery { settings.getFeatureSettings() } returns flags
        coEvery { settings.providerActivationRequired(profile) } returns false
        coEvery { settings.providerPermissionRevision(profile) } returns "permission"
        coEvery { chats.getChatRoom(7) } returns room
        coEvery { chats.recoveryMessage(11) } returns message
        coEvery { documents.scopeForChat(7) } returns MemoryScope()
        coEvery { facts.recallConsent() } returns memory
        val grants = SearchEvidenceGrant(settings, chats, documents, facts)
        suspend fun capture(route: ResolvedAgentTool = engine) = grants.capture(message, profile, null, listOf(route), SearchMergePolicy())
        val access = requireNotNull(capture())
        assertTrue(access.allowed(access.owner))
        assertNull(capture(engine.copy(connectionUid = "remote")))
        assertNull(capture(engine.copy(requiresPrivateServiceConsent = true)))
        withContext(GatewayExclusiveTurn("pro")) {
            assertFalse(access.allowed(access.owner))
            assertNull(capture())
        }
        coEvery { settings.getFeatureSettings() } returns flags.copy(gatewayExclusiveChats = mapOf(7 to "gateway"))
        assertFalse(access.allowed(access.owner))
        coEvery { settings.getFeatureSettings() } returns flags.copy(researchFeature = flags.researchFeature.copy(shareResearchRecall = false))
        assertFalse(access.allowed(access.owner))
        coEvery { settings.getFeatureSettings() } returns flags.copy(researchFeature = flags.researchFeature.copy(researchMemory = false))
        assertFalse(access.allowed(access.owner))
        coEvery { settings.getFeatureSettings() } returns flags
        coEvery { facts.recallConsent() } returns memory.copy(settings = memory.settings.copy(sameChatOnly = true))
        assertFalse(access.allowed(access.owner))
        coEvery { facts.recallConsent() } returns memory.copy(suppressedMessages = setOf("personal:7:11"))
        assertFalse(access.allowed(access.owner))
        coEvery { facts.recallConsent() } returns memory
        coEvery { documents.scopeForChat(7) } returns MemoryScope(key = "project:other")
        assertFalse(access.allowed(access.owner))
        coEvery { documents.scopeForChat(7) } returns MemoryScope()
        coEvery { chats.getChatRoom(7) } returns room.copy(isTemporary = true)
        assertFalse(access.allowed(access.owner))
        coEvery { chats.getChatRoom(7) } returns room.copy(privacyModeLocked = true)
        assertFalse(access.allowed(access.owner))
        coEvery { chats.getChatRoom(7) } returns room
        coEvery { chats.recoveryMessage(11) } returns message.copy(content = "Research a different topic")
        assertFalse(access.allowed(access.owner))
        coEvery { chats.recoveryMessage(11) } returns null
        assertFalse(access.allowed(access.owner))
    }
}
