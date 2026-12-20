package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import dev.chungjungsoo.gptmobile.data.research.ResearchTimeouts
import kotlinx.serialization.json.JsonObject

/** Local resolver approval is separate from semantic capabilities advertised by a remote tool. */
interface ApprovedReadOnlyAgentTool {
    val approvedReadOnly: Boolean
}

internal object ToolReplaySafety {
    /** A read-only wrapper cannot prove the outcome of a dispatched graph index update. */
    fun observedEffect(name: String, arguments: JsonObject, declared: ToolOperationEffect): ToolOperationEffect =
        if (GitHubAuthorizationBoundary.isLocalGraphIndexing(name, arguments)) ToolOperationEffect.MUTATION else declared

    fun isReplayableRead(name: String, arguments: JsonObject, tool: AgentTool? = null): Boolean {
        if (GitHubAuthorizationBoundary.isLocalGraphIndexing(name, arguments)) return false
        return name == ProgressiveToolCatalog.NAME ||
            GitHubAuthorizationBoundary.isReplayableRead(name, arguments) ||
            ResearchTimeouts.isAcademicRead(name) ||
            ToolOperationEffects.of(tool) == ToolOperationEffect.READ_ONLY
    }
}
