package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.AgentToolResolver
import dev.chungjungsoo.gptmobile.data.agent.tool.EffectiveSearchEngine
import dev.chungjungsoo.gptmobile.data.agent.tool.MultiEngineSearchTool
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchMergePolicy
import dev.chungjungsoo.gptmobile.data.agent.tool.isWebSearchEngine
import dev.chungjungsoo.gptmobile.data.model.SearchSafeSearch
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class SearchTestProgress(val running: Boolean = false, val rows: List<String> = emptyList())

internal fun searchDiagnosticStatus(result: AgentToolResult?): SearchDiagnosticStatus {
    if (result == null) return SearchDiagnosticStatus.TIMEOUT
    val data = ((result.retainedContent ?: result.content) as? ToolResultContent.Json)?.value as? JsonObject
    val engine = (data?.get("engines") as? JsonArray)?.firstOrNull() as? JsonObject
    val code = (engine?.get("outcome") as? JsonPrimitive)?.content
        ?: result.errorCode
        ?: (data?.get("evidenceOutcome") as? JsonPrimitive)?.content
    if (code == null && !result.dispatched && result.isError) return SearchDiagnosticStatus.SETUP
    return SearchDiagnosticStatus.classify(code, (data?.get("results") as? JsonArray)?.size ?: 0, result.isError)
}

private fun elapsedSearchMillis(start: Long) = (System.nanoTime() - start).coerceAtLeast(0L) / 1_000_000L

internal fun SearchDiagnosticStatus.health(startNanos: Long) = ToolConnectionHealth(
    status = when (this) {
        SearchDiagnosticStatus.SUCCESS -> ToolConnectionHealthStatus.ONLINE
        SearchDiagnosticStatus.EMPTY, SearchDiagnosticStatus.THROTTLED -> ToolConnectionHealthStatus.LIMITED
        else -> ToolConnectionHealthStatus.OFFLINE
    },
    message = "$label · ${elapsedSearchMillis(startNanos)} ms",
    checkedAt = System.currentTimeMillis()
)

/** Explicit sample only. Keep the resolver's live grants and the normal per-provider argument adapter. */
internal suspend fun testApprovedEngines(
    resolver: AgentToolResolver,
    profileUid: String,
    consent: List<EffectiveSearchEngine>,
    safeSearch: suspend () -> SearchSafeSearch,
    report: (String) -> Unit
) {
    val available = resolver.resolve(profileUid, cachedCataloguesOnly = true, webEvidenceOnly = true)
        .filter { it.isWebSearchEngine() }
        .groupBy { it.connectionUid ?: "builtin-duckduckgo" }
    val sample = buildJsonObject {
        put("query", "Toronto Public Library")
        put("maxResults", 1)
        put("totalResults", 1)
    }
    for (item in consent.distinctBy { it.id }) {
        val engines = available[item.id].orEmpty()
        if (!item.authorized || engines.isEmpty()) {
            report("${item.name} · ${SearchDiagnosticStatus.SETUP.label}")
            continue
        }
        for (engine in engines) {
            currentCoroutineContext().ensureActive()
            val start = System.nanoTime()
            val status = try {
                withTimeoutOrNull(20_000) {
                    if (engine.operationEffect != ToolOperationEffect.READ_ONLY ||
                        engine.requiresPrivateServiceConsent ||
                        engine.canReuseResult?.invoke() != true ||
                        engine.canExecuteArguments?.invoke(sample) == false
                    ) {
                        SearchDiagnosticStatus.SETUP
                    } else {
                        val policy = SearchMergePolicy(
                            fetchLimitPerEngine = 1,
                            totalResultLimit = 1,
                            reuseIdenticalRequests = false,
                            recoverTransientReadMembers = false,
                            safeSearch = safeSearch()
                        )
                        searchDiagnosticStatus(
                            MultiEngineSearchTool(listOf(engine), policy = policy).execute("settings-${UUID.randomUUID()}", sample)
                        )
                    }
                } ?: SearchDiagnosticStatus.TIMEOUT
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                SearchDiagnosticStatus.UNAVAILABLE
            }
            val name = if (engines.size > 1) "${item.name} · ${engine.realToolName}" else item.name
            report("$name · ${status.label} · ${elapsedSearchMillis(start)} ms")
        }
    }
}
