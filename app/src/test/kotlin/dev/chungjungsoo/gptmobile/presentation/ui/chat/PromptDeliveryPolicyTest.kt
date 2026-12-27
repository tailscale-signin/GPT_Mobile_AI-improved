package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.ActiveAgentRun
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PromptDeliveryPolicyTest {
    private val room = ChatRoomV2(id = 7, title = "Delivery", enabledPlatform = listOf("p"))
    private val profile = PlatformV2(uid = "p", name = "Primary", compatibleType = ClientType.OPENROUTER, model = "model")
    private val saved = AgentRun("live", 7, 1, 2, "p", profile.compatibleType.name, profile.model, AgentRunStatus.RUNNING)
    private val live = ActiveAgentRun("live", 7, "p", 2)

    @Test fun everyEffortTargetsOnlyOneCompatibleAnswerInTheSelectedChat() {
        for (effort in IntelligenceEffort.entries) {
            val active = live.copy(acceptedIntelligenceEffort = effort)
            val otherChat = active.copy(runId = "other", chatId = 8)
            for (mode in NewChatType.entries) {
                for (count in (1..2).filter(mode::isCountValid)) {
                    val participants = listOf("p", "second").take(count)
                    val chat = room.copy(enabledPlatform = participants, activePlatform = participants, conversationMode = mode.executionMode(count))
                    val owner = if (mode == NewChatType.RESEARCH) active.copy(researchRootWorkId = "7:1") else active
                    val running = if (count == 1) listOf(owner, otherChat) else listOf(owner, active.copy(runId = "parallel", profileUid = "second", assistantMessageId = 3))
                    val target = liveFollowUpTarget(chat, false, profile, effort, running, mapOf("live" to saved))
                    assertEquals("$mode · $count profiles · $effort", if (count == 1) "live" else null, target)
                }
            }
        }
    }

    @Test fun frozenAndNonInteractiveRoutesNeverOfferALiveTargetAtAnyEffort() {
        for (effort in IntelligenceEffort.entries) {
            val active = listOf(live.copy(acceptedIntelligenceEffort = effort))
            fun target(chat: ChatRoomV2 = room, voice: Boolean = false, selected: PlatformV2 = profile, record: AgentRun = saved) =
                liveFollowUpTarget(chat, voice, selected, effort, active, mapOf("live" to record))
            assertNull(target(room.copy(conversationMode = ConversationMode.COMBINED)))
            assertNull(target(room.copy(conversationMode = ConversationMode.GATEWAY)))
            assertNull(target(room.copy(privacyModeLocked = true)))
            assertNull(target(room.copy(privacyModeEnabled = true)))
            assertNull(target(voice = true))
            assertNull(target(selected = profile.copy(batchMode = true)))
            assertNull(target(record = saved.copy(gatewayJobId = "remote")))
            for (provider in ClientType.entries) {
                val expected = if (provider == ClientType.FREE || provider == ClientType.LITERT_LM) null else "live"
                val target = target(selected = profile.copy(compatibleType = provider), record = saved.copy(providerSnapshot = provider.name))
                assertEquals("$provider · $effort", expected, target)
            }
        }
    }

    @Test fun staleProgressCannotOverrideSavedCompletionOrAChangedModelAndEffort() {
        fun target(record: AgentRun, effort: IntelligenceEffort? = null) =
            liveFollowUpTarget(room, false, profile, effort, listOf(live), mapOf("live" to record))
        assertEquals("live", target(saved))
        for (status in AgentRunStatus.terminal + listOf(AgentRunStatus.WAITING_REMOTE_JOB, AgentRunStatus.WAITING_MEMORY, AgentRunStatus.WAITING_PROVIDER_LIMIT)) {
            assertNull(status, target(saved.copy(status = status)))
        }
        assertNull(target(saved.copy(assistantMessageId = 3)))
        assertNull(target(saved.copy(modelSnapshot = "other")))
        assertNull(target(saved.copy(providerSnapshot = ClientType.LLAMA.name)))
        assertNull(target(saved.copy(profileUid = "other")))
        for (effort in IntelligenceEffort.entries) assertNull(target(saved, effort))
    }
}
