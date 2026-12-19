package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Safe local decision provenance. Arguments stay private; the digest binds their exact normalized shape. */
internal object GitHubProposalRefusal {
    enum class Reason { INTERNAL_TOOL_EXECUTOR, UNADVERTISED_TOOL, INVALID_ARGUMENTS, MIXED_CURSOR_ARGUMENTS, NON_READ_OPERATION, BRANCH_SELECTION, REMOTE_INDEX_MUTATION, UNEXPECTED_TOOL_RESULT }
    private val actions = setOf("status", "checks", "run", "runs", "jobs", "job", "logs", "failure", "read", "search", "context", "inspect", "list", "discover", "create", "update", "delete", "merge", "commit", "push", "publish", "build_index", "select_branch", "create_branch", "approve", "cancel", "rerun", "workflows")

    fun failure(reason: Reason, call: ProviderEvent.ToolCall? = null, invocationId: String? = null): ProviderEvent.Failed {
        val arguments = call?.let { normalizedDigest(it.arguments) }
        return ProviderEvent.Failed(
            "The proposed operation was refused by the read-only evidence recovery policy. Retained observations remain available for a partial answer.",
            errorCode = "GITHUB_OPERATION_BLOCKED",
            taskOutcome = "PARTIAL",
            failureDetails = buildJsonObject {
                put("schema", "github.proposal-refusal.v1")
                put("failure_origin", "APPLICATION")
                put("failure_domain", "TOOL_ADMISSION")
                put("failed_stage", "tool_admission")
                put("policy_decision", "READ_ONLY_EVIDENCE_RECOVERY")
                put("refusal_reason", reason.name)
                put("dispatched", if (reason == Reason.UNEXPECTED_TOOL_RESULT) JsonNull else JsonPrimitive(false))
                if (reason == Reason.UNEXPECTED_TOOL_RESULT) put("requires_reconciliation", true)
                put("provider_failure", false)
                put("executor_owner", "CLIENT_GITHUB_VERIFICATION")
                put("next_action", if (reason == Reason.UNEXPECTED_TOOL_RESULT) "RECONCILE_UNEXPECTED_TOOL_RESULT" else "PUBLISH_RETAINED_EVIDENCE")
                put("user_input_required", false)
                put("request_replay_allowed", false)
                invocationId?.takeIf { it.length in 1..128 && it.all { character -> character.isLetterOrDigit() || character in "-_:." } }?.let { put("originating_invocation_id", it) }
                call?.let {
                    val family = it.name.takeIf { name -> name.length <= 256 }?.githubOperationFamily()
                    put("proposed_tool", family.takeIf { value -> value in setOf("github", "github_ci", "github_context", "github_pr", "github_read", "github_search", "github_issue", "github_release", "github_repository", "repository_graph", "repository_workspace", GitHubAuthorizedCatalog.TOOL) } ?: "UNADVERTISED_TOOL")
                    if (it.name.length <= 256) put("proposed_tool_sha256", GitHubEvidenceBook.digest(it.name)) else put("proposed_tool_identity", "NAME_LIMIT_EXCEEDED")
                    (it.arguments["action"] as? JsonPrimitive)?.contentOrNull?.takeIf { action -> action.length <= 64 && action in actions }?.let { action -> put("proposed_action", action) }
                    if ("view_cursor" in it.arguments) put("proposed_action", "SAVED_VIEW_READ")
                    if (it.callId.length <= 256) put("proposal_call_sha256", GitHubEvidenceBook.digest(it.callId)) else put("proposal_call_identity", "ID_LIMIT_EXCEEDED")
                    arguments?.let { identity ->
                        put("normalized_arguments_state", identity.state)
                        identity.digest?.let { hash ->
                            put("normalized_arguments_sha256", hash)
                            put("normalized_arguments_reference", "sha256:$hash")
                        }
                    }
                }
            }
        )
    }

    private data class ArgumentIdentity(val state: String, val digest: String? = null)
    private class Capacity(val reason: String) : RuntimeException(null, null, false, false)

    /** Reject excessive shape before sorting, recursive rendering or hashing. */
    private fun normalizedDigest(value: JsonObject): ArgumentIdentity {
        var nodes = 0
        var characters = 0
        fun charge(text: String) {
            if (text.length > 16_384 - characters) throw Capacity("CHARACTER_LIMIT_EXCEEDED")
            characters += text.length
        }
        fun normalize(value: JsonElement, depth: Int): JsonElement {
            if (depth > 16) throw Capacity("DEPTH_LIMIT_EXCEEDED")
            if (++nodes > 1024) throw Capacity("NODE_LIMIT_EXCEEDED")
            return when (value) {
                is JsonObject -> {
                    if (value.size > 256) throw Capacity("FIELD_LIMIT_EXCEEDED")
                    value.keys.forEach(::charge)
                    JsonObject(value.toSortedMap().mapValues { normalize(it.value, depth + 1) })
                }
                is JsonArray -> {
                    if (value.size > 256) throw Capacity("ARRAY_LIMIT_EXCEEDED")
                    JsonArray(value.map { normalize(it, depth + 1) })
                }
                is JsonPrimitive -> {
                    charge(value.content)
                    value
                }
            }
        }
        return try {
            val normalized = normalize(value, 0)
            if (dev.chungjungsoo.gptmobile.data.agent.ReplayJsonBytes.countUpTo(normalized, 32_768) > 32_768) {
                ArgumentIdentity("BYTE_LIMIT_EXCEEDED")
            } else {
                ArgumentIdentity("AVAILABLE", GitHubEvidenceBook.digest(normalized.toString()))
            }
        } catch (limit: Capacity) {
            ArgumentIdentity(limit.reason)
        }
    }
}
