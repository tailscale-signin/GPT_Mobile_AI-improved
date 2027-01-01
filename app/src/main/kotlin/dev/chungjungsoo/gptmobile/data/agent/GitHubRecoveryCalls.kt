package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Route only exact, retained read recipes through the ordinary authorization/budget path. */
internal object GitHubRecoveryCalls {
    private val keys = setOf("continuation_call", "correction_call", "recovery_call", "source_recovery_call", "source_read_call")

    fun repairSourceRead(call: ProviderEvent.ToolCall, tool: AgentTool?): ProviderEvent.ToolCall {
        val operation = call.name.githubOperationFamily()
        if (tool == null) return call
        if (operation == "github_pr") {
            // Ordinary PR context allows paging. The pinned inventory has its own
            // frontier, so its action-specific check must precede the schema fast path.
            val definition = tool.definition.takeIf { it.name == call.name } ?: return call
            val corrected = ToolArgumentValidator.pinnedInventoryRead(definition, call.arguments) ?: return call
            return call.copy(arguments = corrected)
        }
        if (operation !in setOf("github_read", "github_search", "github_ci")) return call
        val schema = tool.definition.inputSchema
        // A custom or aliased tool may accept a different read contract. Its declared
        // schema owns admission and its valid invocation must survive replay verbatim.
        if (ToolArgumentValidator.errors(call.arguments, schema).isEmpty()) return call
        val modeAlias = if (operation == "github_search") {
            ToolArgumentValidator.searchModeActionCorrection(call.arguments, schema)
        } else {
            null
        }
        val corrected = modeAlias ?: when (operation) {
            "github_read" -> ToolArgumentValidator.boundedReadCorrection(operation, call.arguments, proposeFiniteIntersection = false)
            "github_ci" -> {
                if (call.arguments["action"] != JsonPrimitive("runs") ||
                    call.arguments.keys.any { it in setOf("view_cursor", "index_cursor", "inventory_cursor", "search_id", "evidence_id") }
                ) {
                    return call
                }
                val field = ((schema["properties"] as? JsonObject)?.get("per_page") as? JsonObject)
                val supplied = (call.arguments["per_page"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                val size = supplied?.takeIf { it.length in 1..3 && it.all { ch -> ch in '0'..'9' } }?.toIntOrNull()
                if (field?.get("type") != JsonPrimitive("integer") || size == null || size !in 1..100) return call
                JsonObject(call.arguments + ("per_page" to JsonPrimitive(size)))
            }
            "github_search" -> {
                // Repair only schema-bounded options on the first page. An explicit
                // index_cursor=0 is the beginning of a search, not an issued
                // continuation. Preserve it; never rewrite an advanced cursor,
                // opaque search ID or saved-view selector.
                val query = (call.arguments["query"] as? JsonPrimitive)
                    ?.takeIf { it.isString }?.content
                val declared = (schema["properties"] as? JsonObject).orEmpty()
                val unsupportedPresentation = setOf("per_page", "response_detail")
                    .filter { it in call.arguments && it !in declared }.toSet()
                val blobRules = declared["max_new_blobs"] as? JsonObject
                val requestedBlobs = (call.arguments["max_new_blobs"] as? JsonPrimitive)
                    ?.takeUnless { it.isString }?.intOrNull
                val minBlobs = (blobRules?.get("minimum") as? JsonPrimitive)?.intOrNull
                val maxBlobs = (blobRules?.get("maximum") as? JsonPrimitive)?.intOrNull
                val correctedBlobs =
                    if (
                        requestedBlobs != null &&
                        minBlobs != null &&
                        maxBlobs != null &&
                        minBlobs <= maxBlobs
                    ) {
                        requestedBlobs.coerceIn(minBlobs, maxBlobs)
                    } else {
                        null
                    }
                if (
                    query.isNullOrBlank() ||
                    query.length > 200 ||
                    call.arguments.keys.any { it in setOf("view_cursor", "search_id") } ||
                    call.arguments["index_cursor"] !in setOf(null, JsonPrimitive(0)) ||
                    call.arguments["page"] !in setOf(null, JsonPrimitive(1)) ||
                    (unsupportedPresentation.isEmpty() && (correctedBlobs == null || correctedBlobs == requestedBlobs))
                ) {
                    null
                } else {
                    val withoutPresentation = call.arguments - unsupportedPresentation
                    JsonObject(
                        if (correctedBlobs != null && correctedBlobs != requestedBlobs) {
                            withoutPresentation + ("max_new_blobs" to JsonPrimitive(correctedBlobs))
                        } else {
                            withoutPresentation
                        }
                    )
                }
            }
            else -> null
        } ?: return call
        if (ToolArgumentValidator.errors(corrected, schema).isNotEmpty() ||
            dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationArguments.errors(operation, corrected).isNotEmpty() ||
            !GitHubAuthorizationBoundary.isReplayableRead(call.name, corrected)
        ) {
            return call
        }
        return call.copy(arguments = corrected)
    }

    fun resolve(call: ProviderEvent.ToolCall, exchanges: List<AgentToolExchange>, tools: Map<String, AgentTool>): ProviderEvent.ToolCall {
        val sourceSelector = ToolArgumentValidator.jobsReadWithoutCursor(call.name, call.arguments)
            ?: call.arguments.takeIf {
                call.name.githubOperationFamily() == "github_ci" &&
                    it.keys == setOf("action", "view_cursor") &&
                    it["action"] == JsonPrimitive("logs") &&
                    (it["view_cursor"] as? JsonPrimitive)?.isString == true
            }?.let { JsonObject(it - "view_cursor") }
            ?: savedReadWithoutCursor(call)
        if (sourceSelector != null) {
            val tool = tools[call.name] ?: return call
            val schema = tool.definition.inputSchema
            if (ToolArgumentValidator.errors(call.arguments, schema).isEmpty()) return call
            val page = JsonObject(call.arguments.filterKeys { it == "view_cursor" })
            if (ToolArgumentValidator.errors(page, schema).isNotEmpty() || !GitHubAuthorizationBoundary.isReplayableRead(call.name, page)) return call
            val cursor = page.getValue("view_cursor") as JsonPrimitive
            val viewId = JsonPrimitive(cursor.content.substringBefore(':'))
            // The source receipt binds the view to its read operation. A later page of that same view
            // can supply the exact issued cursor, even after the provider replay was compacted.
            var sourceMatches = false
            var cursorIssued = false
            for (exchange in exchanges.asReversed()) {
                for (result in exchange.results) {
                    val receipt = result.executionReceipt ?: continue
                    if (result.isError || receipt["saved_view_id"] != viewId) continue
                    val issuer = exchange.calls.firstOrNull { it.callId == result.callId && it.name == call.name } ?: continue
                    if ("view_cursor" !in issuer.arguments && sourceSelector.all { (key, value) -> issuer.arguments[key] == value }) sourceMatches = true
                    if (cursor in (receipt["saved_view_cursor_ids"] as? JsonArray).orEmpty()) cursorIssued = true
                    if (sourceMatches && cursorIssued) return call.copy(arguments = page)
                }
            }
            return call
        }
        exactIssueContinuation(call, exchanges)?.let { arguments ->
            val tool = tools[call.name] ?: return call
            if (GitHubAuthorizationBoundary.isReplayableRead(call.name, arguments) && ToolArgumentValidator.errors(arguments, tool.definition.inputSchema).isEmpty()) {
                return call.copy(arguments = arguments)
            }
        }
        val envelope = call.arguments.takeIf { it.size == 1 }?.entries?.singleOrNull()
            ?.takeIf { it.key in keys }?.value as? JsonObject
        val recipes = exchanges.asReversed().asSequence().flatMap { exchange ->
            exchange.results.asReversed().asSequence().mapNotNull { GitHubReplayRecovery.envelope(it.content) }
        }.flatMap { result ->
            sequenceOf(result, result["data"] as? JsonObject).filterNotNull()
                .flatMap { source -> keys.asSequence().mapNotNull { source[it] as? JsonObject } }
        }
        val candidate = if (envelope != null) {
            recipes.firstOrNull { it == envelope }
        } else if (call.arguments.keys == setOf("view_cursor")) {
            recipes.firstOrNull { it["arguments"] == call.arguments }
        } else {
            null
        }
        val recipe = candidate ?: return call
        val name = (recipe["tool"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return call
        val arguments = recipe["arguments"] as? JsonObject ?: return call
        val tool = tools[name] ?: return call
        if (!GitHubAuthorizationBoundary.isReplayableRead(name, arguments) || ToolArgumentValidator.errors(arguments, tool.definition.inputSchema).isNotEmpty()) return call
        return call.copy(name = name, arguments = arguments)
    }

    private fun savedReadWithoutCursor(call: ProviderEvent.ToolCall): JsonObject? {
        if ((call.arguments["view_cursor"] as? JsonPrimitive)?.isString != true || call.arguments.size < 2) return null
        val selector = JsonObject(call.arguments - "view_cursor")
        // This only selects a candidate. resolve still requires the same tool/connection,
        // matching source arguments and an exact cursor issued by that source's view.
        return selector.takeIf { GitHubAuthorizationBoundary.isReplayableRead(call.name, it) }
    }

    /** Fill only the omitted opaque cursor of one exact issued recipe; never invent a page. */
    private fun exactIssueContinuation(call: ProviderEvent.ToolCall, exchanges: List<AgentToolExchange>): JsonObject? {
        if (call.name.githubOperationFamily() != "github_issue" ||
            call.arguments["action"] != JsonPrimitive("list") ||
            "after" in call.arguments ||
            "view_cursor" in call.arguments ||
            (call.arguments["page"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.let { it > 1 } != true
        ) {
            return null
        }
        return exchanges.asReversed().asSequence().flatMap { exchange ->
            exchange.results.asReversed().asSequence().filterNot { it.isError }.mapNotNull { result ->
                val issuer = exchange.calls.firstOrNull { it.callId == result.callId && it.name == call.name }
                    ?: return@mapNotNull null
                if (!GitHubAuthorizationBoundary.isReplayableRead(issuer.name, issuer.arguments)) return@mapNotNull null
                GitHubReplayRecovery.envelope(result.content)?.get("continuation_call") as? JsonObject
            }
        }
            .filter { it["tool"] == JsonPrimitive(call.name) }
            .mapNotNull { it["arguments"] as? JsonObject }
            .filter { recipe ->
                (recipe["after"] as? JsonPrimitive)?.let { it.isString && it.content.isNotBlank() } == true &&
                    JsonObject(recipe - "after") == call.arguments
            }
            .distinct().take(2).toList().singleOrNull()
    }
}
