package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool

/** Optional history requires a selected native source; a local decision tool grants no memory access. */
internal object GitHubEngineeringMemoryPreparation {
    fun eligible(context: GitHubConversationContext, tools: List<ResolvedAgentTool>): Boolean =
        tools.any { it.nativeGitHub && it.connectionUid != null && it.connectionUid == context.connectionUid }

    suspend fun prepare(
        context: GitHubConversationContext,
        tools: List<ResolvedAgentTool>,
        load: suspend () -> String,
        unavailable: suspend (GitHubEngineeringMemoryAccessRejected) -> Unit
    ): String = prepareOptional(context, tools, load, unavailable).orEmpty()

    suspend fun <T> prepareOptional(
        context: GitHubConversationContext,
        tools: List<ResolvedAgentTool>,
        load: suspend () -> T?,
        unavailable: suspend (GitHubEngineeringMemoryAccessRejected) -> Unit
    ): T? {
        if (!eligible(context, tools)) return null
        return try {
            load()
        } catch (rejected: GitHubEngineeringMemoryAccessRejected) {
            unavailable(rejected)
            null
        }
    }
}
