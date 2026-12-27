package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A byte limit changes a page's rendering, but cannot create an unread suffix after the last fragment. */
internal object GitHubDeliveredPage {
    fun reuse(
        request: ProviderEvent.ToolCall,
        exchanges: List<AgentToolExchange>,
        delivered: Map<String, String>
    ): AgentToolResult? {
        if (request.localReadReason != "ALREADY_DELIVERED_RANGE" || delivered.isEmpty()) return null
        val wanted = GitHubSavedReadProgress.cursor(request.arguments) ?: return null
        if (!GitHubAuthorizationBoundary.isReplayableRead(request.name, request.arguments)) return null
        for (exchange in exchanges.asReversed()) {
            for (call in exchange.calls) {
                if (call.name != request.name || call.callId !in delivered) continue
                val cursor = GitHubSavedReadProgress.cursor(call.arguments) ?: continue
                if (cursor.view != wanted.view || cursor.offset != wanted.offset || cursor.bytes <= wanted.bytes) continue
                if (exchange.calls.count { it.callId == call.callId } != 1) return null
                val result = exchange.results.singleOrNull { it.callId == call.callId } ?: return null
                if (ToolResultDeliveryProof.incompleteProjection(result.content) || !ToolResultDeliveryProof.matches(result, delivered)) return null
                val page = GitHubSavedEvidence.page(call, result) ?: return null
                if (page.range.end != page.range.total || page.range != GitHubSavedPageRange.fromReceipt(result.executionReceipt)) return null
                val recipes = listOfNotNull(page.body["recovery_call"] as? JsonObject) +
                    (page.body["recovery_options"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                if (recipes.none { GitHubSavedReadProgress.recipeCursor(it, request.name) == wanted }) return null

                // A shared reference cannot carry the older invocation's cursor hash,
                // native receipt, tool authority or a new chain of recovery recipes.
                return AgentToolResult(
                    request.callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("schema", "github.repeat.v1")
                            put("operation", page.body.getValue("operation"))
                            put("status", "OBSERVATION_REUSED")
                            put("previous_call_id", call.callId)
                            put("source_projection_delivered", true)
                            put("covered_range", page.range.receipt())
                            put("source_result_sha256", page.source)
                            put("message", "This saved page was delivered through its end. Use the prior observation for this range. Other pages and remote checks retain their own status.")
                        }
                    ),
                    isError = false,
                    dispatched = false,
                    sharedResult = true,
                    executionReceipt = buildJsonObject { put("source_observation_call_id", call.callId) }
                )
            }
        }
        return null
    }
}
