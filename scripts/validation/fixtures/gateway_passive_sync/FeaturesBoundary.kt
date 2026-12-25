package dev.chungjungsoo.gptmobile.data.model

import dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.readiness.ReadinessSettings

data class AppFeatureSettings(
    val gatewayAutomatic: Boolean = true,
    val githubBlobCache: Boolean = true,
    val conversationGitHub: Map<Int, GitHubConversationContext> = emptyMap(),
    val githubProfileOverrides: Map<String, GitHubChatProfileOverride> = emptyMap(),
    val readiness: ReadinessSettings = ReadinessSettings()
) {
    fun isToolPluginEnabledForProfile(profile: String, plugin: String) = true
}
object ToolPluginId {
    const val GITHUB = "github"
    fun connection(uid: String) = uid
}
