package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject

/** A newly observed missing page advances acquisition without making its inventory complete. */
internal class GitHubPartialReadProgress {
    private data class Coverage(val pages: Set<Int>, val records: Int)
    private val observed = linkedMapOf<JsonObject, Coverage>()

    fun observe(call: ProviderEvent.ToolCall, result: AgentToolResult): Boolean {
        val current = GitHubRemotePageRecovery.observation(call, result) ?: return false
        val previous = observed[current.query]
        if (previous != null && (current.records <= previous.records || !current.pages.containsAll(previous.pages) || current.pages.size <= previous.pages.size)) return false
        // Do not evict a used identity and let replay of it become new progress.
        if (previous == null && observed.size >= 32) return false
        observed[current.query] = Coverage(current.pages, current.records)
        return true
    }
}
