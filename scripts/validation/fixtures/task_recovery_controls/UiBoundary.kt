package dev.chungjungsoo.gptmobile.data.model

import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext

/** No configured UI or research selection is constructed by this scope. */
class ChatMcpToolConfig private constructor() {
    val github: GitHubConversationContext? get() = error("UI selection is not executed")
    val combined: Any? get() = error("UI selection is not executed")
    val githubDraftRepair: Any? get() = error("UI selection is not executed")
    val research: ResearchSelection? get() = error("UI selection is not executed")
}

class ResearchSelection private constructor() {
    val researchToggle: Boolean get() = error("UI selection is not executed")
}
