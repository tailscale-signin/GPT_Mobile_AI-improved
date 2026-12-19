package dev.chungjungsoo.gptmobile.data.github

import java.security.MessageDigest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Host-owned task identity. Question text, option labels and recommendations are absent. */
internal data class GitHubDecisionContext(
    val conversationIdentity: String,
    val chatId: Int,
    val sourceMessageId: Int,
    val profileUid: String,
    val connectionUid: String,
    val repository: String,
    val branch: String,
    val headSha: String,
    val requestSha256: String
) {
    fun valid(): Boolean = conversationIdentity.isNotBlank() &&
        chatId > 0 &&
        sourceMessageId > 0 &&
        profileUid.isNotBlank() &&
        connectionUid.isNotBlank() &&
        repository.contains('/') &&
        branch.isNotBlank() &&
        headSha.matches(Regex("[a-f0-9]{40}")) &&
        requestSha256.matches(Regex("[a-f0-9]{64}"))

    fun evidence(): JsonObject = buildJsonObject {
        put("conversation_identity_sha256", hash(conversationIdentity))
        put("chat_id", chatId)
        put("source_message_id", sourceMessageId)
        put("profile_uid", profileUid)
        put("connection_uid", connectionUid)
        put("repository", repository)
        put("branch", branch)
        put("head_sha", headSha)
        put("request_sha256", requestSha256)
    }

    companion object {
        fun hash(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }
    }
}

/** An observation of an existing grant, with its owner retaining the freshness check. */
internal data class GitHubRoutineAuthority(val evidence: JsonObject, val current: suspend () -> Boolean)

internal data class GitHubDecisionResolution(val receipt: JsonObject, val current: suspend () -> Boolean) {
    val resolved: Boolean get() = receipt["status"] == JsonPrimitive("RESOLVED_FROM_EXISTING_CONTEXT")
}

/** Resolve only typed facts. A model's preferred design is never treated as authority. */
internal object GitHubDecisionResolver {
    val kinds = setOf("CURRENT_REPOSITORY", "CURRENT_BRANCH", "CURRENT_REVISION", "EXISTING_TOOL_AUTHORITY")

    suspend fun resolve(
        selector: JsonObject,
        expected: GitHubDecisionContext,
        currentContext: suspend () -> GitHubDecisionContext?,
        authority: suspend (String, JsonObject) -> GitHubRoutineAuthority?
    ): GitHubDecisionResolution {
        val kind = (selector["kind"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        fun unresolved(reason: String) = GitHubDecisionResolution(
            buildJsonObject {
                put("schema", "github.decision-resolution.v1")
                put("status", "EXISTING_CONTEXT_INSUFFICIENT")
                put("reason_code", reason)
                put("authority_granted", false)
                put("execution_dispatched", false)
            },
            { false }
        )
        if (kind !in kinds || selector.keys != if (kind == "EXISTING_TOOL_AUTHORITY") setOf("kind", "tool", "arguments") else setOf("kind")) {
            return unresolved("UNSUPPORTED_CONTEXT_SELECTOR")
        }
        if (!expected.valid() || currentContext() != expected) return unresolved("TASK_CONTEXT_CHANGED")
        val proof = if (kind == "EXISTING_TOOL_AUTHORITY") {
            val tool = (selector["tool"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val arguments = selector["arguments"] as? JsonObject
            if (tool.isNullOrBlank() || tool.length > 128 || arguments == null || arguments.toString().encodeToByteArray().size > 64000) {
                return unresolved("INVALID_OPERATION_IDENTITY")
            }
            authority(tool, arguments) ?: return unresolved("EXISTING_AUTHORITY_UNAVAILABLE")
        } else {
            null
        }
        suspend fun stillCurrent(): Boolean = currentContext() == expected && (proof?.current?.invoke() != false) && currentContext() == expected
        if (!stillCurrent()) return unresolved("CONTEXT_OR_AUTHORITY_CHANGED")
        val receipt = buildJsonObject {
            put("schema", "github.decision-resolution.v1")
            put("status", "RESOLVED_FROM_EXISTING_CONTEXT")
            put("kind", kind)
            put("context", expected.evidence())
            put("source_observation", "ACCEPTED_WORKSPACE_BINDING")
            put("remote_head_refreshed", false)
            when (kind) {
                "CURRENT_REPOSITORY" -> put("value", expected.repository)
                "CURRENT_BRANCH" -> put("value", expected.branch)
                "CURRENT_REVISION" -> put("value", expected.headSha)
                else -> put("existing_authority", requireNotNull(proof).evidence)
            }
            put("authority_granted", false)
            put("execution_dispatched", false)
            put("instruction", "Use this accepted workspace fact to continue work already accepted. Its captured revision is not a fresh remote HEAD observation. Refresh mutable branch state before writes or current claims. This is not a new user answer or write approval; actual execution must recheck its source, permission and operation owners.")
        }
        return GitHubDecisionResolution(receipt, ::stillCurrent)
    }
}
