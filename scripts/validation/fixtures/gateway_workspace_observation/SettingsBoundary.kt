package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext

/** Host port: actual SettingRepository and encrypted configuration reads are not executed here. */
data class HostWorkspacePreferences(val githubTools: Boolean = false)
data class HostWorkspaceProfile(val uid: String, val enabled: Boolean = true, val disableAllTools: Boolean = true, val disableRemoteTools: Boolean = true)
data class HostWorkspaceFeatures(val conversationGitHub: Map<Int, GitHubConversationContext> = emptyMap(), val githubProfileOverrides: Map<String, HostWorkspacePreferences> = emptyMap())

class SettingRepository(var features: HostWorkspaceFeatures = HostWorkspaceFeatures()) {
    suspend fun getFeatureSettings() = features
    suspend fun fetchPlatformV2s(): List<HostWorkspaceProfile> = emptyList()
}
