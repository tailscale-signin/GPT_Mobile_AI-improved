package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition

/** Classify the two read-only facades without changing their stored invocation identity. */
internal fun String.githubOperationFamily(): String = when (val name = substringBefore("__")) {
    "github_context_inspect" -> "github_context"
    "github_pr_inspect" -> "github_pr"
    else -> name
}

internal fun String.isGatewayRepositoryTool(): Boolean = githubOperationFamily() in setOf("repository_graph", "repository_workspace")

/** Read facades share observations only within the same selected connection. */
internal fun String.githubReadFacadeMatches(other: String): Boolean = this == other ||
    githubOperationFamily() in setOf("github_context", "github_pr") &&
    githubOperationFamily() == other.githubOperationFamily() &&
    substringAfter("__", "") == other.substringAfter("__", "")

/** One name for both facades of a connection, so that a page read through either belongs to the same list. */
internal fun String.githubReadFacade(): String = githubOperationFamily().let { family ->
    if (family in setOf("github_context", "github_pr")) this.replaceFirst(substringBefore("__"), family) else this
}

/** Consider only supplied schemas, retaining the selected connection when a facade changes. */
internal fun githubFamilyTools(tools: List<AgentToolDefinition>, family: String): List<AgentToolDefinition> {
    val candidates = tools.filter { it.modelVisible && it.name.githubOperationFamily() == family }
    if (family !in setOf("github_context", "github_pr")) return candidates
    val connection = candidates.firstOrNull()?.name?.substringAfter("__", "") ?: return emptyList()
    return candidates.filter { it.name.substringAfter("__", "") == connection }
}
