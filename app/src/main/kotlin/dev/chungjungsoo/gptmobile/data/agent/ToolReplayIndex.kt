package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryOwner
import dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryPressure
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Per-run navigation over immutable evidence. Reuses work for unchanged pairs;
 * current delivery state and the final provider serializer still own admission.
 * Pressure may detach derived caches concurrently, but never the caller's snapshot.
 */
internal class ToolReplayIndex(
    private val maximumExchanges: Int = 1024,
    private val maximumRetainedTokens: Int = 262_144
) : IntelligenceMemoryOwner {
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

    // One runner owns the mutable contents. The pressure callback only swaps the
    // reference, so it never waits for hashing or mutates an in-flight projection.
    private class CacheState(version: Long) {
        val segments = IdentityHashMap<AgentToolExchange, Segment>()
        var previous = emptyList<AgentToolExchange>()
        var current = Snapshot(version, emptyList(), 0)
        var control: Triple<Long, Pair<Boolean, String?>, ReplayControl>? = null
        var projected: Pair<Request, ReplayProjection>? = null
    }

    private val version = AtomicLong()
    private val state = AtomicReference<CacheState?>()
    private var builtRows = 0L
    private var reusedRows = 0L
    private var projectionHits = 0L

    init {
        require(maximumExchanges in 1..4096)
        require(maximumRetainedTokens in 1..1_048_576)
        IntelligenceMemoryPressure.register(this)
    }

    private fun cacheState(): CacheState {
        state.get()?.let { return it }
        val created = CacheState(version.incrementAndGet())
        // Only the owning runner installs state; pressure may detach it at any time.
        return if (state.compareAndSet(null, created)) created else state.get() ?: created
    }

    override fun releaseOptionalMemory(): Long {
        state.getAndSet(null)
        // These are shared references, not exclusively owned body allocations.
        return 0L
    }

    fun snapshot(exchanges: List<AgentToolExchange>, cache: ToolExchangeCompactor.RenderCache): Snapshot {
        val retainedState = cacheState()
        val countFits = exchanges.size <= maximumExchanges && exchanges.sumOf { it.results.size.toLong() + it.calls.size } <= 8192
        var changed = retainedState.previous.size != exchanges.size || retainedState.previous.indices.any { it >= exchanges.size || retainedState.previous[it] !== exchanges[it] }
        val active = IdentityHashMap<AgentToolExchange, Segment>()
        val selected = exchanges.map { exchange ->
            val retained = retainedState.segments[exchange]?.takeIf { it.matches(exchange) }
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
                    val fingerprint = ReplayUtf8.observe("${call?.name ?: result.callId}|${call?.arguments}|${result.isError}|${result.errorCode}|${measurement.digest}").sha256
                    Row(call, result, measurement, fingerprint)
                }
                builtRows += rows.size
                Segment(calls, results, rows, calls.sumOf { call -> ContextTokenEstimate.estimate((call.originalInvocation?.name ?: call.name) + (call.originalInvocation?.arguments ?: call.arguments).toString()).toLong() + 24 })
            }
            if (countFits) active[exchange] = segment
            segment
        }
        val result = if (changed) {
            Snapshot(version.incrementAndGet(), selected.flatMap { it.rows }, selected.sumOf { it.metadataTokens })
        } else {
            retainedState.current
        }
        // A token estimate is a logical retention ceiling, not measured heap usage.
        // Unmeasured distinct retained bodies must not be pinned by this optional index.
        val hasUnmeasuredBody = result.rows.any { row -> row.result.retainedContent?.let { it !== row.result.content } == true }
        if (!countFits || result.tokens > maximumRetainedTokens || hasUnmeasuredBody) {
            state.compareAndSet(retainedState, null)
            return result
        }
        retainedState.segments.clear()
        retainedState.segments.putAll(active)
        if (changed) {
            retainedState.current = result
            retainedState.previous = exchanges.toList()
            retainedState.control = null
            retainedState.projected = null
        }
        return result
    }

    fun control(version: Long, githubTask: Boolean, task: String?, create: () -> ReplayControl): ReplayControl {
        val retainedState = state.get()?.takeIf { it.current.version == version }
        val key = githubTask to task
        retainedState?.control?.takeIf { it.first == version && it.second == key }?.let { return it.third }
        return create().also { if (retainedState?.current?.version == version && state.get() === retainedState) retainedState.control = Triple(version, key, it) }
    }

    fun projection(request: Request): ReplayProjection? = state.get()?.takeIf { it.current.version == request.version }?.projected?.takeIf { it.first == request }?.second?.also { projectionHits++ }

    fun retain(request: Request, projection: ReplayProjection) {
        val retainedState = state.get()?.takeIf { it.current.version == request.version } ?: return
        if (projection.compactedTokens <= maximumRetainedTokens) retainedState.projected = request to projection
    }

    fun work(): Map<String, Long> = mapOf("indexed_results" to builtRows, "reused_results" to reusedRows, "projection_hits" to projectionHits, "retained_exchanges" to (state.get()?.segments?.size?.toLong() ?: 0L))
}
