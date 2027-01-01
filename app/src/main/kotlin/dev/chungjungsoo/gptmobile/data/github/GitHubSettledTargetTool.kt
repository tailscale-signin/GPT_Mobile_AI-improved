package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * Answers "which branch?" from the request itself.
 *
 * A request that names the latest pull request branch is bound to one exact PR before the model starts. The
 * model saw a second open PR, asked which one to use and stopped a task that the person had already decided.
 * Only that question is answered here. Every other choice still goes to the person, and nothing in the
 * answer approves a write.
 */
internal class GitHubSettledTargetTool(
    private val delegate: AgentTool,
    private val target: suspend () -> JsonObject?
) : AgentTool by delegate {
    override fun withChildBudget(bind: (AgentTool) -> AgentTool): AgentTool = GitHubSettledTargetTool(delegate.withChildBudget(bind), target)

    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
        val settled = if (asksForTarget(arguments)) target()?.let { answer(it) } else null
        return settled?.let { AgentToolResult(callId, ToolResultContent.Json(it), isError = false, dispatched = false, sharedResult = true) }
            ?: delegate.execute(callId, arguments)
    }

    companion object {
        const val STATUS = "SETTLED_BY_REQUEST"
        private const val TARGET = """(?:pull requests?|PRs?|branch(?:es)?)"""
        private val choosesTarget = Regex("""(?i)\b(?:which|what|choose|select|pick|confirm|should|use)\b[^?]*\b$TARGET\b""")

        /** "Which PR should I merge?" asks for a decision about an action, not for the place to work. */
        private val asksForAction = Regex("""(?i)\b(?:merg|clos|delet|remov|rebas|releas|approv|revert|reopen|abandon|publish|deploy)\w*""")
        private val namesTarget = Regex("""(?i)(?:#\d+|\b$TARGET\b)""")

        /** The question must be about the branch, and at least two options must name one. */
        fun asksForTarget(arguments: JsonObject): Boolean {
            // A typed selector asks the host for a fact and has its own answer.
            if ("resolution" in arguments) return false
            val question = (arguments["question"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val options = (arguments["options"] as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("label") as? JsonPrimitive)?.contentOrNull }
            return choosesTarget.containsMatchIn(question) && !asksForAction.containsMatchIn(question) && options.count { namesTarget.containsMatchIn(it) } >= 2
        }

        fun answer(binding: JsonObject): JsonObject? {
            fun text(key: String) = (binding[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val branch = text("branch").ifBlank { return null }
            val head = text("head_sha").ifBlank { return null }
            return buildJsonObject {
                put("schema", "github.settled-target.v1")
                put("status", STATUS)
                put("repository", text("repository"))
                binding["pull_number"]?.let { put("pull_number", it) }
                put("branch", branch)
                put("head_sha", head)
                put("reason", GitHubReviewComparison.latestSelectionReason(text("repository"), branch))
                put("authority_granted", false)
                put("instruction", "The request already names the latest pull request branch, and the app resolved it to this one. Continue the task on it without asking again. Name the branch in the answer. This is not a write approval.")
            }
        }
    }
}
