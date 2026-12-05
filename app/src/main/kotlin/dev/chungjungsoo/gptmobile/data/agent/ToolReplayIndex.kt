package dev.chungjungsoo.gptmobile.data.agent

import java.security.MessageDigest
import java.util.IdentityHashMap

/**
 * Per-run navigation over immutable evidence. Reuses work for unchanged pairs;
 * current delivery state and the final provider serializer still own admission.
 */
internal class ToolReplayIndex(private val maximumExchanges: Int = 1024) {
    class Row(val call: ProviderEvent.ToolCall?, val result: AgentToolResult, val measurement: ToolExchangeCompactor.Measurement, val fingerprint: String) {
        private var rankedTask: String? = null
        private var rank: Int? = null
        fun score(task: String, calculate: () -> Int): Int {
            if (rankedTask == task) rank?.let { return it }
            return calculate().also {
                rankedTask = task
                rank = it
            }
        }
    }
    data class Snapshot(val version: Long, val rows: List<Row>, val metadataTokens: Long) {
        val tokens: Int get() = (metadataTokens + rows.sumOf { it.measurement.tokens.toLong() + 24 }).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
    private data class Segment(val calls: List<ProviderEvent.ToolCall>, val results: List<AgentToolResult>, val rows: List<Row>, val metadataTokens: Long) {
        fun matches(exchange: AgentToolExchange) = calls.size == exchange.calls.size &&
            results.size == exchange.results.size &&
            calls.indices.all { calls[it] === exchange.calls[it] } &&
            results.indices.all { results[it] === exchange.results[it] }
    }
    data class Request(
        val version: Long,
        val replayTokens: Int,
        val resultTokens: Int,
        val githubTask: Boolean,
        val task: String?,
        val consumed: Set<String>,
        val delivered: Map<String, String>,
        val requiredPages: Map<String, String?>,
        val priority: Set<String>,
        val retainedControl: ReplayControl?
    )
    private val segments = IdentityHashMap<AgentToolExchange, Segment>()
    private var previous = emptyList<AgentToolExchange>()
    private var current = Snapshot(0, emptyList(), 0)
    private var control: Triple<Long, Pair<Boolean, String?>, ReplayControl>? = null
    private var projected: Pair<Request, ReplayProjection>? = null
    private var builtRows = 0L
    private var reusedRows = 0L
    private var projectionHits = 0L
    private var cacheable = true

    init {
        require(maximumExchanges in 1..4096)
    }

    fun snapshot(exchanges: List<AgentToolExchange>, cache: ToolExchangeCompactor.RenderCache): Snapshot {
        cacheable = exchanges.size <= maximumExchanges && exchanges.sumOf { it.results.size.toLong() + it.calls.size } <= 8192
        var changed = previous.size != exchanges.size || previous.indices.any { it >= exchanges.size || previous[it] !== exchanges[it] }
        val active = IdentityHashMap<AgentToolExchange, Segment>()
        val selected = exchanges.map { exchange ->
            val retained = segments[exchange]?.takeIf { it.matches(exchange) }
            val segment = if (retained != null) {
                reusedRows += retained.rows.size
                retained
            } else {
                changed = true
                val calls = exchange.calls.toList()
                val results = exchange.results.toList()
                val byId = calls.associateBy { it.callId }
                val rows = results.map { result ->
                    val call = byId[result.callId]
                    val measurement = cache.measure(result.content)
                    val fingerprint = MessageDigest.getInstance("SHA-256").digest("${call?.name ?: result.callId}|${call?.arguments}|${result.isError}|${result.errorCode}|${measurement.digest}".toByteArray()).joinToString("") { "%02x".format(it) }
                    Row(call, result, measurement, fingerprint)
                }
                builtRows += rows.size
                Segment(calls, results, rows, calls.sumOf { call -> ContextTokenEstimate.estimate((call.originalInvocation?.name ?: call.name) + (call.originalInvocation?.arguments ?: call.arguments).toString()).toLong() + 24 })
            }
            if (cacheable) active[exchange] = segment
            segment
        }
        segments.clear()
        segments.putAll(active)
        if (!cacheable) {
            val result = Snapshot(current.version + 1, selected.flatMap { it.rows }, selected.sumOf { it.metadataTokens })
            current = Snapshot(result.version, emptyList(), 0)
            previous = emptyList()
            control = null
            projected = null
            return result
        }
        if (changed) {
            current = Snapshot(current.version + 1, selected.flatMap { it.rows }, selected.sumOf { it.metadataTokens })
            previous = exchanges.toList()
            control = null
            projected = null
        }
        return current
    }

    fun control(version: Long, githubTask: Boolean, task: String?, create: () -> ReplayControl): ReplayControl {
        val key = githubTask to task
        control?.takeIf { it.first == version && it.second == key }?.let { return it.third }
        return create().also { if (cacheable) control = Triple(version, key, it) }
    }

    fun projection(request: Request): ReplayProjection? = projected?.takeIf { cacheable && it.first == request }?.second?.also { projectionHits++ }
    fun retain(request: Request, projection: ReplayProjection) {
        if (cacheable) projected = request to projection
    }
    fun work(): Map<String, Long> = mapOf("indexed_results" to builtRows, "reused_results" to reusedRows, "projection_hits" to projectionHits, "retained_exchanges" to segments.size.toLong())
}
