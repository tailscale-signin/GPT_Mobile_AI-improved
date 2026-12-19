package dev.chungjungsoo.gptmobile.data.model

import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.github.GitHubDecisionPreference

data class AppFeatureSettings(
    val githubDecisionPreferences: Map<Int, GitHubDecisionPreference> = emptyMap(),
    val conversationIdentities: Map<Int, String> = emptyMap(),
    val conversationGitHub: Map<Int, GitHubConversationContext> = emptyMap()
)
