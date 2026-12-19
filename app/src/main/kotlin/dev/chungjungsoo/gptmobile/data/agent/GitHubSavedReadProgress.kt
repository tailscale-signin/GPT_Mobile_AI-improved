package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Delivered intervals survive replay eviction; restored checkpoints reconstruct the same state. */
internal class GitHubSavedReadProgress {
    data class Cursor(val value: String, val view: String, val offset: Int, val bytes: Int)
    private data class ReadView(val sourceIdentity: String? = null, val intervals: MutableList<IntRange> = mutableListOf(), val continuations: MutableMap<String, JsonObject> = linkedMapOf(), val deliveredCalls: MutableMap<String, MutableSet<String>> = linkedMapOf())
    private data class DeliveredInterval(val start: Int, val end: Int, val sourceIdentity: String?)
    private val views = linkedMapOf<Pair<String, String>, ReadView>()

    fun observe(exchanges: List<AgentToolExchange>, deliveredResultDigests: Map<String, String>, cache: ToolExchangeCompactor.RenderCache? = null) {
        for (exchange in exchanges) {
            for (result in exchange.results) {
                // A delivered projection is not necessarily the original page.
                // Use the same completeness guard as the replay consumption ledger.
                if (result.errorCode != null || ToolResultDeliveryProof.incompleteProjection(result.content)) continue
                if (!ToolResultDeliveryProof.matches(result, deliveredResultDigests, cache)) continue
                val issuer = exchange.calls.singleOrNull { it.callId == result.callId } ?: continue
                if (GitHubOperationTool.operationName(issuer.name) == null) continue
                val body = GitHubReplayRecovery.envelope(result.content) ?: continue
                if (body["schema"] != JsonPrimitive("github.operation.v1") || body["page_capacity_exceeded"] == JsonPrimitive(true) || body["replay_compacted"] == JsonPrimitive(true) || body["observationTruncated"] == JsonPrimitive(true)) continue
                val interval = deliveredInterval(body, result) ?: continue
                val (start, end) = interval
                val recovery = body["recovery_call"] as? JsonObject ?: continue
                val current = recipeCursor(recovery, issuer.name) ?: continue
                if (current.offset != start) continue
                val requested = cursor(issuer.arguments)
                if (requested != null && (requested.view != current.view || requested.offset != start)) continue
                val key = issuer.name to current.view
                val view = views.getOrPut(key) { ReadView(interval.sourceIdentity) }
                if (view.sourceIdentity != interval.sourceIdentity) continue
                val calls = view.deliveredCalls.getOrPut(requested?.value ?: current.value) { linkedSetOf() }
                if (calls.size < 2) calls.add(result.callId)
                while (view.deliveredCalls.size > 256) view.deliveredCalls.remove(view.deliveredCalls.keys.first())
                val intervals = (view.intervals + listOf(start until end)).sortedBy { it.first }
                view.intervals.clear()
                for (interval in intervals) {
                    val last = view.intervals.lastOrNull()
                    if (last != null && interval.first.toLong() <= last.last.toLong() + 1) {
                        view.intervals[view.intervals.lastIndex] = last.first..maxOf(last.last, interval.last)
                    } else {
                        view.intervals += interval
                    }
                }
                val recipes = listOfNotNull(body["continuation_call"] as? JsonObject) +
                    (body["continuation_options"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                for (recipe in recipes) {
                    val next = recipeCursor(recipe, issuer.name) ?: continue
                    if (next.view == current.view && next.offset == end) view.continuations[next.value] = recipe.getValue("arguments") as JsonObject
                }
                // Losing old planning metadata only disables an optimization. It
                // never grants a cursor or forgets an execution/replay safeguard.
                while (view.continuations.size > 256) view.continuations.remove(view.continuations.keys.first())
                if (view.intervals.size > 256) view.intervals.removeAt(0)
                while (views.size > 64) views.remove(views.keys.first())
            }
        }
    }

    /** A displayed prefix cannot acknowledge the omitted suffix of a native source page. */
    private fun deliveredInterval(body: JsonObject, result: AgentToolResult): DeliveredInterval? {
        fun number(key: String) = (body[key] as? JsonPrimitive)?.intOrNull
        if (body["source_page"] == JsonPrimitive(true)) {
            if (body["operation"] != JsonPrimitive("github_read") || body["source_view_unit"] != JsonPrimitive("UTF16_WITH_RANGE_SEPARATORS")) return null
            val start = number("source_view_offset") ?: return null
            val end = number("source_view_end") ?: return null
            val total = number("source_view_total") ?: return null
            if (start < dev.chungjungsoo.gptmobile.data.agent.tool.GitHubSourcePages.FIRST || end <= start || end > total) return null
            if (body["local_page_complete"] != JsonPrimitive(end == total)) return null
            val revision = (body["commit_sha"] as? JsonPrimitive)?.content?.takeIf { it.matches(Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")) } ?: return null
            val source = (result.executionReceipt?.get("saved_view_source_sha256") as? JsonPrimitive)?.content?.takeIf(ToolResultDeliveryProof::valid) ?: return null
            val rows = (body["items"] as? JsonArray)?.takeIf { it.size in 1..8 } ?: return null
            var delivered = 0L
            for (item in rows) {
                val row = item as? JsonObject ?: return null
                val content = (row["content"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
                if ((row["path"] as? JsonPrimitive)?.content.isNullOrBlank() ||
                    (row["sha"] as? JsonPrimitive)?.content?.matches(Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")) != true ||
                    ((row["range_offset"] as? JsonPrimitive)?.intOrNull ?: -1) < 0 ||
                    row["range_end"] !in setOf(JsonPrimitive(true), JsonPrimitive(false))
                ) {
                    return null
                }
                delivered += content.length.toLong() + if (row["range_end"] == JsonPrimitive(true)) 1 else 0
            }
            if (delivered != end.toLong() - start) return null
            return DeliveredInterval(start, end, "$revision:$source")
        }
        if (body["fragments"] !is JsonArray) return null
        val start = number("fragment_offset") ?: return null
        val end = number("fragment_end") ?: return null
        val total = number("total_fragments") ?: return null
        val receipt = result.executionReceipt
        val identity = listOfNotNull(receipt?.get("saved_view_scope_hash"), receipt?.get("saved_view_source_sha256"), receipt?.get("saved_view_evidence_kind")).takeIf { it.isNotEmpty() }?.joinToString("|")
        return DeliveredInterval(start, end, identity).takeIf { start >= 0 && end > start && end <= total }
    }

    fun advance(call: ProviderEvent.ToolCall, tool: AgentToolDefinition?, repairRepeatedProviderRead: Boolean = false): ProviderEvent.ToolCall {
        // A proven delivery is enough to skip an accidental replay. Explicit user
        // rereads and failed-delivery recovery keep their own recorded reason.
        if (tool == null || tool.name != call.name || GitHubOperationTool.operationName(call.name) == null) return call
        val requested = cursor(call.arguments) ?: return call
        val view = views[call.name to requested.view] ?: return call
        if (call.callId.startsWith("saved-result-consume-restore-")) return call.copy(localReadReason = "FAILED_DELIVERY")
        if (call.callId.startsWith("saved-result-consume-resize-")) return call.copy(localReadReason = "CHANGED_REPRESENTATION")
        if (!call.callId.startsWith("saved-result-consume-") && !repairRepeatedProviderRead) return call.copy(localReadReason = "EXPLICIT_REREAD")
        val covered = view.intervals.firstOrNull { requested.offset in it } ?: return call
        if (covered.last == Int.MAX_VALUE) return call
        val nextOffset = covered.last + 1
        val next = view.continuations.values.mapNotNull { arguments -> cursor(arguments)?.let { it to arguments } }
            .filter { (cursor, _) -> cursor.offset == nextOffset && cursor.bytes <= requested.bytes }
            .maxByOrNull { it.first.bytes }?.second ?: return call.copy(localReadReason = "ALREADY_DELIVERED_RANGE")
        if (ToolArgumentValidator.errors(next, tool.inputSchema).isNotEmpty() || !GitHubAuthorizationBoundary.isReplayableRead(call.name, next)) return call
        return call.copy(arguments = next, localReadReason = "ADVANCED_DELIVERED_RANGE")
    }

    companion object {
        fun recipeCursor(recipe: JsonObject, name: String): Cursor? {
            if (recipe["tool"] != JsonPrimitive(name)) return null
            return (recipe["arguments"] as? JsonObject)?.let(::cursor)
        }

        fun cursor(arguments: JsonObject): Cursor? {
            if (arguments.keys != setOf("view_cursor")) return null
            val value = (arguments["view_cursor"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            return cursor(value)
        }

        fun cursor(value: String): Cursor? {
            val parts = value.split(':')
            if (parts.size != 3 || parts[0].isBlank()) return null
            val offset = parts[1].toIntOrNull()?.takeIf { it >= 0 } ?: return null
            val bytes = parts[2].toIntOrNull()?.takeIf { it in 1024..8192 } ?: return null
            return Cursor(value, parts[0], offset, bytes)
        }
    }
}
