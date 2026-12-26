package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.researchCaptureCachingAllowed
import dev.chungjungsoo.gptmobile.data.permissions.PersonalDataContext
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Reserve a physical query once for equal, separately authorized turns. Only public previews
 * can cross the boundary. Each caller ranks them and runs its own authorized helpers and reads.
 */
class SharedTurnSearch internal constructor(
    private val broker: SharedToolCallBroker,
    private val scope: String,
    private val revision: suspend () -> String = { "" },
    private val authorized: suspend () -> Boolean
) {
    internal fun scoped(policy: SearchMergePolicy, configurationRevision: suspend () -> String) =
        SharedTurnSearch(broker, researchHash("$scope|$policy"), configurationRevision, authorized)

    internal suspend fun acquire(callId: String, arguments: JsonObject, execute: suspend () -> AgentToolResult): AgentToolResult {
        val context = currentCoroutineContext()
        val effort = context[AdaptiveWebSearch]
        val query = (arguments["query"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        val freshness = AuthoritativeSearchEvidence.freshnessMillis(query)
        if (query.isBlank() ||
            freshness <= 0L ||
            effort?.searchAllowed == false ||
            context[PersonalDataContext]?.snapshot()?.isNotEmpty() == true ||
            !researchCaptureCachingAllowed() ||
            arguments.keys.any { it !in fields }
        ) {
            return execute()
        }
        if (!authorized()) throw SecurityException("Tool permission changed")
        val captured = revision()
        val discovery = context[OfficialDiscovery]?.domains.orEmpty().sorted()
        val key = researchHash("$scope|$captured|${effort?.effort}|$discovery")
        var original: AgentToolResult? = null
        val shared = broker.executeShared(key, "builtin:search-previews", callId, arguments, inFlightOnly = freshness < 30_000L) {
            val result = execute()
            original = result
            publicPreviews(result)
        }
        if (!authorized() || revision() != captured || context[PersonalDataContext]?.snapshot()?.isNotEmpty() == true) {
            throw SecurityException("Tool permission changed")
        }
        original?.let { return it }
        effort?.query()
        if (!shared.isError) effort?.reused(1)
        return shared.copy(
            executionReceipt = buildJsonObject {
                put("schema", "gptmobile.retained-search.v1")
                put("call_id", callId)
                put("dispatched", false)
                put("dispatchedAttemptCount", 0)
                if (shared.isError && shared.errorCode in setOf("CHALLENGE", "PROVIDER_COOLDOWN", "RATE_LIMITED")) {
                    put("providerCount", 1)
                    shared.executionReceipt?.get("cooldownUntil")?.let { put("cooldownUntil", it) }
                }
            }
        )
    }

    private fun publicPreviews(result: AgentToolResult): AgentToolResult {
        val body = (result.content as? ToolResultContent.Json)?.value as? JsonObject
        val sources = normalizedSearchSources(body)
        if (result.isError ||
            result.errorCode != null ||
            result.toolCallBudgetExhausted ||
            result.outputBudgetExhausted ||
            result.combinedWorkBudgetExhausted ||
            result.personalData.isNotEmpty() ||
            result.media.isNotEmpty() ||
            result.savedPageReading != null ||
            (body?.get("merge") as? JsonObject)?.get("partial") == JsonPrimitive(true) ||
            SearchFailureRecovery.requiresReconciliation(result) ||
            SearchFailureRecovery.settledReadEvidenceVeto(result) ||
            sources.isEmpty() ||
            !AuthoritativeSearchEvidence.cacheable(sources)
        ) {
            return AgentToolResult(
                result.callId,
                ToolResultContent.Text("No reusable search previews were available."),
                true,
                errorCode = result.errorCode?.takeIf { it in setOf("CHALLENGE", "PROVIDER_COOLDOWN", "RATE_LIMITED", "RETRIEVAL_BUDGET_EXHAUSTED") }
                    ?: "SHARED_READ_UNAVAILABLE",
                dispatched = false,
                executionReceipt = result.executionReceipt?.get("cooldownUntil")?.let { buildJsonObject { put("cooldownUntil", it) } }
            )
        }
        val previews = sources.map { source ->
            JsonObject(source.filter { (key, value) -> key in previewFields && value is JsonPrimitive })
        }
        return AgentToolResult(
            result.callId,
            ToolResultContent.Json(buildJsonObject { put("sources", JsonArray(previews)) }),
            false,
            dispatched = false
        )
    }

    private companion object {
        val fields = setOf("query", "maxResults", "totalResults", "includeDomains", "excludeDomains", "recencyDays")
        val previewFields = setOf("url", "title", "snippet", "publishedDate", "publishedAt", "retrieved_at", "partial", "engine", "originalUrl", "syndicatedFrom", "canonicalUrl", "publisher")
    }
}
