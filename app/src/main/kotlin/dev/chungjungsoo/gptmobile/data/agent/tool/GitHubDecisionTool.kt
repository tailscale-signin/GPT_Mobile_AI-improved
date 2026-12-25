package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.github.GitHubChatDecision
import dev.chungjungsoo.gptmobile.data.github.GitHubChatDecisions
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.github.GitHubDecisionOption
import dev.chungjungsoo.gptmobile.data.github.GitHubDecisionResolution
import dev.chungjungsoo.gptmobile.data.github.GitHubDecisionResolver
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Local interactive input; it cannot authorize or execute a repository mutation. */
internal class GitHubDecisionTool(
    private val decisions: GitHubChatDecisions,
    private val chatId: Int,
    private val sourceMessageId: Int,
    private val profileUid: String,
    private val workspace: GitHubConversationContext,
    private val persistent: Boolean,
    private val allowed: suspend () -> Boolean,
    private val offered: suspend (GitHubChatDecision) -> Unit = {},
    private val useSuggestion: suspend () -> Boolean = { false },
    private val conversationIdentity: String = "",
    private val resolveContext: suspend (JsonObject) -> GitHubDecisionResolution? = { null }
) : AgentTool {
    override val managesExecutionBudget = true
    override val definition = AgentToolDefinition(
        NAME,
        "Ask a consequential feature/design question with 2-4 button choices. Each option needs label and may include only detail and enter_value. Use recommended for a zero-based index. For a routine context or permission question, include resolution with a typed current-workspace selector or EXISTING_TOOL_AUTHORITY plus exact tool and arguments. The host checks accepted context and current grants first. Unresolved questions are saved. This tool cannot approve GitHub writes or choose designs from model labels.",
        buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    fun text(max: Int) = buildJsonObject {
                        put("type", "string")
                        put("maxLength", max)
                    }
                    put("question", text(400))
                    put("context", text(1200))
                    put(
                        "resolution",
                        buildJsonObject {
                            put("type", "object")
                            put(
                                "properties",
                                buildJsonObject {
                                    put(
                                        "kind",
                                        buildJsonObject {
                                            put("type", "string")
                                            put("enum", JsonArray(GitHubDecisionResolver.kinds.sorted().map(::JsonPrimitive)))
                                        }
                                    )
                                    put("tool", text(128))
                                    put("arguments", buildJsonObject { put("type", "object") })
                                }
                            )
                            put("required", JsonArray(listOf(JsonPrimitive("kind"))))
                            put("additionalProperties", false)
                        }
                    )
                    put(
                        "options",
                        buildJsonObject {
                            put("type", "array")
                            put("minItems", 2)
                            put("maxItems", 4)
                            put(
                                "items",
                                buildJsonObject {
                                    put("type", "object")
                                    put(
                                        "properties",
                                        buildJsonObject {
                                            put("label", text(80))
                                            put("detail", text(240))
                                            put(
                                                "enter_value",
                                                buildJsonObject {
                                                    put("type", "boolean")
                                                    put("description", "Open a field for a commit, tag or branch instead of submitting the option label.")
                                                }
                                            )
                                        }
                                    )
                                    put("required", JsonArray(listOf(JsonPrimitive("label"))))
                                    put("additionalProperties", false)
                                }
                            )
                        }
                    )
                    put(
                        "recommended",
                        buildJsonObject {
                            put("type", "integer")
                            put("minimum", 0)
                            put("maximum", 3)
                            put("description", "Optional zero-based option index; only a recommendation.")
                        }
                    )
                }
            )
            put("required", JsonArray(listOf("question", "options").map(::JsonPrimitive)))
            put("additionalProperties", false)
        },
        capabilities = setOf(AgentToolCapability.USER_DECISION)
    )

    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
        check(allowed()) { "The GitHub conversation or profile changed; this decision is no longer active." }
        val scope = GitHubChatDecisions.workspaceKey(workspace)
        val question = arguments.getValue("question").jsonPrimitive.content.trim()
        val context = arguments["context"]?.jsonPrimitive?.content.orEmpty().trim()
        val options = (arguments.getValue("options") as JsonArray).map { item ->
            GitHubDecisionOption(
                item.jsonObject.getValue("label").jsonPrimitive.content.trim(),
                item.jsonObject["detail"]?.jsonPrimitive?.content.orEmpty().trim(),
                enterValue = item.jsonObject["enter_value"] == JsonPrimitive(true)
            )
        }
        val runId = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.ToolRunContext]?.runId
        val proposal = GitHubChatDecision("", chatId, sourceMessageId, profileUid, scope, question, context, options, arguments["recommended"]?.jsonPrimitive?.intOrNull, persistent, conversationIdentity = conversationIdentity, runId = runId, expectedHeadSha = workspace.commitSha)
        val selector = arguments["resolution"]?.let {
            require(it is JsonObject) { "Use a typed context selector." }
            it
        }
        var resolution = selector?.let { resolveContext(it) }
        if (resolution?.resolved == true) {
            check(allowed()) { "The GitHub conversation or profile changed while resolving its current context." }
            if (resolution.current()) return AgentToolResult(callId, ToolResultContent.Json(resolution.receipt), isError = false, dispatched = false, sharedResult = true)
            resolution = GitHubDecisionResolution(
                JsonObject(resolution.receipt + mapOf("status" to JsonPrimitive("EXISTING_CONTEXT_INSUFFICIENT"), "reason_code" to JsonPrimitive("CONTEXT_OR_AUTHORITY_CHANGED"))),
                { false }
            )
        }
        // A saved answer resumes only for its original task/profile/workspace
        // and exact source revision. A later head creates a separate question.
        val identity = Json.encodeToString(GitHubChatDecision.serializer(), proposal.copy(persistent = false, runId = null))
        val selectorIdentity = selector?.let { "\u0000" + it.toString() + "\u0000" + workspace.commitSha }.orEmpty()
        val currentId = GitHubRepositoryStateStore.digest(identity + selectorIdentity)
        // Old versions omitted HEAD from the digest but retained it in the
        // protected record. Reuse that exact pending action only at the same head.
        val legacyIdentity = Json.encodeToString(GitHubChatDecision.serializer(), proposal.copy(persistent = false, runId = null, expectedHeadSha = null))
        val legacyId = GitHubRepositoryStateStore.digest(legacyIdentity + selectorIdentity)
        decisions.load()
        val id = legacyId.takeIf { previous -> decisions.decisions.value.any { it.id == previous && it.expectedHeadSha == workspace.commitSha } } ?: currentId
        // A failed typed authority probe cannot fall through to a suggested
        // permission answer. The ordinary approval owner still owns execution.
        val answer = decisions.request(proposal.copy(id = id), useSuggestion = selector == null && useSuggestion(), waitForAnswer = false, offered = offered)
        if (answer.answer == null) {
            return AgentToolResult(
                callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("status", PENDING)
                        put("choice_prompt_id", answer.id)
                        put("message", "The question is saved and awaits an answer.")
                        resolution?.receipt?.let { put("resolution_evidence", it) }
                    }
                ),
                isError = true,
                dispatched = false,
                sharedResult = true,
                errorCode = PENDING
            )
        }
        check(allowed()) { "The GitHub conversation or profile changed while waiting. The choice is saved; no new action is authorized." }
        decisions.delivered(id)
        return AgentToolResult(
            callId,
            ToolResultContent.Json(
                buildJsonObject {
                    put("question", question)
                    put("user_answer", requireNotNull(answer.answer))
                    if (answer.automatic) put("answer_source", "USER_ENABLED_SUGGESTION")
                    put("cancelled", answer.cancelled)
                    answer.expectedHeadSha?.let { put("expected_head_sha", it) }
                    put("revalidate_branch_before_write", true)
                    put("instruction", if (answer.cancelled) "Stop tool work and summarize retained results." else "Apply this user choice to the current task. Continue independent work and ask the next consequential design question when evidence is ready. This answer is not write approval.")
                }
            ),
            isError = answer.cancelled,
            dispatched = false,
            sharedResult = true,
            errorCode = if (answer.cancelled) "GITHUB_USER_STOP" else null
        )
    }

    companion object {
        const val NAME = "github_decide"
        const val PENDING = "GITHUB_CHOICE_PENDING"
    }
}
