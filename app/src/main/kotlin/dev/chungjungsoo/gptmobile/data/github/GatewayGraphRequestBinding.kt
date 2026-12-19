package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Caller/model arguments cannot replace the admitted GitHub host or pinned source. */
internal object GatewayGraphRequestBinding {
    fun bind(repository: String, branch: String, commitSha: String, arguments: JsonObject, githubHost: String? = null): JsonObject {
        require(arguments.toString().length <= 64_000) { "Graph request exceeds its inspection limit." }
        require(commitSha.matches(Regex("[a-fA-F0-9]{40}"))) { "Graph qualification requires the exact selected repository commit SHA." }
        val selectedHost = GatewayGitHubHostPolicy.identity(githubHost)
        val suppliedHost = arguments["github_host"]
        require(suppliedHost == null || suppliedHost is JsonPrimitive && suppliedHost.isString && suppliedHost.content == selectedHost) { "Graph request must use the selected GitHub host." }
        val pinned = mapOf(
            "repository" to JsonPrimitive(repository),
            "branch" to JsonPrimitive(branch),
            "commit_sha" to JsonPrimitive(commitSha.lowercase(java.util.Locale.ROOT))
        )
        pinned.forEach { (name, value) ->
            val supplied = arguments[name]
            require(supplied == null || supplied is JsonPrimitive && supplied.isString && supplied.content.equals(value.content, ignoreCase = name != "branch")) {
                "Graph request must use the selected repository revision."
            }
        }
        return JsonObject(arguments - "github_host" + pinned + githubHost?.let { mapOf("github_host" to JsonPrimitive(selectedHost)) }.orEmpty())
    }
}
