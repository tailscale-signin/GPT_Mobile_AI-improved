package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.agent.tool.canonicalSearchUrl
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Turn-local acquisition leases. A lease describes work; it grants no tool permission or budget. */
internal class ResearchAssignmentLedger<T>(private val capacity: Int = 128) {
    enum class State { SEARCHING, READING, COMPLETE, UNAVAILABLE, CANCELLED }

    data class Lease internal constructor(val number: Int, val label: String, internal val key: String)
    data class Observation(val lease: Lease, val state: State, val sources: Int = 0, val pages: Int = 0)

    private val assignments = linkedMapOf<String, Observation>()
    private val results = linkedMapOf<String, CompletableDeferred<T?>>()
    private val pageOwners = linkedMapOf<String, Int>()
    private var sequence = 0

    init {
        require(capacity in 1..256)
    }

    /** Exact request identity includes filters, language, mode and route. Similar queries stay distinct. */
    @Synchronized fun claim(route: String, request: JsonObject, label: String): Lease? {
        val key = route + "\n" + canonical(request)
        if (key.length > 32_768 || key in assignments || assignments.size >= capacity) return null
        val lease = Lease(++sequence, label.take(160), key)
        assignments[key] = Observation(lease, State.SEARCHING)
        results[key] = CompletableDeferred()
        return lease
    }

    /** Join only this exact, turn-local assignment. A waiting consumer cannot cancel the owner. */
    suspend fun await(route: String, request: JsonObject): T? {
        val pending = synchronized(this) { results[route + "\n" + canonical(request)] } ?: return null
        return pending.await()
    }

    /** One assignment owns the first read; native reader sharing and the final corpus retain its evidence. */
    @Synchronized fun claimPage(lease: Lease, url: String): Boolean {
        if (assignments[lease.key]?.lease != lease || assignments[lease.key]?.state !in setOf(State.SEARCHING, State.READING)) return false
        val key = canonicalSearchUrl(url)
        if (key.isBlank() || key in pageOwners || pageOwners.size >= 400) return false
        pageOwners[key] = lease.number
        return true
    }

    @Synchronized fun reading(lease: Lease) {
        val current = assignments[lease.key]?.takeIf { it.lease == lease && it.state == State.SEARCHING } ?: return
        assignments[lease.key] = current.copy(state = State.READING)
    }

    @Synchronized fun finish(lease: Lease, state: State, sources: Int = 0, pages: Int = 0, result: T? = null) {
        require(state in setOf(State.COMPLETE, State.UNAVAILABLE, State.CANCELLED))
        val current = assignments[lease.key]?.takeIf { it.lease == lease && it.state in setOf(State.SEARCHING, State.READING) } ?: return
        assignments[lease.key] = current.copy(state = state, sources = sources.coerceAtLeast(0), pages = pages.coerceIn(0, sources.coerceAtLeast(0)))
        results[lease.key]?.complete(result)
    }

    @Synchronized fun observations(): List<Observation> = assignments.values.toList()

    private fun canonical(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> JsonObject(value.toSortedMap().mapValues { canonical(it.value) })
        is JsonArray -> JsonArray(value.map(::canonical))
        else -> value
    }
}
