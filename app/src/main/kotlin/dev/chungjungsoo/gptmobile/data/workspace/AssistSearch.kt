package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.agent.tool.AgentToolResolver
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool

/** No MCP discovery, fallback to a different connection, or consent prompts in a worker. */
internal suspend fun AgentToolResolver.assistProviders(profile: String): List<ResolvedAgentTool> =
    resolve(profile, cachedCataloguesOnly = true, inventoryNativeOnly = true, webEvidenceOnly = true).filter {
        it.realToolName == "web_search" &&
            it.connectionUid != null &&
            !it.authorizationIdentity.isNullOrBlank() &&
            it.canReuseResult != null &&
            !it.requiresPrivateServiceConsent
    }

internal suspend fun AgentToolResolver.assistSearch(profile: String, pin: String) =
    assistProviders(profile).singleOrNull { it.authorizationIdentity == pin && it.searchPreflight?.invoke() == null }
