package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Tells an answer from a plan when the model replies without a tool call.
 *
 * The app reads the obvious evidence itself before it asks the model: the workflow run, its jobs, logs and
 * source for a CI diagnosis. The model can then answer at once. That reply was taken for a plan, because no
 * tool call followed it, and a second model call was spent on "resuming" the finished task. When that call
 * also answered in prose, both answers were dropped and the person saw only a list of receipts.
 */
internal object GitHubFinishedAnswer {
    /** Shorter prose over saved receipts is usually an announcement, such as "I will check the logs next". */
    private const val MIN_CHARACTERS = 240

    /** The model had successful results of this run in front of it when it replied. */
    fun readInThisRun(exchanges: List<AgentToolExchange>, receipts: Map<String, JsonObject>): Boolean {
        val read = receipts.values.filter(::usable).mapNotNullTo(hashSetOf()) { it["call_id"] as? JsonPrimitive }
        return read.isNotEmpty() && exchanges.any { exchange -> exchange.calls.any { JsonPrimitive(it.callId) in read } }
    }

    /** The first draft wins a tie, because it went through the selected review. */
    fun select(drafts: List<String>, receipts: Map<String, JsonObject>): String? {
        if (!GitHubAnswerPresentation.canShowDraft(receipts.values)) return null
        return drafts.filter { it.trim().length >= MIN_CHARACTERS }.maxByOrNull { it.trim().length }
    }

    private fun usable(receipt: JsonObject): Boolean =
        receipt["trusted"] == JsonPrimitive(true) &&
            receipt["success"] == JsonPrimitive(true) &&
            receipt["verification_eligible"] != JsonPrimitive(false)
}
