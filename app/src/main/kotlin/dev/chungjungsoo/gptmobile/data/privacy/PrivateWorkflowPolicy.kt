package dev.chungjungsoo.gptmobile.data.privacy

import dev.chungjungsoo.gptmobile.data.agent.AgentStageRequest
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.NewChatType

/** Privacy Mode covers exactly Single, Multi and Combined text chats. */
internal object PrivateWorkflowPolicy {
    const val UNAVAILABLE = "Privacy Mode is only available in Single, Multi and Combined chats."

    fun available(type: NewChatType): Boolean = when (type) {
        NewChatType.SINGLE, NewChatType.MULTI_CHAT, NewChatType.COMBINED -> true
        NewChatType.GITHUB, NewChatType.RESEARCH -> false
    }

    /** Every remote step of an accepted turn must be able to run on masked text alone. */
    fun supports(tools: ChatMcpToolConfig?, stage: AgentStageRequest? = null): Boolean = tools?.github == null &&
        tools?.research?.researchToggle != true &&
        tools?.combined?.requested?.acceptedResearch == null &&
        (stage == null || tools?.combined != null)
}
