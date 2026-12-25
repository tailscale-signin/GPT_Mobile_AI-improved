package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The last answer of each GitHub read in this response.
 *
 * Older results leave the model's context to make room. The count of repeated reads stays, so the model could ask for
 * an answer it no longer sees and only be told that it asked too often. This memory gives that answer back. It never
 * replaces a read that would still be allowed, and it is gone with the response.
 */
internal class AnsweredReadMemory(private val maximumCharacters: Int = 256 * 1024) {
    private data class Answer(val call: ProviderEvent.ToolCall, val result: AgentToolResult, val characters: Int)

    private val answers = LinkedHashMap<String, Answer>()
    private var characters = 0

    @Synchronized
    fun observe(call: ProviderEvent.ToolCall, result: AgentToolResult) {
        if (GitHubOperationTool.operationName(call.name) == null || result.callId != call.callId) return
        // A write changes what earlier reads said about the repository.
        if (!GitHubAuthorizationBoundary.isReplayableRead(call.name, call.arguments)) {
            if (result.dispatched) {
                answers.clear()
                characters = 0
            }
            return
        }
        if (result.isError || !result.dispatched || result.sharedResult) return
        val body = GitHubReplayRecovery.envelope(result.content) ?: return
        val size = body.toString().length
        if (size > maximumCharacters / 4) return
        val key = toolRepeatKey(call)
        answers.remove(key)?.let { characters -= it.characters }
        answers[key] = Answer(call, result, size)
        characters += size
        val oldest = answers.entries.iterator()
        while (characters > maximumCharacters && oldest.hasNext()) {
            characters -= oldest.next().value.characters
            oldest.remove()
        }
    }

    /**
     * The saved answer for a repeated read. Null when the model already has it: the result is part of [exchanges] and
     * the last request provably carried it unshortened. A compacted result keeps its call ID but not its answer.
     */
    @Synchronized
    fun restore(call: ProviderEvent.ToolCall, exchanges: List<AgentToolExchange>, deliveredResultDigests: Map<String, String> = emptyMap()): AgentToolResult? {
        val key = toolRepeatKey(call)
        val answer = answers[key] ?: return null
        val visible = exchanges.any { exchange -> exchange.results.any { it.callId == answer.call.callId && !it.isError && intact(it) && ToolResultDeliveryProof.matches(it, deliveredResultDigests) } }
        if (visible) return null
        val body = GitHubReplayRecovery.envelope(answer.result.content) ?: return null
        val details = buildJsonObject {
            put("answer_restored", true)
            (body["data"] as? JsonObject)?.takeIf { it.toString().length <= MAX_RESTORED_CHARACTERS }?.let { put("data", it) }
        }
        return GitHubReplayRecovery.reusedObservation(call, answer.result, MESSAGE, details = details)
            .let { it.copy(executionReceipt = JsonObject(it.executionReceipt.orEmpty() + ("answer_restored" to JsonPrimitive(true)))) }
    }

    /** Without room, a result is first shortened and then replaced by one line of text. Neither carries the answer. */
    private fun intact(result: AgentToolResult): Boolean {
        val body = GitHubReplayRecovery.envelope(result.content) ?: return false
        return body["replay_compacted"] != JsonPrimitive(true) && body["observationTruncated"] != JsonPrimitive(true)
    }

    companion object {
        const val MAX_RESTORED_CHARACTERS = 6_000
        const val MESSAGE = "This exact read was already answered in this response. Its saved answer is included here. Use it and continue with the next open step; asking again returns the same answer."
    }
}
