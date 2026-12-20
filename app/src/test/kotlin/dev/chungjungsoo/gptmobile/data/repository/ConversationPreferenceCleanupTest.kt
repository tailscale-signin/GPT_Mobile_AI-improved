package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class ConversationPreferenceCleanupTest {
    @Test fun deletedOwnersArePrunedWithoutAffectingSavedPeersOrGlobalSettings() {
        val settings = AppFeatureSettings(
            researchChatIds = setOf(2, 20),
            conversationReasoning = mapOf(2 to true, 20 to false),
            multiChatWorkspaces = mapOf(2 to listOf(20), 20 to listOf(2, 21)),
            gatewayExclusiveChats = mapOf(2 to "gone", 20 to "keep"),
            gatewayExclusiveConnections = setOf("keep", "unrelated")
        )
        val result = settings.retainChatPreferences { it != 2 }
        assertEquals(setOf(20), result.researchChatIds)
        assertEquals(mapOf(20 to false), result.conversationReasoning)
        assertEquals(mapOf(20 to listOf(21)), result.multiChatWorkspaces)
        assertEquals(mapOf(20 to "keep"), result.gatewayExclusiveChats)
        assertEquals(settings.gatewayExclusiveConnections, result.gatewayExclusiveConnections)
        assertEquals(result, result.retainChatPreferences { it != 2 })
    }
}
