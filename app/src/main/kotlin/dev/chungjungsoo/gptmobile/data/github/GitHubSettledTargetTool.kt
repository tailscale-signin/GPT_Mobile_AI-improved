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
 * Explicit issue resolution policy is also a request fact. Other questions still go to the person.
 * Neither response approves a write.
 */
internal class GitHubSettledTargetTool(
    private val delegate: AgentTool,
    private val acceptedRequest: String = "",
    private val target: suspend () -> JsonObject?
) : AgentTool by delegate {
    override fun withChildBudget(bind: (AgentTool) -> AgentTool): AgentTool = GitHubSettledTargetTool(delegate.withChildBudget(bind), acceptedRequest, target)

    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
        val settled = issuePolicy(arguments, acceptedRequest) ?: if (asksForTarget(arguments)) target()?.let { answer(it) } else null
        return settled?.let { AgentToolResult(callId, ToolResultContent.Json(it), isError = false, dispatched = false, sharedResult = true) }
            ?: delegate.execute(callId, arguments)
    }

    companion object {
        const val STATUS = "SETTLED_BY_REQUEST"

        // Match policy questions only. Never select an option or turn a preference
        // into a grant for a specific issue, a write or an additional operation.
        private val closureQuestion = Regex(
            """(?i)(?:how should (?:i|we) handle (?:open )?(?:reports|issues) [^?]{1,260}before (?:changing and )?closing (?:issues|them)|""" +
                """(?:which|what) (?:issue )?closure policy should (?:i|we) (?:use|apply)(?: for (?:all |open )?(?:issues|reports))?)\?"""
        )
        private val unrelatedAction = Regex("""(?i)\b(?:approv|authoriz|grant|merg|delet|publish|deploy|releas|push|bypass|skip|credential|permission|token|secret|rebas|revert)\w*|#\d+|https?://""")
        private val closureLabels = setOf("close after any action", "close after action", "close after action taken", "close once action is taken", "action taken")

        private fun issuePolicy(arguments: JsonObject, request: String): JsonObject? {
            if (request.isBlank() || "resolution" in arguments) return null
            val question = (arguments["question"] as? JsonPrimitive)?.contentOrNull?.trim() ?: return null
            if (!closureQuestion.matches(question) || unrelatedAction.containsMatchIn(question)) return null
            val options = arguments["options"] as? JsonArray ?: return null
            if (options.size !in 2..4) return null
            val labels = options.map {
                val option = it as? JsonObject ?: return null
                if (option["enter_value"] == JsonPrimitive(true) || unrelatedAction.containsMatchIn(option.toString())) return null
                (option["label"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase(java.util.Locale.ROOT) ?: return null
            }
            if (labels.count { it in closureLabels } != 1 || GitHubIssueIntent.closurePolicy(request) != GitHubIssueIntent.ClosurePolicy.ACTION_TAKEN) return null
            return buildJsonObject {
                put("schema", "github.settled-issue-policy.v1")
                put("status", STATUS)
                put("closure_policy", "ACTION_TAKEN")
                put("authority_granted", false)
                put("instruction", "The request already defines resolution after documented action on each issue. Continue independent authorized work. Preserve per-issue evidence, write approvals and validation requirements. Report unverified outcomes accurately.")
            }
        }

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
                put("reason", GitHubReviewComparison.latestSelectionReason())
                put("authority_granted", false)
                put("instruction", "The request already names the latest pull request branch, and the app resolved it to this one. Continue the task on it without asking again. Name the branch in the answer. This is not a write approval.")
            }
        }
    }
}
