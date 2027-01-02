package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubResultViews
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubSourcePages
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Keep executable continuation arguments intact when replaying a large GitHub result. */
internal object GitHubReplayRecovery {
    internal const val OMITTED_SAVED_RESULT = "GitHub result omitted from replay: its continuation exceeds the available replay budget. Do not invent a cursor or repeat a mutation; inspect retained evidence or request a narrower immutable read."
    private const val SOURCE_RESTORE_PREFIX = "saved-result-consume-source-"

    // Reads that the app itself may add to one answer. Each spends run time that the model could use.
    private const val MAX_AUTOMATIC_REMOTE_READS = 32

    fun sourceRestoreCursor(callId: String): String? =
        callId.takeIf { it.startsWith(SOURCE_RESTORE_PREFIX) }?.removePrefix(SOURCE_RESTORE_PREFIX)?.let { GitHubSavedReadProgress.cursor(it)?.value }

    private data class CapacityRefusal(val page: String, val bytes: Int, val source: String, val scope: String, val recovery: JsonObject?, val options: List<JsonObject> = emptyList())

    /** Keep recovery allowance, native reads and delivery witnesses outside the evictable provider replay. */
    class State(calls: Collection<ProviderEvent.ToolCall> = emptyList(), results: Collection<AgentToolResult> = emptyList(), private val recoveryMemory: GitHubSavedPageRecoveryMemory? = null) {
        private data class VerifiedRead(
            val call: ProviderEvent.ToolCall,
            val page: String,
            val resultIdentity: JsonObject,
            val deliveryDigest: String?,
            val range: GitHubSavedPageRange?,
            val recoveryRecipes: List<JsonObject>,
            val continuationRecipes: List<JsonObject>
        )
        private val automaticCalls = mutableSetOf<String>()
        private val readPages = mutableMapOf<String, String>()
        private val verifiedReads = mutableMapOf<String, VerifiedRead>()
        private val acknowledgedPageDigests = mutableMapOf<String, String>()
        private val capacityRefusals = mutableMapOf<String, Pair<ProviderEvent.ToolCall, CapacityRefusal>>()
        private val selectedReads = linkedMapOf<String, Pair<String, JsonObject>>()
        private val remoteReads = mutableSetOf<String>()
        private val deliveredReads = GitHubSavedReadProgress()
        private val plannedResizes = linkedMapOf<String, Pair<ProviderEvent.ToolCall, GitHubSavedPageRecoveryMemory.Attempt>>()

        init {
            record(calls, results)
        }

        fun record(calls: Collection<ProviderEvent.ToolCall>, results: Collection<AgentToolResult>? = null, live: Boolean = false) {
            val completed = results?.groupBy { it.callId }
            calls.forEach { call ->
                if (call.callId.startsWith("saved-result-consume-") || call.callId.startsWith("remote-result-consume-")) automaticCalls += call.callId
                remoteReads += remoteKey(call.name, call.arguments)
                if (completed == null) {
                    if (capacityRefusals[call.callId]?.first?.let { it != call } == true) capacityRefusals.remove(call.callId)
                    if (verifiedReads[call.callId]?.call?.let { it != call } == true) {
                        verifiedReads.remove(call.callId)
                        readPages.remove(call.callId)
                    }
                    // Availability checks may plan the same call repeatedly. Only
                    // recording that exact selected invocation reserves its page.
                    if (selectedReads[call.callId] == (call.name to call.arguments)) {
                        GitHubSavedReadProgress.cursor(call.arguments)?.let { readPages.putIfAbsent(call.callId, pageKey(call.name, it.value)) }
                    }
                } else {
                    selectedReads.remove(call.callId)
                    val result = completed[call.callId]?.singleOrNull()
                    val capacity = result?.let { savedPageCapacityRefusal(call, it) }
                    if (capacity == null) {
                        capacityRefusals.remove(call.callId)
                    } else {
                        val previousCapacity = capacityRefusals[call.callId]?.takeIf {
                            it.first == call && it.second.copy(recovery = null, options = emptyList()) == capacity.copy(recovery = null, options = emptyList())
                        }?.second
                        capacityRefusals[call.callId] = call to capacity.copy(recovery = capacity.recovery ?: previousCapacity?.recovery, options = capacity.options.ifEmpty { previousCapacity?.options.orEmpty() })
                    }
                    val page = result?.let { savedPageKey(call, it) }
                    val previous = verifiedReads[call.callId]?.takeIf {
                        result != null && it.call == call && it.resultIdentity == savedResultIdentity(result) && ordinarySavedProjection(call, result)
                    }
                    // A refusal releases only this call's provisional reservation;
                    // another successful native read of the same page remains admitted.
                    when {
                        page != null -> {
                            readPages[call.callId] = page
                            val body = envelope(requireNotNull(result).content)
                            val completeBody = body?.get("schema") == JsonPrimitive("github.operation.v1") &&
                                body["replay_compacted"] != JsonPrimitive(true) &&
                                body["observationTruncated"] != JsonPrimitive(true)
                            // Runner control text may decorate a complete native page after
                            // its journal was committed. Never replace the native body witness
                            // with a presentation hash: that body cannot be acknowledged by
                            // the journal, even though its source/cursor are unchanged.
                            val nativeDigest = result.executionReceipt?.get("saved_view_body_sha256")
                            val nativeBytes = (result.executionReceipt?.get("saved_view_body_bytes") as? JsonPrimitive)?.intOrNull
                            val deliveryDigest = when {
                                nativeDigest != null -> (nativeDigest as? JsonPrimitive)?.takeIf { it.isString && ToolResultDeliveryProof.valid(it.content) }?.content
                                completeBody && (nativeBytes == null || ToolHandoffReceipt.payload(result.content).toByteArray().size == nativeBytes) -> ToolResultDeliveryProof.digest(result.content)
                                else -> previous?.deliveryDigest
                            }
                            val nativeBody = body?.takeIf { completeBody && deliveryDigest == ToolResultDeliveryProof.digest(result.content) }
                            val receiptRange = GitHubSavedPageRange.fromReceipt(result.executionReceipt)
                            val range = (
                                if (nativeBody != null) {
                                    GitHubSavedPageRange.fromPage(nativeBody)?.takeIf { receiptRange == null || receiptRange == it }
                                } else {
                                    receiptRange ?: previous?.range
                                }
                                )?.takeIf { it.start == GitHubSavedReadProgress.cursor((call.arguments["view_cursor"] as JsonPrimitive).content)?.offset }
                            fun recipes(kind: String) = (
                                listOfNotNull(result.executionReceipt?.get("saved_view_${kind}_call") as? JsonObject, nativeBody?.get("${kind}_call") as? JsonObject) +
                                    (result.executionReceipt?.get("saved_view_${kind}_options") as? JsonArray).orEmpty().filterIsInstance<JsonObject>() +
                                    (nativeBody?.get("${kind}_options") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                                ).distinct()
                            verifiedReads[call.callId] = VerifiedRead(
                                call,
                                page,
                                savedResultIdentity(result),
                                deliveryDigest,
                                range,
                                recipes("recovery").ifEmpty { previous?.recoveryRecipes.orEmpty() },
                                recipes("continuation").ifEmpty { previous?.continuationRecipes.orEmpty() }
                            )
                        }
                        previous != null -> readPages[call.callId] = previous.page
                        else -> {
                            readPages.remove(call.callId)
                            verifiedReads.remove(call.callId)
                        }
                    }
                }
            }
            if (live && completed != null) {
                calls.forEach { call ->
                    val plan = plannedResizes.remove(call.callId)?.takeIf { it.first == call }?.second ?: return@forEach
                    val result = completed[call.callId]?.singleOrNull() ?: return@forEach
                    val receipt = result.executionReceipt ?: return@forEach
                    val witness = plan.witness
                    if (result.dispatched ||
                        result.errorCode in ToolResultEnvelope.unknownOutcomeCodes ||
                        listOf("requires_reconciliation", "requiresReconciliation").any { receipt[it] == JsonPrimitive(true) } ||
                        (receipt["saved_view_source_sha256"] ?: receipt["saved_view_source_hash"]) != witness["source_sha256"] ||
                        receipt["saved_view_scope_hash"] != witness["scope_sha256"] ||
                        receipt["saved_view_cursor_hash"] != witness["cursor_sha256"] ||
                        receipt["saved_view_cursor_issued"] != JsonPrimitive(true)
                    ) {
                        return@forEach
                    }
                    if (result.isError) {
                        result.errorCode?.let { recoveryMemory?.captured(plan, null, it) }
                    } else {
                        val read = verifiedReads[call.callId] ?: return@forEach
                        recoveryMemory?.captured(plan, read.deliveryDigest, null)
                    }
                }
            }
        }

        fun exhausted() = automaticCalls.size >= 32
        fun hasRead(name: String, cursor: String) = pageKey(name, cursor) in readPages.values
        fun hasAttempt(callId: String) = callId in automaticCalls
        fun capacityRefused(name: String, cursor: String): Boolean {
            val parsed = GitHubSavedReadProgress.cursor(cursor) ?: return false
            val page = pageKey(name, cursor)
            return capacityRefusals.values.any { it.second.page == page && parsed.bytes <= it.second.bytes }
        }
        fun capacityRecoveries(): List<Pair<ProviderEvent.ToolCall, JsonObject>> = capacityRefusals.values.mapNotNull { (call, refusal) ->
            refusal.recovery?.let {
                call to buildJsonObject {
                    put("recovery_call", it)
                    if (refusal.options.isNotEmpty()) put("recovery_options", JsonArray(refusal.options))
                }
            }
        }
        fun select(call: ProviderEvent.ToolCall) {
            selectedReads[call.callId] = call.name to call.arguments
            while (selectedReads.size > 256) selectedReads.remove(selectedReads.keys.first())
        }
        fun hasRemoteRead(name: String, args: JsonObject) = remoteKey(name, args) in remoteReads
        fun observeDelivered(exchanges: List<AgentToolExchange>, deliveredResultDigests: Map<String, String>, cache: ToolExchangeCompactor.RenderCache? = null) {
            deliveredReads.observe(exchanges, deliveredResultDigests, cache)
            if (recoveryMemory != null) pendingSavedPageDeliveries(exchanges, deliveredResultDigests)
        }
        fun advanceSavedRead(call: ProviderEvent.ToolCall, tool: AgentToolDefinition?, repairRepeatedProviderRead: Boolean = false) = deliveredReads.advance(call, tool, repairRepeatedProviderRead)

        fun deliveryRefused(pending: Map<String, String?>, allowance: Int) {
            pending.forEach { (id, digest) ->
                val read = verifiedReads[id] ?: return@forEach
                if (digest != null && read.deliveryDigest == digest) recoveryMemory?.deliveryRefused(read.call, digest, allowance)
            }
        }

        /** Native admission and provider delivery are separate facts. Projections cannot replace the full-body witness. */
        fun pendingSavedPageDeliveries(exchanges: List<AgentToolExchange>, deliveredResultDigests: Map<String, String>): Map<String, String?> {
            exchanges.forEach { record(it.calls, it.results) }
            acknowledgedPageDigests.clear()
            acknowledgedPageDigests.putAll(deliveredResultDigests)
            val delivered = verifiedReads.filter { (id, read) -> read.deliveryDigest != null && deliveredResultDigests[id] == read.deliveryDigest }.values
            delivered.forEach { read ->
                val identity = immutablePageIdentity(read) ?: return@forEach
                recoveryMemory?.delivered(read.call, identity[2], identity[3], identity[1], requireNotNull(read.deliveryDigest))
            }
            val deliveredPages = delivered.mapNotNull { read ->
                immutablePageIdentity(read)?.let { it to read.deliveryDigest }
            }.groupBy({ it.first }, { it.second })
            // Legacy restored projections may establish native admission without
            // retaining the original body. An unknown digest must block delivery,
            // even if that projection has its own successful provider receipt.
            // An exact later reread may satisfy the same immutable page obligation;
            // this does not mark the older call or its unknown body as delivered.
            val pending = verifiedReads.filter { (id, read) ->
                (read.deliveryDigest == null || deliveredResultDigests[id] != read.deliveryDigest) &&
                    deliveredPages[immutablePageIdentity(read)].orEmpty().none { read.deliveryDigest == null || it == read.deliveryDigest } &&
                    !rangeDelivered(read, delivered)
            }
            if (pending.size < 2) return pending.mapValues { it.value.deliveryDigest }
            val bodies = exchanges.flatMap { it.results }.associateBy { it.callId }
            val witnesses = mutableMapOf<Pair<List<String>, String?>, String>()
            for ((id, read) in pending) {
                val identity = immutablePageIdentity(read) ?: continue
                val body = bodies[id]?.content ?: continue
                if (read.deliveryDigest != null &&
                    envelope(body)?.get("schema") == JsonPrimitive("github.operation.v1") &&
                    ToolResultDeliveryProof.digest(body) == read.deliveryDigest
                ) {
                    witnesses[identity to read.deliveryDigest] = id
                }
            }
            return pending.filter { (id, read) -> immutablePageIdentity(read)?.let { witnesses[it to read.deliveryDigest] }?.let { it == id } != false }
                .mapValues { (_, read) -> read.deliveryDigest }
        }

        private fun rangeDelivered(read: VerifiedRead, delivered: Collection<VerifiedRead>): Boolean {
            if (read.deliveryDigest == null) return false
            val range = read.range ?: return false
            val identity = immutableRangeIdentity(read) ?: return false
            val page = immutablePageIdentity(read)
            return range.coveredBy(
                delivered.filter {
                    immutableRangeIdentity(it) == identity &&
                        (immutablePageIdentity(it) != page || it.deliveryDigest == read.deliveryDigest)
                }.mapNotNull { it.range }
            )
        }

        private fun immutableRangeIdentity(read: VerifiedRead): List<String>? {
            val identity = immutablePageIdentity(read) ?: return null
            val cursor = GitHubSavedReadProgress.cursor(identity[1]) ?: return null
            return listOf(identity[0], cursor.view, identity[2], identity[3])
        }

        /**
         * A replay projection may be evicted while its native page is still in
         * the task journal. Recover it before scheduling another cursor read.
         * This grants no delivery proof and spends no additional tool attempt.
         */
        suspend fun restoreJournalPage(
            pending: Map<String, String?>,
            exchanges: MutableList<AgentToolExchange>,
            checkpoint: ToolBatchCheckpoint,
            pageBudget: Int
        ): Boolean {
            if (pending.isEmpty() || pageBudget <= 512 || dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active()) return false
            val pairs = exchanges.flatMap { it.results }.groupBy { it.callId }
            val calls = exchanges.flatMap { it.calls }.groupBy { it.callId }
            for ((id, expected) in pending) {
                val read = verifiedReads[id] ?: continue
                if (expected == null || expected != read.deliveryDigest || immutablePageIdentity(read) == null) continue
                val result = pairs[id]?.singleOrNull() ?: continue
                if (calls[id]?.singleOrNull() != read.call || read.resultIdentity != savedResultIdentity(result)) continue
                if (!ordinarySavedProjection(read.call, result) || envelope(result.content)?.containsKey("agent_instruction") == true) continue
                val receipt = result.executionReceipt ?: continue
                if (receipt["saved_view_body_sha256"] != JsonPrimitive(expected)) continue
                val size = (receipt["saved_view_body_bytes"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: continue
                if (size <= 0 || (size.toLong() + 2) / 3 + 512 > pageBudget) continue
                val index = exchanges.indexOfFirst { read.call in it.calls && result in it.results }
                if (index < 0) continue
                val bodies = checkpoint.readingSourceBodies(mapOf(id to read.call), mapOf(id to expected))
                val body = bodies[id] ?: continue
                val restored = result.copy(content = body, measurement = null)
                if (ToolResultDeliveryProof.incompleteProjection(body) ||
                    savedPageKey(read.call, restored) != read.page ||
                    !ToolResultDeliveryProof.matches(restored, mapOf(id to expected))
                ) {
                    continue
                }
                // Keep the accepted call, control annotations and receipt. The
                // provider still has to acknowledge this exact native digest.
                val exchange = exchanges[index]
                exchanges[index] = exchange.copy(results = exchange.results.map { if (it.callId == id) restored else it })
                return true
            }
            return false
        }

        /** Fit the same authorized recovery candidate that the dispatcher can actually execute. */
        fun owedPageSchema(
            pending: Map<String, String?>,
            authorized: List<AgentToolDefinition>,
            retained: List<AgentToolExchange> = emptyList(),
            cache: ToolExchangeCompactor.RenderCache? = null,
            pageBudget: Int = Int.MAX_VALUE,
            reopenAvailable: Boolean = false
        ): AgentToolDefinition? {
            if (pending.isEmpty() || authorized.isEmpty()) return null
            val bodies = retained.flatMap { it.results }.associateBy { it.callId }
            val missing = if (reopenAvailable) {
                pending
            } else {
                pending.filter { (id, digest) ->
                    val body = bodies[id]
                    body == null ||
                        digest == null ||
                        ToolResultDeliveryProof.digest(body.content, cache) != digest ||
                        verifiedReads[id]?.let { smallerPage(it, authorized, pageBudget, retained) } != null
                }
            }
            // An exhausted attempt, oversized page or missing recovery proof must
            // not reserve the only schema slot ahead of another recoverable page.
            val recovery = restoreMissingPage(missing, retained, authorized, pageBudget, reopenAvailable) ?: return null
            val tool = authorized.singleOrNull { it.modelVisible && it.name == recovery.name } ?: return null
            val action = (recovery.arguments["action"] as? JsonPrimitive)?.content ?: when (GitHubOperationTool.operationName(tool.name)) {
                "github_read" -> "ranges"
                "github_context", "github_ci", "github_release" -> "status"
                "github_issue", "github_pr" -> "context"
                else -> null
            }
            val projected = action?.let { GitHubActionSchema.project(tool, it) }
            return projected?.takeIf { ToolArgumentValidator.errors(recovery.arguments, it.inputSchema).isEmpty() } ?: tool
        }

        fun restoreMissingPage(pending: Map<String, String?>, exchanges: List<AgentToolExchange>, tools: List<AgentToolDefinition>, pageBudget: Int = Int.MAX_VALUE, reopenAvailable: Boolean = false): ProviderEvent.ToolCall? {
            val bodies = exchanges.flatMap { it.results }.associateBy { it.callId }
            for ((id, digest) in pending) {
                val read = verifiedReads[id] ?: continue
                val identity = immutablePageIdentity(read) ?: continue
                val capacity = GitHubSavedReadProgress.cursor(identity[1])?.bytes ?: continue
                // An issued cursor sets an upper bound. A compacted result can have a much
                // smaller native body, so prefer the original measured size when available.
                val execution = read.resultIdentity["execution_receipt"] as? JsonObject
                val measuredBytes = (execution?.get("saved_view_body_bytes") as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in 1..capacity }
                val bytes = measuredBytes ?: capacity
                if ((bytes.toLong() + 2) / 3 + 512 > pageBudget && (measuredBytes != null || digest != null)) {
                    smallerPage(read, tools, pageBudget, exchanges)?.let { return it }
                    continue
                }
                if (pageBudget <= 512) continue
                val body = bodies[id]?.content
                if (!reopenAvailable && digest != null && body != null && ToolResultDeliveryProof.digest(body) == digest) continue
                val retryId = "saved-result-consume-restore-" + dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(identity.joinToString("|")).take(24)
                if (exhausted()) continue
                val tool = tools.singleOrNull { it.modelVisible && it.name == read.call.name } ?: continue
                if (hasAttempt(retryId)) {
                    val retry = ProviderEvent.ToolCall(retryId, tool.name, buildJsonObject { put("view_cursor", identity[1]) })
                    restoreUnavailablePage(retry, identity, exchanges, tool)?.let { return it }
                    continue
                }
                val original = read.call.arguments
                // A verified native page can be reopened by the exact cursor alone.
                // Legacy carried selectors are unnecessary when the same admitted
                // handle has a source/scope/consumed-cursor witness.
                val witness = read.resultIdentity["execution_receipt"] as? JsonObject ?: continue
                val cursorOnly = buildJsonObject { put("view_cursor", identity[1]) }
                val cursorHash = dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest("github.saved-view.cursor.v1\u0000${identity[1]}")
                if (witness["saved_view_cursor_issued"] == JsonPrimitive(true) &&
                    witness["saved_view_cursor_hash"] == JsonPrimitive(cursorHash) &&
                    ToolArgumentValidator.errors(cursorOnly, tool.inputSchema).isEmpty()
                ) {
                    return ProviderEvent.ToolCall(retryId, tool.name, cursorOnly)
                }
                if (ToolArgumentValidator.errors(original, tool.inputSchema).isEmpty()) {
                    return ProviderEvent.ToolCall(retryId, tool.name, original)
                }
                // The public saved-page contract accepts only the cursor. Normalize a legacy
                // mixed request only when its exact selectors were admitted by this native read.
                val receipt = read.resultIdentity["execution_receipt"] as? JsonObject ?: continue
                if (original.size == 1 || "saved_view_selectors_hash" !in receipt) continue
                if (ToolArgumentValidator.errors(cursorOnly, tool.inputSchema).isEmpty()) {
                    return ProviderEvent.ToolCall(retryId, tool.name, cursorOnly)
                }
            }
            return null
        }

        /** Resize only an already admitted immutable range using its issued recipes. */
        private fun smallerPage(read: VerifiedRead, tools: List<AgentToolDefinition>, pageBudget: Int, exchanges: List<AgentToolExchange>): ProviderEvent.ToolCall? {
            if (exhausted() || pageBudget <= 512 || read.deliveryDigest == null || read.range == null) return null
            val identity = immutablePageIdentity(read) ?: return null
            val original = GitHubSavedReadProgress.cursor(identity[1]) ?: return null
            val originalBytes = ((read.resultIdentity["execution_receipt"] as? JsonObject)?.get("saved_view_body_bytes") as? JsonPrimitive)?.intOrNull ?: return null
            if ((originalBytes.toLong() + 2) / 3 + 512 <= pageBudget) return null
            val tool = tools.singleOrNull { it.modelVisible && it.name == read.call.name } ?: return null
            val maximumBytes = (pageBudget.toLong() - 512).coerceAtLeast(0) * 3
            val source = immutableRangeIdentity(read) ?: return null
            val delivered = verifiedReads.filter { (id, child) ->
                child.deliveryDigest != null && acknowledgedPageDigests[id] == child.deliveryDigest && immutableRangeIdentity(child) == source
            }.values
            val firstUnread = read.range.firstUnread(delivered.mapNotNull { it.range }) ?: return null
            val awaitingDelivery = verifiedReads.any { (id, child) ->
                val interval = child.range
                val bytes = ((child.resultIdentity["execution_receipt"] as? JsonObject)?.get("saved_view_body_bytes") as? JsonPrimitive)?.intOrNull
                id != read.call.callId &&
                    child.deliveryDigest != null &&
                    acknowledgedPageDigests[id] != child.deliveryDigest &&
                    immutableRangeIdentity(child) == source &&
                    interval != null &&
                    interval.unit == read.range.unit &&
                    interval.total == read.range.total &&
                    firstUnread in interval.start until interval.end &&
                    bytes != null &&
                    (bytes.toLong() + 2) / 3 + 512 <= pageBudget
            }
            if (awaitingDelivery) return null
            val recipes = if (firstUnread == original.offset) read.recoveryRecipes else delivered.filter { it.range?.end == firstUnread }.flatMap { it.continuationRecipes }
            val candidates = recipes.mapNotNull { recipe ->
                val cursor = GitHubSavedReadProgress.recipeCursor(recipe, read.call.name) ?: return@mapNotNull null
                if (cursor.view != original.view || cursor.offset != firstUnread || cursor.bytes >= original.bytes || cursor.bytes > maximumBytes || capacityRefused(read.call.name, cursor.value)) return@mapNotNull null
                recipe to cursor
            }.sortedByDescending { it.second.bytes }
            fun call(recipe: JsonObject, cursor: GitHubSavedReadProgress.Cursor): ProviderEvent.ToolCall? {
                val args = recipe["arguments"] as? JsonObject ?: return null
                if (ToolArgumentValidator.errors(args, tool.inputSchema).isNotEmpty()) return null
                val key = dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(identity.joinToString("|") + "|" + cursor.value).take(24)
                return ProviderEvent.ToolCall("saved-result-consume-resize-$key", read.call.name, args)
            }
            // A learned ordering cannot skip the exact unresolved source restore
            // or reconciliation obligation of an already attempted child.
            for ((recipe, cursor) in candidates) {
                val call = call(recipe, cursor) ?: continue
                if (!hasAttempt(call.callId)) continue
                val previous = exactResult(call, exchanges)
                if (previous?.errorCode in ToolResultEnvelope.unknownOutcomeCodes ||
                    listOf("requires_reconciliation", "requiresReconciliation").any { previous?.executionReceipt?.get(it) == JsonPrimitive(true) }
                ) {
                    return null
                }
                // Changing capacity cannot restore an expired or evicted view.
                // Recover this exact issued child before trying another size.
                if (previous?.errorCode == "SAVED_VIEW_UNAVAILABLE") {
                    return restoreUnavailablePage(call, listOf(identity[0], cursor.value, identity[2], identity[3]), exchanges, tool)
                }
            }
            val memoryKey = recoveryMemory?.key(tool, read.range.unit, original.bytes, originalBytes, read.range.total)
            val capacities = candidates.map { it.second.bytes }
            val preferred = recoveryMemory?.preferred(memoryKey, capacities) ?: capacities
            for ((recipe, cursor) in candidates.sortedBy { preferred.indexOf(it.second.bytes) }) {
                val call = call(recipe, cursor) ?: continue
                if (hasAttempt(call.callId)) continue
                if (memoryKey != null) {
                    recoveryMemory?.attempt(memoryKey, call, identity[2], identity[3], read.deliveryDigest, cursor.value, cursor.bytes)?.let { plan ->
                        plannedResizes[call.callId] = call to plan
                        while (plannedResizes.size > 128) plannedResizes.remove(plannedResizes.keys.first())
                    }
                }
                return call
            }
            return null
        }

        /** A failed child may reopen only its witnessed immutable source, once. */
        private fun restoreUnavailablePage(call: ProviderEvent.ToolCall, identity: List<String>, exchanges: List<AgentToolExchange>, tool: AgentToolDefinition): ProviderEvent.ToolCall? {
            if (exhausted() || GitHubOperationTool.operationName(tool.name) != "github_read") return null
            val failure = exactResult(call, exchanges) ?: return null
            val proof = failure.executionReceipt ?: return null
            if (!failure.isError ||
                failure.errorCode != "SAVED_VIEW_UNAVAILABLE" ||
                failure.dispatched ||
                failure.outputBudgetExhausted ||
                failure.toolCallBudgetExhausted ||
                failure.combinedWorkBudgetExhausted ||
                listOf("requires_reconciliation", "requiresReconciliation").any { proof[it] == JsonPrimitive(true) } ||
                proof["saved_view_owner_operation"] != JsonPrimitive("github_read") ||
                proof["saved_view_source_hash"] != JsonPrimitive(identity[2]) ||
                proof["saved_view_scope_hash"] != JsonPrimitive(identity[3]) ||
                proof["saved_view_cursor_issued"] != JsonPrimitive(true) ||
                proof["saved_view_cursor_hash"] != JsonPrimitive(dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest("github.saved-view.cursor.v1\u0000${identity[1]}"))
            ) {
                return null
            }
            val recipe = proof["source_recovery_call"] as? JsonObject ?: return null
            val args = recipe["arguments"] as? JsonObject ?: return null
            val cursorOnly = buildJsonObject { put("view_cursor", identity[1]) }
            if (recipe["tool"] != JsonPrimitive(tool.name) ||
                !GitHubOperationTool.immutableRead(tool.name, args) ||
                ToolArgumentValidator.errors(args, tool.inputSchema).isNotEmpty() ||
                ToolArgumentValidator.errors(cursorOnly, tool.inputSchema).isNotEmpty()
            ) {
                return null
            }
            val source = ProviderEvent.ToolCall(SOURCE_RESTORE_PREFIX + identity[1], tool.name, args)
            if (!hasAttempt(source.callId)) return source
            val restored = exactResult(source, exchanges) ?: return null
            val restoredId = call.callId + "-recovered"
            if (hasAttempt(restoredId) ||
                restored.isError ||
                restored.errorCode != null ||
                restored.outputBudgetExhausted ||
                restored.toolCallBudgetExhausted ||
                restored.combinedWorkBudgetExhausted ||
                listOf("requires_reconciliation", "requiresReconciliation").any { restored.executionReceipt?.get(it) == JsonPrimitive(true) } ||
                restored.executionReceipt?.get("recovered_saved_view") != JsonPrimitive(true)
            ) {
                return null
            }
            return ProviderEvent.ToolCall(restoredId, tool.name, cursorOnly)
        }

        private fun exactResult(call: ProviderEvent.ToolCall, exchanges: List<AgentToolExchange>): AgentToolResult? {
            if (exchanges.flatMap { it.calls }.filter { it.callId == call.callId }.distinct().singleOrNull() != call) return null
            return exchanges.flatMap { it.results }.filter { it.callId == call.callId }.distinct().singleOrNull()
        }

        private fun immutablePageIdentity(read: VerifiedRead): List<String>? {
            val receipt = read.resultIdentity["execution_receipt"] as? JsonObject ?: return null
            val cursor = (read.call.arguments["view_cursor"] as? JsonPrimitive)?.content ?: return null
            val source = ((receipt["saved_view_source_sha256"] ?: receipt["saved_view_source_hash"]) as? JsonPrimitive)?.content ?: return null
            val scope = (receipt["saved_view_scope_hash"] as? JsonPrimitive)?.content ?: return null
            if (!ToolResultDeliveryProof.valid(source) || !ToolResultDeliveryProof.valid(scope)) return null
            // An exact-body witness includes capacity. Separately witnessed
            // ranges use their own stricter contiguous coverage check above.
            return listOf(read.call.name, cursor, source, scope)
        }

        private fun remoteKey(name: String, args: JsonObject) = remoteReadKey(name, args)
    }

    /** A display projection may retain an existing witness, never establish one. */
    private fun ordinarySavedProjection(call: ProviderEvent.ToolCall, result: AgentToolResult): Boolean {
        if (ToolExchangeCompactor.isReplayPlaceholder(result.content) || (result.content as? ToolResultContent.Text)?.text == OMITTED_SAVED_RESULT) return true
        val body = envelope(result.content) ?: return false
        val operation = GitHubOperationTool.operationName(call.name) ?: return false
        val summary = body["schema"] == JsonPrimitive("github.evidence-summary.v1")
        if (!summary && (body["schema"] != JsonPrimitive("github.operation.v1") || body["replay_compacted"] != JsonPrimitive(true))) return false
        if (body["previously_delivered"] !in listOf(JsonPrimitive(true), JsonPrimitive(false))) return false
        if (((!summary || "operation" in body) && body["operation"] != JsonPrimitive(operation)) || body["page_capacity_exceeded"] == JsonPrimitive(true) || body["observationTruncated"] == JsonPrimitive(true)) return false
        val value = (call.arguments["view_cursor"] as? JsonPrimitive)?.content ?: return false
        val cursor = GitHubSavedReadProgress.cursor(value) ?: return false
        val receipt = result.executionReceipt ?: return false
        if ("source_sha256" in body && body["source_sha256"] != (receipt["saved_view_source_sha256"] ?: receipt["saved_view_source_hash"])) return false
        if ("fragment_offset" in body && (body["fragment_offset"] as? JsonPrimitive)?.intOrNull != cursor.offset) return false
        if ("recovery_call" in body) {
            val recovery = (body["recovery_call"] as? JsonObject)?.let { GitHubSavedReadProgress.recipeCursor(it, call.name) } ?: return false
            if (recovery.view != cursor.view || recovery.offset != cursor.offset) return false
        }
        return true
    }

    private fun savedResultIdentity(result: AgentToolResult) = buildJsonObject {
        put("call_id", result.callId)
        put("is_error", result.isError)
        put("dispatched", result.dispatched)
        result.errorCode?.let { put("error_code", it) }
        result.executionReceipt?.let { execution ->
            // Journal/provenance decorations can change during Android/Gateway
            // handoff. Only native admission identity participates in page reuse.
            // Source, scope, exact cursor capacity, selectors and original body
            // remain bound; no completed mutation is reopened by this identity.
            put("execution_receipt", JsonObject(execution.filterKeys { it in SAVED_PAGE_IDENTITY_FIELDS }))
        }
        put("shared_result", result.sharedResult)
        put("tool_call_budget_exhausted", result.toolCallBudgetExhausted)
        put("output_budget_exhausted", result.outputBudgetExhausted)
    }

    private val SAVED_PAGE_IDENTITY_FIELDS = setOf(
        "saved_view_id", "saved_view_source_sha256", "saved_view_source_hash", "saved_view_scope_hash",
        "saved_view_cursor_hash", "saved_view_cursor_issued", "saved_view_cursor_ids", "saved_view_owner_operation",
        "saved_view_selectors_hash", "saved_view_body_bytes", "saved_view_body_sha256", "saved_view_expired",
        "saved_view_original_error_code", "saved_view_page_range", "saved_view_recovery_call", "saved_view_recovery_options",
        "saved_view_continuation_call", "saved_view_continuation_options",
        "requires_reconciliation", "requiresReconciliation"
    )

    /** A bounded admitted page is the replay payload, even when a long provider call would crowd it out of a prompt. */
    fun checkpointPage(call: ProviderEvent.ToolCall, result: AgentToolResult): ToolResultContent.Json? {
        val content = result.content as? ToolResultContent.Json ?: return null
        val page = content.value as? JsonObject ?: return null
        if (page["schema"] != JsonPrimitive("github.operation.v1") ||
            page["replay_compacted"] == JsonPrimitive(true) ||
            !result.sharedResult ||
            savedPageKey(call, result) == null
        ) {
            return null
        }
        val receipt = result.executionReceipt ?: return null
        val scope = (receipt["saved_view_scope_hash"] as? JsonPrimitive)?.content ?: return null
        val size = (receipt["saved_view_body_bytes"] as? JsonPrimitive)?.intOrNull ?: return null
        if (!ToolResultDeliveryProof.valid(scope) || size !in 1..8192 || page.toString().encodeToByteArray().size != size) return null
        if ("saved_view_body_sha256" in receipt && receipt["saved_view_body_sha256"] != JsonPrimitive(ToolResultDeliveryProof.digest(content))) return null
        return content
    }

    // Only the native result can prove that the exact issued handle and any
    // carried repository, action or revision selectors were admitted together.
    private fun savedPageKey(call: ProviderEvent.ToolCall, result: AgentToolResult): String? {
        val operation = GitHubOperationTool.operationName(call.name) ?: return null
        val value = (call.arguments["view_cursor"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val cursor = GitHubSavedReadProgress.cursor(value) ?: return null
        val receipt = result.executionReceipt ?: return null
        if (!GitHubResultViews.SAVED_CONTEXT_KEYS.containsAll(call.arguments.keys - "view_cursor") ||
            result.callId != call.callId ||
            result.isError ||
            result.outputBudgetExhausted ||
            result.toolCallBudgetExhausted ||
            result.dispatched ||
            result.errorCode != null ||
            listOf("requires_reconciliation", "requiresReconciliation").any { receipt[it] == JsonPrimitive(true) }
        ) {
            return null
        }
        receipt["saved_view_selectors_hash"]?.let { proof ->
            if (proof != JsonPrimitive(GitHubResultViews.selectorsHash(value, JsonObject(call.arguments - "view_cursor")))) return null
        }
        fun text(key: String) = (receipt[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val source = text("saved_view_source_sha256") ?: text("saved_view_source_hash") ?: return null
        if (!source.matches(Regex("[a-f0-9]{64}")) ||
            listOf("saved_view_source_sha256", "saved_view_source_hash").any { it in receipt && text(it) != source }
        ) {
            return null
        }
        val expectedHash = dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest("github.saved-view.cursor.v1\u0000${cursor.value}")
        if (receipt["saved_view_cursor_issued"] == JsonPrimitive(false) ||
            receipt["saved_view_expired"] == JsonPrimitive(true) ||
            ("saved_view_cursor_hash" in receipt && text("saved_view_cursor_hash") != expectedHash) ||
            ("saved_view_owner_operation" in receipt && text("saved_view_owner_operation") != operation)
        ) {
            return null
        }
        val issued = receipt["saved_view_cursor_issued"] == JsonPrimitive(true) &&
            text("saved_view_cursor_hash") == expectedHash &&
            text("saved_view_owner_operation") == operation
        val retained = text("saved_view_id") == cursor.view &&
            JsonPrimitive(cursor.value) in (receipt["saved_view_cursor_ids"] as? JsonArray).orEmpty()
        if (!issued && !retained) return null
        val body = envelope(result.content)
        val fullPage = body?.get("schema") == JsonPrimitive("github.operation.v1") && body["replay_compacted"] != JsonPrimitive(true)
        // Older wrapper proofs include newly issued continuation handles too.
        // Without an exact consumed-handle hash, the full page must identify the
        // offset actually read; membership in the issuance list is insufficient.
        if (!issued && !fullPage) return null
        if (fullPage) {
            if (body["operation"] != JsonPrimitive(operation) || body["page_capacity_exceeded"] == JsonPrimitive(true) || body["observationTruncated"] == JsonPrimitive(true)) return null
            if ("source_sha256" in body && body["source_sha256"] != JsonPrimitive(source)) return null
            val recovery = (body["recovery_call"] as? JsonObject)?.let { GitHubSavedReadProgress.recipeCursor(it, call.name) } ?: return null
            if (recovery.view != cursor.view || recovery.offset != cursor.offset) return null
            if (body["source_page"] != JsonPrimitive(true) && (body["fragment_offset"] as? JsonPrimitive)?.intOrNull != cursor.offset) return null
        }
        return pageKey(call.name, cursor.value)
    }

    private fun pageKey(name: String, cursor: String) = "$name:${cursor.split(':').take(2).joinToString(":")}"

    /** A native capacity refusal blocks only equally small automatic reads, never proves consumption. */
    private fun savedPageCapacityRefusal(call: ProviderEvent.ToolCall, result: AgentToolResult): CapacityRefusal? {
        val operation = GitHubOperationTool.operationName(call.name) ?: return null
        val value = (call.arguments["view_cursor"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val cursor = GitHubSavedReadProgress.cursor(value) ?: return null
        val receipt = result.executionReceipt ?: return null
        if (!GitHubResultViews.SAVED_CONTEXT_KEYS.containsAll(call.arguments.keys - "view_cursor") ||
            result.callId != call.callId ||
            !result.isError ||
            result.dispatched ||
            !result.sharedResult ||
            result.errorCode != "SAVED_VIEW_PAGE_CAPACITY" ||
            listOf("requires_reconciliation", "requiresReconciliation").any { receipt[it] == JsonPrimitive(true) }
        ) {
            return null
        }
        fun text(key: String) = (receipt[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val source = text("saved_view_source_hash") ?: return null
        if (!source.matches(Regex("[a-f0-9]{64}")) ||
            text("saved_view_scope_hash")?.matches(Regex("[a-f0-9]{64}")) != true ||
            receipt["saved_view_cursor_issued"] != JsonPrimitive(true) ||
            receipt["saved_view_expired"] != JsonPrimitive(false) ||
            text("saved_view_owner_operation") != operation ||
            text("saved_view_cursor_hash") != dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest("github.saved-view.cursor.v1\u0000${cursor.value}") ||
            "saved_view_source_sha256" in receipt &&
            text("saved_view_source_sha256") != source
        ) {
            return null
        }
        val body = envelope(result.content)
        if (body == null) {
            if (!ToolExchangeCompactor.isReplayPlaceholder(result.content) && (result.content as? ToolResultContent.Text)?.text != OMITTED_SAVED_RESULT) return null
        } else {
            if (body["schema"] !in setOf(JsonPrimitive("github.operation.v1"), JsonPrimitive("github.evidence-summary.v1"))) return null
            val compacted = body["replay_compacted"] == JsonPrimitive(true) || body["schema"] == JsonPrimitive("github.evidence-summary.v1")
            if ((!compacted && (body["schema"] != JsonPrimitive("github.operation.v1") || body["page_capacity_exceeded"] != JsonPrimitive(true))) ||
                "page_capacity_exceeded" in body &&
                body["page_capacity_exceeded"] != JsonPrimitive(true) ||
                "operation" in body &&
                body["operation"] != JsonPrimitive(operation) ||
                "source_sha256" in body &&
                body["source_sha256"] != JsonPrimitive(source) ||
                "requested_page_bytes" in body &&
                body["requested_page_bytes"] != JsonPrimitive(cursor.bytes) ||
                "fragment_offset" in body &&
                body["fragment_offset"] != JsonPrimitive(cursor.offset)
            ) {
                return null
            }
        }
        val compactedRecovery = body?.takeIf {
            it["replay_compacted"] == JsonPrimitive(true) && it["previously_delivered"] == JsonPrimitive(false) && it["recovery_required"] == JsonPrimitive(true)
        }?.get("continuation_call") as? JsonObject
        fun validRecovery(recipe: JsonObject): Boolean {
            val corrected = GitHubSavedReadProgress.recipeCursor(recipe, call.name)
            return corrected != null && corrected.view == cursor.view && corrected.offset == cursor.offset && corrected.bytes > cursor.bytes
        }
        // Intermediate handles need the native receipt's issuance list. A model
        // projection cannot authorize a new byte size by editing cursor text.
        val options = (receipt["saved_view_recovery_options"] as? JsonArray).orEmpty()
            .filterIsInstance<JsonObject>().filter(::validRecovery).distinct()
        val issuedRecovery = receipt["saved_view_recovery_call"] as? JsonObject
        val recovery = ((body?.get("recovery_call") as? JsonObject) ?: compactedRecovery ?: issuedRecovery)?.takeIf {
            validRecovery(it) && (issuedRecovery == null || it == issuedRecovery || it in options)
        }
        return CapacityRefusal(pageKey(call.name, value), cursor.bytes, source, requireNotNull(text("saved_view_scope_hash")), recovery, options)
    }

    /** Restart an expired numbered traversal once per query, even if its old first page was observed. */
    fun nextExpiredCheckpointRead(
        exchanges: List<AgentToolExchange>,
        tools: Collection<AgentToolDefinition>,
        state: State? = null
    ): ProviderEvent.ToolCall? {
        if (state?.exhausted() == true) return null
        val calls = exchanges.flatMap { it.calls }
        if (calls.count { it.callId.startsWith("remote-result-consume-") } >= MAX_AUTOMATIC_REMOTE_READS) return null
        for ((index, exchange) in exchanges.withIndex().reversed()) {
            for (result in exchange.results.asReversed()) {
                val issuer = exchange.calls.firstOrNull { it.callId == result.callId } ?: continue
                val args = GitHubRemotePageRecovery.expiredRestart(issuer, result) ?: continue
                val tool = tools.singleOrNull { it.name == issuer.name && it.modelVisible } ?: continue
                if (ToolArgumentValidator.errors(args, tool.inputSchema).isNotEmpty()) continue
                val key = remoteReadKey(issuer.name, args)
                val id = "remote-result-consume-expired-" + dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(key).take(24)
                if (state?.hasAttempt(id) == true ||
                    calls.any { it.callId == id } ||
                    (index + 1 until exchanges.size).any { later ->
                        exchanges[later].calls.any { it.name == issuer.name && remoteReadKey(it.name, it.arguments) == key }
                    }
                ) {
                    continue
                }
                return ProviderEvent.ToolCall(id, issuer.name, args)
            }
        }
        return null
    }

    /** Advance only native-issued reads; exhaustive search is an explicit task policy. */
    fun nextRemoteRead(exchanges: List<AgentToolExchange>, tools: Collection<AgentToolDefinition>, state: State? = null, allowSearchContinuation: Boolean = false, searchTask: String? = null, allowPageRecovery: Boolean = true): ProviderEvent.ToolCall? {
        if (state?.exhausted() == true) return null
        val calls = exchanges.flatMap { it.calls }
        val automatic = calls.filter { it.callId.startsWith("remote-result-consume-") }
        if (automatic.size >= MAX_AUTOMATIC_REMOTE_READS) return null
        if (allowPageRecovery) {
            pinnedPathRead(exchanges, tools)?.let { read ->
                if (state?.hasRemoteRead(read.name, read.arguments) != true &&
                    calls.none { it.name == read.name && remoteReadKey(it.name, it.arguments) == remoteReadKey(read.name, read.arguments) }
                ) {
                    return read
                }
            }
        }
        fun canonical(name: String, args: JsonObject) = dev.chungjungsoo.gptmobile.data.github.GitHubActionIdentity.canonicalArguments(name, args)
        fun scope(args: JsonObject): JsonObject {
            val normalized = (args - "page").toMutableMap()
            normalized.putIfAbsent("per_page", JsonPrimitive(30))
            for (key in listOf("owner", "repo")) {
                (args[key] as? JsonPrimitive)?.takeIf { it.isString }?.let { normalized[key] = JsonPrimitive(it.content.lowercase(java.util.Locale.ROOT)) }
            }
            return JsonObject(normalized)
        }
        for (exchange in exchanges.asReversed()) {
            for (result in exchange.results.asReversed()) {
                val issuer = exchange.calls.firstOrNull { it.callId == result.callId } ?: continue
                if (result.isError) {
                    val recipe = if (allowPageRecovery) GitHubRemotePageRecovery.correction(issuer, result) ?: GitHubRemotePageRecovery.overlapRefresh(issuer, result) else null
                    val args = recipe?.get("arguments") as? JsonObject ?: continue
                    val tool = tools.firstOrNull { it.name == issuer.name && it.modelVisible } ?: continue
                    if (ToolArgumentValidator.errors(args, tool.inputSchema).isNotEmpty() ||
                        state?.hasRemoteRead(issuer.name, args) == true ||
                        calls.any { it.name == issuer.name && remoteReadKey(it.name, it.arguments) == remoteReadKey(issuer.name, args) }
                    ) {
                        continue
                    }
                    val key = dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(remoteReadKey(issuer.name, args)).take(24)
                    return ProviderEvent.ToolCall("remote-result-consume-$key", issuer.name, args)
                }
                GitHubCiPageContinuation.next(issuer, result)?.let { args ->
                    val tool = tools.singleOrNull { it.name == issuer.name && it.modelVisible }
                    if (tool != null &&
                        ToolArgumentValidator.errors(args, tool.inputSchema).isEmpty() &&
                        state?.hasRemoteRead(issuer.name, args) != true &&
                        calls.none { it.name == issuer.name && remoteReadKey(it.name, it.arguments) == remoteReadKey(issuer.name, args) }
                    ) {
                        val key = dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(remoteReadKey(issuer.name, args)).take(24)
                        return ProviderEvent.ToolCall("remote-result-consume-$key", issuer.name, args)
                    }
                }
                val original = canonical(issuer.name, issuer.arguments)
                if (allowSearchContinuation && GitHubOperationTool.operationName(issuer.name) == "github_search") {
                    if (searchTask != null && !dev.chungjungsoo.gptmobile.data.github.GitHubExecutionContinuation.requiresExhaustiveSearch(searchTask, original)) continue
                    val recipe = dev.chungjungsoo.gptmobile.data.github.GitHubSearchFrontier.continuation(issuer.name, original, result.executionReceipt) ?: continue
                    val args = recipe["arguments"] as? JsonObject ?: continue
                    val pagesRead = automatic.count { it.arguments["search_id"] == args["search_id"] }
                    if (!dev.chungjungsoo.gptmobile.data.github.GitHubSearchFrontier.worthContinuing(result.executionReceipt?.get("search_frontier") as? JsonObject, pagesRead, MAX_AUTOMATIC_REMOTE_READS - automatic.size)) continue
                    val tool = tools.firstOrNull { it.name == issuer.name && it.modelVisible } ?: continue
                    if (ToolArgumentValidator.errors(args, tool.inputSchema).isNotEmpty() ||
                        state?.hasRemoteRead(issuer.name, args) == true ||
                        calls.any { it.name == issuer.name && remoteReadKey(it.name, it.arguments) == remoteReadKey(issuer.name, args) }
                    ) {
                        continue
                    }
                    val key = dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(remoteReadKey(issuer.name, args)).take(24)
                    return ProviderEvent.ToolCall("remote-result-consume-$key", issuer.name, args)
                }
                if (GitHubOperationTool.operationName(issuer.name) != "github_ci" || original["action"] != JsonPrimitive("workflows")) continue
                val source = envelope(result.content)
                val recipes = listOfNotNull(source?.get("continuation_call") as? JsonObject) +
                    listOf(source?.get("remote_continuations"), result.executionReceipt?.get("retained_remote_continuations"))
                        .flatMap { (it as? JsonArray).orEmpty() }.filterIsInstance<JsonObject>().mapNotNull { it["call"] as? JsonObject }
                val bound = workflowScope(original, result.executionReceipt)
                for (recipe in recipes) {
                    val name = (recipe["tool"] as? JsonPrimitive)?.content ?: continue
                    val args = (recipe["arguments"] as? JsonObject)?.let { canonical(name, it) } ?: continue
                    val page = (args["page"] as? JsonPrimitive)?.content?.toIntOrNull() ?: continue
                    val priorPage = (original["page"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 1
                    if (name != issuer.name || page != priorPage + 1 || scope(args) != scope(bound) || "view_cursor" in args) continue
                    val tool = tools.firstOrNull { it.name == name && it.modelVisible } ?: continue
                    if (ToolArgumentValidator.errors(args, tool.inputSchema).isNotEmpty() ||
                        state?.hasRemoteRead(name, args) == true ||
                        calls.any { it.name == name && scope(canonical(name, it.arguments)) == scope(args) && it.arguments["page"] == args["page"] }
                    ) {
                        continue
                    }
                    val key = dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(remoteReadKey(name, args)).take(24)
                    return ProviderEvent.ToolCall("remote-result-consume-$key", name, args)
                }
            }
        }
        return null
    }

    /** A partial tree can miss a file already observed in this task's pinned PR
     * inventory. Read at most one unambiguous path, never a path from prose. */
    private fun pinnedPathRead(exchanges: List<AgentToolExchange>, tools: Collection<AgentToolDefinition>): ProviderEvent.ToolCall? {
        val last = exchanges.lastOrNull() ?: return null
        val search = last.calls.singleOrNull { GitHubOperationTool.operationName(it.name) == "github_search" } ?: return null
        val args = search.arguments
        if ("view_cursor" in args || args["mode"] != JsonPrimitive("paths") || args["index_cursor"] !in setOf(null, JsonPrimitive(0))) return null
        fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        val query = args.text("query").takeIf { it.matches(Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{2,199}")) } ?: return null
        val sha = Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")
        val commit = args.text("commit_sha").takeIf(sha::matches) ?: return null
        val owner = args.text("owner").takeIf(String::isNotBlank) ?: return null
        val repo = args.text("repo").takeIf(String::isNotBlank) ?: return null
        val suffix = search.name.removePrefix("github_search")
        val readName = "github_read$suffix"
        val tool = tools.singleOrNull { it.name == readName && it.modelVisible } ?: return null
        if (tool.githubSelectedRepository?.equals("$owner/$repo", true) == false) return null

        fun binding(call: ProviderEvent.ToolCall, result: AgentToolResult, action: String, fields: List<String>): JsonObject? {
            if (result.isError || !result.dispatched || result.sharedResult || "view_cursor" in call.arguments) return null
            val native = result.executionReceipt ?: return null
            if (native["schema"] != JsonPrimitive("github.dispatch.v1") ||
                native["saved_view_source_call_id"] != JsonPrimitive(call.callId) ||
                native["mutation_requests"] != JsonPrimitive(0) ||
                native["requires_reconciliation"] != JsonPrimitive(false) ||
                native["parent_result_successful"] != JsonPrimitive(true)
            ) {
                return null
            }
            val resolved = native["resolved_arguments"] as? JsonObject ?: return null
            val resource = native["resource_context"] as? JsonObject ?: return null
            if (resolved["action"] != JsonPrimitive(action)) return null
            for (scope in listOf(call.arguments, resolved, resource)) {
                if (!scope.text("owner").equals(owner, true) || !scope.text("repo").equals(repo, true)) return null
                if (fields.any { scope[it] == null || scope[it] != call.arguments[it] }) return null
            }
            return native
        }

        val result = last.results.singleOrNull { it.callId == search.callId } ?: return null
        val native = binding(search, result, "search_repository", listOf("commit_sha")) ?: return null
        val frontier = native["search_frontier"] as? JsonObject ?: return null
        if (frontier["schema"] != JsonPrimitive("github.search-frontier.v1") ||
            frontier["commit_sha"] != JsonPrimitive(commit) ||
            frontier["returned"] != JsonPrimitive(0) ||
            frontier["interval_start"] != JsonPrimitive(0) ||
            frontier["interval_end"] != frontier["total_candidate_files"] ||
            frontier["tree_complete"] != JsonPrimitive(false) ||
            frontier["complete"] != JsonPrimitive(false) ||
            frontier["has_more"] != JsonPrimitive(false)
        ) {
            return null
        }
        val captured = dev.chungjungsoo.gptmobile.data.github.GitHubSearchFrontier.capture(search.name, args, frontier, emptyList()) ?: return null
        if (captured["query_identity"] != frontier["query_identity"] || captured["query_identity_sha256"] != frontier["query_identity_sha256"]) return null
        val identity = captured["query_identity"] as? JsonObject ?: return null
        if (identity["fuzzy_match"] != JsonPrimitive(false) || identity["pattern_match"] != JsonPrimitive(false)) return null
        val ignoreCase = identity["case_sensitive"] == JsonPrimitive(false)
        val extension = identity.text("file_extension")
        val candidates = mutableSetOf<String>()
        for (exchange in exchanges.dropLast(1).takeLast(32)) {
            for (pr in exchange.calls) {
                if (pr.name !in setOf("github_pr$suffix", "github_pr_inspect$suffix") ||
                    pr.arguments["action"] != JsonPrimitive("context") ||
                    pr.arguments["review_inventory"] != JsonPrimitive(true) ||
                    pr.arguments.text("expected_head_sha") != commit ||
                    !pr.arguments.text("expected_base_sha").matches(sha)
                ) {
                    continue
                }
                val observation = exchange.results.singleOrNull { it.callId == pr.callId } ?: continue
                val receipt = binding(pr, observation, "pr_context", listOf("pull_number", "expected_head_sha", "expected_base_sha")) ?: continue
                if ((receipt["resolved_arguments"] as? JsonObject)?.get("review_inventory") != JsonPrimitive(true)) continue
                val data = (observation.retainedContent as? ToolResultContent.Json)?.value as? JsonObject
                    ?: envelope(observation.content)?.get("data") as? JsonObject ?: continue
                if (data["head_sha"] != JsonPrimitive(commit) ||
                    data["base_sha"] != pr.arguments["expected_base_sha"] ||
                    data["pull_number"] != pr.arguments["pull_number"] ||
                    receipt["saved_view_source_sha256"] != JsonPrimitive(dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(data.toString()))
                ) {
                    continue
                }
                for (row in (data["incident_sample"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
                    if (row.text("status") !in setOf("added", "modified", "renamed", "copied", "changed")) continue
                    val path = row.text("filename")
                    if (path.length !in 1..2048 || path.any(Char::isISOControl) || '\\' in path || path.split('/').any { it.isBlank() || it in setOf(".", "..") || it.equals(".git", true) }) continue
                    if (!path.startsWith(identity.text("path_prefix")) || !path.endsWith(identity.text("path_suffix"))) continue
                    if (extension.isNotEmpty() && !path.substringAfterLast('.', "").equals(extension, true)) continue
                    val file = path.substringAfterLast('/')
                    if (file.equals(query, ignoreCase) || file.substringBeforeLast('.').equals(query, ignoreCase)) candidates += path
                }
            }
        }
        val path = candidates.singleOrNull() ?: return null
        val range = buildJsonObject {
            put("path", path)
            put("start_line", 1)
            put("max_lines", 160)
        }
        val read = buildJsonObject {
            put("owner", owner)
            put("repo", repo)
            put("commit_sha", commit)
            put("ranges", JsonArray(listOf(range)))
        }
        if (ToolArgumentValidator.errors(read, tool.inputSchema).isNotEmpty() ||
            !dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(readName, read)
        ) {
            return null
        }
        val key = dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(remoteReadKey(readName, read)).take(24)
        return ProviderEvent.ToolCall("remote-result-consume-$key", readName, read)
    }

    private fun workflowScope(original: JsonObject, receipt: JsonObject?): JsonObject {
        if (receipt?.get("schema") != JsonPrimitive("github.dispatch.v1")) return original
        val resolved = receipt["resolved_arguments"] as? JsonObject ?: return original
        val resource = receipt["resource_context"] as? JsonObject ?: return original
        if (resolved["action"] != JsonPrimitive("list_workflows")) return original
        val defaults = buildMap {
            for (key in listOf("owner", "repo", "ref")) {
                if (key in original) continue
                val selected = resource[if (key == "ref") "selected_ref" else key] as? JsonPrimitive ?: continue
                val actual = resolved[key] ?: selected.takeIf { key == "ref" }
                val value = (actual as? JsonPrimitive)?.takeIf { it.isString } ?: continue
                val matches = if (key == "ref") value.content == selected.content else value.content.equals(selected.content, ignoreCase = true)
                if (matches) put(key, value)
            }
        }
        return JsonObject(original + defaults)
    }

    private fun remoteReadKey(name: String, args: JsonObject): String {
        val canonical = dev.chungjungsoo.gptmobile.data.github.GitHubActionIdentity.canonicalArguments(name, args)
        val normalized = if (GitHubOperationTool.operationName(name) == "github_ci" && canonical["action"] == JsonPrimitive("workflows")) {
            canonical + mapOf("page" to (canonical["page"] ?: JsonPrimitive(1)), "per_page" to (canonical["per_page"] ?: JsonPrimitive(30)))
        } else {
            canonical
        }
        return dev.chungjungsoo.gptmobile.data.github.GitHubActionIdentity.readKey(name, JsonObject(normalized))
    }

    /** Consume only an exact local read cursor issued by native replay recovery. */
    fun nextSavedRead(
        exchanges: List<AgentToolExchange>,
        tools: Collection<AgentToolDefinition>,
        maxReplayResultTokens: Int = 512,
        state: State? = null,
        admittedReplayTokens: Int = 0,
        maxOutputBytes: Int = 8192,
        priorityCallIds: Set<String> = emptySet()
    ): ProviderEvent.ToolCall? {
        exchanges.forEach { state?.record(it.calls, it.results) }
        val calls = exchanges.flatMap { it.calls }
        val roundBytes = if (admittedReplayTokens > 0) (admittedReplayTokens.toLong() - 512).coerceAtLeast(0) * 3 else Long.MAX_VALUE
        val advisoryBytes = (maxReplayResultTokens.toLong().coerceAtLeast(0) * 3).coerceAtMost(roundBytes).coerceAtMost(8192).coerceAtMost(maxOutputBytes.toLong().coerceAtLeast(0)).toInt()
        // A proven native capacity refusal or a progressing saved-page chain may
        // use more of the existing round's allowance. Reserve room for its call,
        // controls and other evidence; never enlarge the accepted budgets.
        val capacityBytes = ((admittedReplayTokens.toLong() - 512).coerceAtLeast(0) * 3)
            .coerceAtMost(8192).coerceAtMost(maxOutputBytes.toLong().coerceAtLeast(0)).toInt()
        if (state?.exhausted() == true || calls.count { it.callId.startsWith("saved-result-consume-") } >= 32) return null
        val readPages = exchanges.flatMap { exchange ->
            val results = exchange.results.groupBy { it.callId }
            exchange.calls.mapNotNull { call -> results[call.callId]?.singleOrNull()?.let { savedPageKey(call, it) } }
        }.toSet()
        val capacityRefusals = exchanges.flatMap { exchange ->
            val results = exchange.results.groupBy { it.callId }
            exchange.calls.mapNotNull { call -> results[call.callId]?.singleOrNull()?.let { savedPageCapacityRefusal(call, it) } }
        }
        val recoverySources = exchanges.flatMap { exchange ->
            exchange.results.mapNotNull { result ->
                val call = exchange.calls.firstOrNull { it.callId == result.callId } ?: return@mapNotNull null
                // The evidence observer has saved the complete source before this
                // replay is built. Display fragments are not additional evidence.
                val source = envelope(result.content) ?: return@mapNotNull null
                val capacity = savedPageCapacityRefusal(call, result)
                val capacityRefused = capacity != null
                // Retention in the verifier is independent of delivery to the model.
                // CI logs use ordinary fragments, so limiting this exception to
                // source_page stranded their unread recovery handles indefinitely.
                val unreadProjection = source["recovery_required"] == JsonPrimitive(true) &&
                    source["previously_delivered"] == JsonPrimitive(false)
                // A repeated source request is an explicit request to read the
                // saved observation. Its first delivered page may cover only a
                // prefix; delivered interval tracking selects any unread suffix.
                val requestedReopen = source["schema"] == JsonPrimitive("github.repeat.v1")
                if (result.executionReceipt?.get("retained_original_complete") == JsonPrimitive(true) && !unreadProjection && !requestedReopen) return@mapNotNull null
                if (result.isError &&
                    !capacityRefused ||
                    !capacityRefused &&
                    source["schema"] != JsonPrimitive("github.repeat.v1") &&
                    !(source["replay_compacted"] == JsonPrimitive(true) && source["recovery_required"] == JsonPrimitive(true)) &&
                    !call.callId.startsWith("saved-result-consume-")
                ) {
                    return@mapNotNull null
                }
                val recoverySource = if (capacity != null) {
                    val recovery = capacity.recovery ?: return@mapNotNull null
                    buildJsonObject {
                        put("recovery_call", recovery)
                        if (capacity.options.isNotEmpty()) put("recovery_options", JsonArray(capacity.options))
                    }
                } else {
                    source
                }
                Triple(call, recoverySource, capacityRefused)
            }
        } + state?.capacityRecoveries().orEmpty().map { (call, source) -> Triple(call, source, true) }
        // Preserve recent-first order within a priority class. Outstanding
        // acceptance evidence must not starve behind unrelated discovery results.
        val orderedSources = recoverySources.asReversed().sortedByDescending { it.first.callId in priorityCallIds }
        for ((issuer, source, capacityRefused) in orderedSources) {
            // A consumed page's recovery handle points back to that same page.
            // Advance its issued continuation directly; never consume every page twice.
            val fields = if (capacityRefused) {
                listOf("recovery_call")
            } else if (issuer.callId.startsWith("saved-result-consume-")) {
                listOf("continuation_call")
            } else {
                listOf("recovery_call", "continuation_call")
            }
            for (field in fields) {
                val primary = source[field] as? JsonObject ?: continue
                val primaryCursor = GitHubSavedReadProgress.recipeCursor(primary, issuer.name) ?: continue
                val options = (source[field.removeSuffix("_call") + "_options"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                val candidates = (options + primary).mapNotNull { recipe ->
                    val cursor = GitHubSavedReadProgress.recipeCursor(recipe, issuer.name) ?: return@mapNotNull null
                    if (cursor.view != primaryCursor.view || cursor.offset != primaryCursor.offset) return@mapNotNull null
                    recipe to cursor
                }
                // The native reader determines the smallest issued page. A positive
                // per-result estimate may admit that exact minimum only if the
                // measured replay and output ceilings allow it. Never invent a size.
                val minimumIssuedBytes = candidates.minOfOrNull { it.second.bytes } ?: continue
                val maximumBytes = if (maxReplayResultTokens > 0 && advisoryBytes < minimumIssuedBytes && capacityBytes >= minimumIssuedBytes) {
                    minimumIssuedBytes
                } else {
                    advisoryBytes
                }
                val progressingSavedRead = maxReplayResultTokens > 0 &&
                    admittedReplayTokens > 0 &&
                    issuer.callId.startsWith("saved-result-consume-") &&
                    GitHubSavedReadProgress.cursor(issuer.arguments)?.let { pageKey(issuer.name, it.value) in readPages } == true
                // Once an exact local page advances, choose the largest issued
                // continuation that fits the measured round. Keeping the initial
                // excerpt estimate forever can spend a full call on a few hundred
                // characters despite ample admitted replay space.
                val allowedBytes = if (capacityRefused || progressingSavedRead) maxOf(maximumBytes, capacityBytes) else maximumBytes
                val recipes = candidates.filter { it.second.bytes <= allowedBytes }.sortedByDescending { it.second.bytes }
                for ((recipe, _) in recipes) {
                    val name = (recipe["tool"] as? JsonPrimitive)?.content ?: continue
                    val issuedArguments = recipe["arguments"] as? JsonObject ?: continue
                    if (GitHubSavedReadProgress.cursor(issuedArguments) == null || name != issuer.name || GitHubOperationTool.operationName(name) == null) continue
                    val tool = tools.firstOrNull { it.name == name && it.modelVisible } ?: continue
                    val proposed = ProviderEvent.ToolCall("saved-result-consume-planning", name, issuedArguments)
                    val advanced = state?.advanceSavedRead(proposed, tool) ?: proposed
                    // A wide page can already cover many smaller issued cursors.
                    // The call-key cache knows only their starting offsets. Never
                    // spend a read on a covered offset while looking for a suffix.
                    if (advanced.localReadReason == "ALREADY_DELIVERED_RANGE") continue
                    val arguments = advanced.arguments
                    val selectedCursor = GitHubSavedReadProgress.cursor(arguments) ?: continue
                    val cursor = selectedCursor.value
                    if (capacityRefused) {
                        val refusedCursor = GitHubSavedReadProgress.cursor(issuer.arguments) ?: continue
                        if (selectedCursor.view != refusedCursor.view || selectedCursor.offset != refusedCursor.offset || selectedCursor.bytes <= refusedCursor.bytes) continue
                    }
                    if (ToolArgumentValidator.errors(arguments, tool.inputSchema).isNotEmpty() ||
                        state?.hasRead(name, cursor) == true ||
                        state?.capacityRefused(name, cursor) == true ||
                        capacityRefusals.any { it.page == pageKey(name, cursor) && selectedCursor.bytes <= it.bytes } ||
                        pageKey(name, cursor) in readPages
                    ) {
                        continue
                    }
                    val key = dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest("$name:$cursor").take(24)
                    val baseId = "saved-result-consume-$key"
                    // Failed attempts remain within the same allowance even if
                    // their replay rows are evicted before an exact local retry.
                    var callId = baseId
                    var retry = 0
                    while (state?.hasAttempt(callId) == true || calls.any { it.callId == callId }) callId = "$baseId-${++retry}"
                    return ProviderEvent.ToolCall(callId, name, arguments).also { state?.select(it) }
                }
            }
        }
        return null
    }

    /** Allocation prefers an exact native source body; only a provider acknowledgement proves delivery. */
    private fun initialSourcePageBytes(call: ProviderEvent.ToolCall, result: AgentToolResult): Int? {
        if (GitHubOperationTool.operationName(call.name) != "github_read" ||
            "view_cursor" in call.arguments ||
            result.callId != call.callId ||
            result.isError ||
            result.errorCode != null ||
            result.sharedResult ||
            result.toolCallBudgetExhausted ||
            result.outputBudgetExhausted ||
            result.combinedWorkBudgetExhausted
        ) {
            return null
        }
        val receipt = result.executionReceipt ?: return null
        if (listOf("requires_reconciliation", "requiresReconciliation").any { receipt[it] == JsonPrimitive(true) }) return null
        val proof = receipt["initial_source_page"] as? JsonObject ?: return null
        if (proof["schema"] != JsonPrimitive("github.initial-source-page.v1") ||
            proof["call_id"] != JsonPrimitive(call.callId) ||
            proof["tool"] != JsonPrimitive(call.name) ||
            receipt["saved_view_source_call_id"] != JsonPrimitive(call.callId) ||
            proof["source_sha256"] != receipt["saved_view_source_sha256"] ||
            listOf("scope_sha256", "source_sha256", "body_sha256").any { field ->
                (proof[field] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(ToolResultDeliveryProof::valid) != true
            }
        ) {
            return null
        }
        val body = envelope(result.content) ?: return null
        if (body["schema"] != JsonPrimitive("github.operation.v1") ||
            body["operation"] != JsonPrimitive("github_read") ||
            listOf("replay_compacted", "observationTruncated", "page_capacity_exceeded").any { body[it] == JsonPrimitive(true) } ||
            body["source_page"] != JsonPrimitive(true) &&
            body["data"]?.let(GitHubSourcePages::supports) != true
        ) {
            return null
        }
        val source = if (body["source_page"] == JsonPrimitive(true)) body else body["data"] as? JsonObject ?: return null
        if (call.arguments["commit_sha"]?.let { it != source["commit_sha"] } == true) return null
        val bytes = (proof["body_bytes"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in 1..GitHubResultViews.MAX_FIRST_PAGE_BYTES } ?: return null
        val serialized = ToolHandoffReceipt.payload(result.content)
        if (serialized.encodeToByteArray().size != bytes || proof["body_sha256"] != JsonPrimitive(dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(serialized))) return null
        return bytes
    }

    /** Native local pages and the pending first source page share the current bounded replay allowance. */
    fun savedPageResultAllowances(exchanges: List<AgentToolExchange>, consumedCallIds: Set<String>, maxReplayTokens: Int, defaultResultTokens: Int): Map<String, Int> {
        val available = (maxReplayTokens.toLong() - 512).coerceAtLeast(0).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        if (available == 0 || defaultResultTokens <= 0) return emptyMap()
        val pendingCallIds = ToolReplayEnvelopeBudget.pendingCallIds(exchanges)
        return buildMap {
            exchanges.forEach { exchange ->
                val results = exchange.results.groupBy { it.callId }
                exchange.calls.forEach callLoop@{ call ->
                    if (call.callId in consumedCallIds) return@callLoop
                    val result = results[call.callId]?.singleOrNull() ?: return@callLoop
                    if (call.callId in pendingCallIds) {
                        initialSourcePageBytes(call, result)?.let { bytes ->
                            val required = (bytes + 2) / 3
                            if (required <= available) put(call.callId, required)
                            return@callLoop
                        }
                    }
                    if (savedPageKey(call, result) == null) return@callLoop
                    val body = envelope(result.content) ?: return@callLoop
                    if (body["schema"] != JsonPrimitive("github.operation.v1") ||
                        body["replay_compacted"] == JsonPrimitive(true) ||
                        body["observationTruncated"] == JsonPrimitive(true)
                    ) {
                        return@callLoop
                    }
                    val cursor = GitHubSavedReadProgress.cursor((call.arguments["view_cursor"] as? JsonPrimitive)?.content.orEmpty()) ?: return@callLoop
                    // Native cursor capacity precedes app-added instructions. The
                    // final unprojected body must fit too; allowance is not a delivery proof.
                    val actualBytes = ToolHandoffReceipt.payload(result.content).encodeToByteArray().size
                    val measured = (result.executionReceipt?.get("saved_view_body_bytes") as? JsonPrimitive)?.intOrNull
                    val bytes = if (measured == actualBytes) actualBytes.toLong() else maxOf(cursor.bytes, actualBytes).toLong()
                    val required = ((bytes + 2) / 3).toInt()
                    if (required <= available) put(call.callId, required)
                }
            }
        }
    }

    fun envelope(content: ToolResultContent): JsonObject? = when (content) {
        is ToolResultContent.Json -> content.value as? JsonObject
        is ToolResultContent.Text -> runCatching { Json.parseToJsonElement(content.text) as? JsonObject }.getOrNull()
        else -> null
    }?.takeIf { (it["schema"] as? JsonPrimitive)?.content?.startsWith("github.") == true }

    fun compact(content: ToolResultContent, maxChars: Int, consumed: Boolean = false): ToolResultContent? {
        val source = envelope(content) ?: return null
        val controls = source.filterKeys { it in setOf("schema", "operation", "status", "local_page_complete", "continuation_call", "continuation_options", "remote_continuations", "correction_call", "source_recovery_call", "source_read_call", "previous_call_id", "metadata", "recovery_required", "recovery_action", "mutation_replay_allowed", "agent_instruction", "reason", "semantic_summary", "retained_original_complete", "source_result_sha256", "source_projection_delivered", "receipt_reference", "query_error", "source_coverage_advanced", "remote_dispatched") }
        val result = controls.toMutableMap()
        if (source["source_page"] == JsonPrimitive(true)) {
            // Immutable source rows already carry their revision, blob and range.
            // Repeated envelope metadata must not displace those exact characters.
            result.remove("metadata")
            result.remove("semantic_summary")
        }
        result["replay_compacted"] = JsonPrimitive(true)
        result["previously_delivered"] = JsonPrimitive(consumed)
        // The omitted page may never have reached the model. Recover that exact
        // page before offering any cursor that skips past its unread records.
        val completeSourceCorrection = source["operation"] == JsonPrimitive("github_read") &&
            source["local_page_complete"] == JsonPrimitive(true) &&
            source["recovery_action"] == JsonPrimitive("RECOVER_SOURCE_EVIDENCE") &&
            source["correction_call"] is JsonObject
        (source["recovery_call"] as? JsonObject)?.takeUnless { consumed || completeSourceCorrection }?.let { recovery ->
            result["continuation_call"] = recovery
            result.remove("continuation_options")
            source["recovery_options"]?.let { result["continuation_options"] = it }
            result.remove("remote_continuations")
            result["local_page_complete"] = JsonPrimitive(false)
            result["recovery_required"] = JsonPrimitive(true)
        }
        // Optional larger pages must not crowd out the small, exact recovery call.
        if (JsonObject(result).toString().length > maxChars) result.remove("continuation_options")
        if (!consumed && result["recovery_required"] == JsonPrimitive(true) && result["continuation_call"] is JsonObject && JsonObject(result).toString().length > maxChars) {
            // A diagnostic summary may itself exceed the replay window. Preserve
            // the issued unread-page cursor first, then fit useful summary facts.
            (result.remove("semantic_summary") as? JsonObject)?.let { summary ->
                val available = maxChars - JsonObject(result + ("semantic_summary" to JsonObject(emptyMap()))).toString().length + 2
                if (available > 0) {
                    val bounded = dev.chungjungsoo.gptmobile.data.github.GitHubSemanticSummary.bounded(summary, available)
                    if (JsonObject(result + ("semantic_summary" to bounded)).toString().length <= maxChars) result["semantic_summary"] = bounded
                }
            }
        }
        if (JsonObject(result).toString().length > maxChars && consumed && source["semantic_summary"] is JsonObject) {
            val summary = buildJsonObject {
                put("schema", "github.evidence-summary.v1")
                source["operation"]?.let { put("operation", it) }
                put("semantic_summary", requireNotNull(source["semantic_summary"]))
                source["receipt_reference"]?.let { put("receipt_reference", it) }
                put("previously_delivered", true)
            }
            if (summary.toString().length <= maxChars) return ToolResultContent.Json(summary)
        }
        // Never splice the middle of a cursor or a JSON argument object.
        if (JsonObject(result).toString().length > maxChars) {
            return ToolResultContent.Text(OMITTED_SAVED_RESULT)
        }
        if (source["source_page"] == JsonPrimitive(true)) {
            result["source_page"] = JsonPrimitive(true)
            source["commit_sha"]?.let { result["commit_sha"] = it }
            if (JsonObject(result).toString().length > maxChars) result.remove("commit_sha")
            // Preserve exact characters and their location even if the full file page was
            // evicted. The native recovery call still points at the start of the unread page.
            val rows = (source["items"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            val visible = mutableListOf<JsonObject>()
            for (row in rows) {
                val body = (row["content"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: break
                val start = (row["start_line"] as? JsonPrimitive)?.content?.toIntOrNull() ?: break
                fun excerpt(length: Int): JsonObject {
                    val prefix = body.take(length)
                    return JsonObject(
                        row + buildJsonObject {
                            put("content", prefix)
                            put("end_line", start + prefix.count { it == '\n' } - if (prefix.endsWith('\n')) 1 else 0)
                            if (length < body.length) put("range_end", false)
                        }
                    )
                }
                var low = 0
                var high = minOf(body.length, maxChars)
                var fit = -1
                while (low <= high) {
                    val mid = (low + high) ushr 1
                    val length = if (mid in 1 until body.length && body[mid].isLowSurrogate()) mid - 1 else mid
                    val trial = JsonObject(result + ("items" to JsonArray(visible + excerpt(length))))
                    if (trial.toString().length <= maxChars) {
                        fit = length
                        low = mid + 1
                    } else {
                        high = mid - 1
                    }
                }
                if (fit < 0 || fit == 0 && body.isNotEmpty()) break
                visible += excerpt(fit)
                if (fit < body.length) break
            }
            if (visible.isNotEmpty()) result["items"] = JsonArray(visible)
            if (JsonObject(result).toString().length <= maxChars) return ToolResultContent.Json(JsonObject(result))
            result.remove("source_page")
        }
        val preview = (source["data"] ?: source["fragments"] ?: source["message"])?.let { ReplayContentEncoding.preview(it, maxChars) }.orEmpty()
        val available = ((maxChars - JsonObject(result).toString().length - 32) / 6).coerceAtLeast(0)
        if (available > 0) result["unverified_preview"] = JsonPrimitive(preview.take(available))
        return ToolResultContent.Json(JsonObject(result))
    }

    fun repeated(call: ProviderEvent.ToolCall, exchanges: List<AgentToolExchange>, message: String, deliveredResultDigests: Map<String, String> = emptyMap()): AgentToolResult? {
        val operation = GitHubOperationTool.operationName(call.name) ?: return null
        GitHubDeliveredPage.reuse(call, exchanges, deliveredResultDigests)?.let { return it }
        val key = toolRepeatKey(call)
        val candidates = exchanges.asReversed().mapNotNull { exchange ->
            val ids = exchange.calls.filter { toolRepeatKey(it) == key }.mapTo(mutableSetOf()) { it.callId }
            exchange.results.lastOrNull { it.callId in ids && (!it.isError || !it.dispatched && it.errorCode in deterministicErrors) }
        }
        // A suppression is a reference to an observation, never a new observation
        // to wrap. Prefer its retained source when that source is still in replay.
        var previous = candidates.firstOrNull() ?: run {
            // A refused read has no remote result. Keep its last actual blocker available
            // when the identical request reaches the repeat limit.
            if (!dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(call.name, call.arguments)) return null
            val failures = exchanges.flatMap { exchange ->
                val ids = exchange.calls.filter { toolRepeatKey(it) == key }.mapTo(mutableSetOf()) { it.callId }
                exchange.results.filter { it.callId in ids }
            }
            val hasUncertainOutcome = failures.any { result ->
                result.dispatched ||
                    !result.isError ||
                    result.errorCode in ToolResultEnvelope.unknownOutcomeCodes ||
                    listOf("requires_reconciliation", "requiresReconciliation").any { result.executionReceipt?.get(it) == JsonPrimitive(true) }
            }
            if (failures.isEmpty() || hasUncertainOutcome) return null
            val blocked = failures.lastOrNull { !it.sharedResult && it.errorCode != null && it.errorCode != "NOT_DISPATCHED" } ?: failures.last()
            return AgentToolResult(
                call.callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("schema", "github.repeat.v1")
                        put("operation", operation)
                        put("status", "REPEAT_LIMIT")
                        put("prior_attempt_count", failures.size)
                        put("previous_call_id", blocked.callId)
                        put("previous_error_code", blocked.errorCode)
                        put("message", if (blocked.errorCode == "NOT_DISPATCHED") "Earlier identical requests were rejected before dispatch. Resolve the prior rejection before retrying." else message)
                        envelope(blocked.content)?.let { prior ->
                            for (field in listOf("correction_call", "recovery_call", "source_recovery_call")) prior[field]?.let { put(field, it) }
                        }
                    }
                ),
                isError = true,
                errorCode = "NOT_DISPATCHED",
                dispatched = false
            )
        }
        val visited = mutableSetOf<String>()
        while (envelope(previous.content)?.get("schema") == JsonPrimitive("github.repeat.v1") && visited.add(previous.callId)) {
            val sourceId = (envelope(previous.content)?.get("previous_call_id") as? JsonPrimitive)?.content ?: break
            previous = candidates.firstOrNull { it.callId == sourceId && it.callId !in visited } ?: break
        }
        if (previous.isError) return currentGitHubInvocationReceipt(previous.copy(callId = call.callId, dispatched = false, sharedResult = true, retainedContent = null, traceContent = null, searchValidationEvidence = null))
        return reusedObservation(call, previous, message, deliveredResultDigests)
    }

    /** Reuse the observation without losing the exact authorized local route to its unread body. */
    fun reusedObservation(
        call: ProviderEvent.ToolCall,
        previous: AgentToolResult,
        message: String,
        deliveredResultDigests: Map<String, String> = emptyMap(),
        details: JsonObject = JsonObject(emptyMap())
    ): AgentToolResult {
        val operation = requireNotNull(GitHubOperationTool.operationName(call.name))
        val original = envelope(previous.content)
        val repeated = original?.get("schema") == JsonPrimitive("github.repeat.v1")
        val delivered = if (repeated) {
            original?.get("source_projection_delivered") == JsonPrimitive(true)
        } else {
            original?.get("replay_compacted") != JsonPrimitive(true) &&
                original?.get("observationTruncated") != JsonPrimitive(true) &&
                ToolResultDeliveryProof.matches(previous, deliveredResultDigests)
        }
        val sourceCallId = previous.executionReceipt?.get("source_observation_call_id")
            ?: original?.get("previous_call_id")?.takeIf { repeated }
            ?: JsonPrimitive(previous.callId)
        return currentGitHubInvocationReceipt(
            AgentToolResult(
                call.callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("schema", "github.repeat.v1")
                        put("operation", operation)
                        put("status", "OBSERVATION_REUSED")
                        put("message", message)
                        put("previous_call_id", sourceCallId)
                        put("source_projection_delivered", delivered)
                        if (repeated) {
                            for (field in listOf("head_sha", "run_attempt", "covered_start_line", "covered_end_line")) original[field]?.let { put(field, it) }
                        }
                        details.forEach { (key, value) -> put(key, value) }
                        (previous.executionReceipt?.get("semantic_summary") ?: original?.get("semantic_summary"))?.let { put("semantic_summary", it) }
                        previous.executionReceipt?.get("retained_original_complete")?.let { put("retained_original_complete", it) }
                        (previous.executionReceipt?.get("source_result_sha256") ?: previous.executionReceipt?.get("saved_view_source_sha256") ?: original?.get("source_result_sha256"))?.let { put("source_result_sha256", it) }
                        original?.get("continuation_call")?.let { put("continuation_call", it) }
                        original?.get("remote_continuations")?.let { put("remote_continuations", it) }
                        original?.get("recovery_call")?.let { put("recovery_call", it) }
                        original?.get("recovery_options")?.let { put("recovery_options", it) }
                        original?.get("continuation_options")?.let { put("continuation_options", it) }
                        original?.get("source_recovery_call")?.let { put("source_recovery_call", it) }
                        if (!delivered && original?.get("recovery_call") is JsonObject) {
                            put("continuation_call", original.getValue("recovery_call"))
                            put("recovery_required", true)
                            put("previously_delivered", false)
                            original["recovery_options"]?.let { put("continuation_options", it) }
                        }
                        if (repeated) {
                            original?.get("retained_result_preview")?.let { put("retained_result_preview", it) }
                        } else {
                            put("retained_result_preview", previous.content.toString().take(1200))
                        }
                        put("recovery", "Use the exact continuation_call above when present. The earlier call already completed; no action was repeated. Use a different unread range for additional source evidence.")
                    }
                ),
                isError = false,
                dispatched = false,
                sharedResult = true,
                executionReceipt = JsonObject(previous.executionReceipt.orEmpty() + ("source_observation_call_id" to sourceCallId))
            )
        )
    }

    private val deterministicErrors = setOf("EVIDENCE_UNAVAILABLE", "INVALID_ARGUMENTS", "SAVED_VIEW_UNAVAILABLE", "SAVED_VIEW_WRONG_OPERATION", "SAVED_VIEW_CURSOR_ALTERED")
}
