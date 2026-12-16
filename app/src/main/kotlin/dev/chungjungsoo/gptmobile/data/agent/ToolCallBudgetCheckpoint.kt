package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** A protected per-request allowance. Reserve before dispatch; an uncertain slot stays spent. */
class ToolCallBudgetCheckpoint(
    scope: String,
    private val read: suspend () -> JsonObject?,
    private val write: suspend (JsonObject) -> Unit,
    private val hasRecord: suspend () -> Boolean = { false }
) {
    private val lock = locks[(scope.hashCode() and Int.MAX_VALUE) % locks.size]

    suspend fun initialize(limit: Int, explicitRenewalId: String? = null, previouslyDispatched: Int = 0): Int = lock.withLock {
        require(explicitRenewalId == null || explicitRenewalId.isNotBlank() && explicitRenewalId.length <= 256)
        val previous = read()
        check(previous != null || !hasRecord()) { "The existing tool allowance is unreadable; it cannot be reset automatically." }
        if (previous != null) validateForInitialization(previous)
        val priorRenewal = previous?.get("renewal")?.let(::renewalIdentity)
        val retired = previous?.get("retired_renewals")?.let { value ->
            require(value is JsonArray && value.size <= MAX_RETIRED_RENEWALS)
            value.map(::renewalIdentity).also { ids ->
                require(ids.size == ids.toSet().size && priorRenewal != null && priorRenewal !in ids)
            }
        }.orEmpty()
        val renewed = explicitRenewalId != null && explicitRenewalId != priorRenewal
        if (renewed) {
            check(explicitRenewalId !in retired) { "A retired tool allowance renewal cannot be replayed." }
            check(priorRenewal == null || retired.size < MAX_RETIRED_RENEWALS) { "Tool allowance renewal history is full; a new task is required." }
        }
        val state = if (previous == null || renewed) {
            buildJsonObject {
                put("version", 1)
                put("limit", limit.coerceAtLeast(0))
                put("used", if (renewed) 0 else previouslyDispatched.coerceAtLeast(0))
                explicitRenewalId?.let { put("renewal", it) }
                if (renewed && priorRenewal != null) {
                    put("retired_renewals", JsonArray((retired + priorRenewal).map { JsonPrimitive(it) }))
                }
            }.also { write(it) }
        } else {
            previous
        }
        used(state)
    }

    suspend fun acquire(limit: Int): Int? = lock.withLock {
        val state = checkNotNull(read()) { "Tool budget checkpoint is unavailable; no action may be dispatched." }
        val used = used(state)
        val accepted = requireNotNull((state["limit"] as? JsonPrimitive)?.intOrNull).also { require(it >= 0) }
        if (used >= minOf(accepted, limit.coerceAtLeast(0))) return@withLock null
        val next = used + 1
        write(JsonObject(state + ("used" to JsonPrimitive(next))))
        next
    }

    /** The same protected task row owns a separate metadata-request counter and absolute clock. */
    internal suspend fun metadataState(proposed: ToolMetadataBudget.State, now: Long, reserve: Boolean): ToolMetadataBudget.State = lock.withLock {
        val row = checkNotNull(read()) { "Tool budget checkpoint is unavailable; no metadata may be dispatched." }
        used(row) // Validate the established task checkpoint before extending its typed counters.
        check(row["version"] != JsonPrimitive(2) || row["metadata_requests"] is JsonObject) { "The retained metadata allowance is unreadable; it cannot be renewed." }
        val retained = row["metadata_requests"]?.takeUnless { it == JsonNull }?.let { ToolMetadataBudget.State.from(it as? JsonObject ?: error("Invalid metadata allowance")) }
        val current = if (retained == null) {
            proposed
        } else {
            retained.copy(
                limit = minOf(retained.limit, proposed.limit),
                deadlineAtMillis = minOf(retained.deadlineAtMillis, proposed.deadlineAtMillis)
            )
        }
        // A refused send must still retain a newly narrowed shared allowance.
        // Otherwise an older worker could spend the previous limit or deadline.
        val refusal = if (reserve) {
            try {
                ToolMetadataBudget.requireAvailable(current, now)
                null
            } catch (failure: ToolMetadataBudgetExceeded) {
                failure
            }
        } else {
            null
        }
        val next = if (reserve && refusal == null) current.copy(used = current.used + 1) else current
        if (row["metadata_requests"] != next.json()) write(JsonObject(row + mapOf("version" to JsonPrimitive(maxOf(2, (row["version"] as JsonPrimitive).intOrNull ?: 2)), "metadata_requests" to next.json())))
        if (refusal != null) throw refusal
        next
    }

    /** Serialize projection and accounting before delivery; another worker cannot reuse spent bytes. */
    internal suspend fun <T> withResultAllowance(limit: Int, project: (Int) -> Pair<T, Int>): T = lock.withLock {
        val row = checkNotNull(read()) { "Tool budget checkpoint is unavailable; no result allowance may be renewed." }
        val callsUsed = used(row)
        val retained = row["result_bytes"]
        check(row["version"] != JsonPrimitive(3) || retained is JsonObject) { "The retained result allowance is unreadable; it cannot be renewed." }
        val accepted: Int
        val spent: Int
        if (retained == null) {
            accepted = limit.coerceAtLeast(0)
            // A legacy resumed task has no trustworthy byte counter. It may still
            // consume retained evidence or independently funded source projections.
            spent = if (callsUsed == 0) 0 else accepted
        } else {
            val prior = resultAllowance(retained)
            spent = prior.spent
            accepted = minOf(prior.limit, prior.effective, limit.coerceAtLeast(0))
        }
        val available = (accepted.toLong() - spent).coerceAtLeast(0).toInt()
        val (result, charged) = project(available)
        require(charged in 0..available)
        val next = buildJsonObject {
            put("version", 1)
            put("limit", maxOf(accepted, spent))
            put("used", spent + charged)
            put("effective_limit", accepted)
        }
        if (row["result_bytes"] != next) write(JsonObject(row + mapOf("version" to JsonPrimitive(3), "result_bytes" to next, "metadata_requests" to (row["metadata_requests"] ?: JsonNull))))
        result
    }

    internal suspend fun remainingResultBytes(limit: Int): Int = withResultAllowance(limit) { it to 0 }

    private data class ResultAllowance(val limit: Int, val spent: Int, val effective: Int)

    private fun resultAllowance(value: kotlinx.serialization.json.JsonElement): ResultAllowance {
        require(value is JsonObject && value["version"] == JsonPrimitive(1))
        val limit = requireNotNull((value["limit"] as? JsonPrimitive)?.intOrNull).also { require(it >= 0) }
        val spent = requireNotNull((value["used"] as? JsonPrimitive)?.intOrNull).also { require(it in 0..limit) }
        val effective = requireNotNull((value["effective_limit"] as? JsonPrimitive)?.intOrNull).also { require(it in 0..limit) }
        return ResultAllowance(limit, spent, effective)
    }

    private fun validateForInitialization(state: JsonObject) {
        used(state)
        requireNotNull((state["limit"] as? JsonPrimitive)?.intOrNull).also { require(it >= 0) }
        state["metadata_requests"]?.takeUnless { it == JsonNull }?.let {
            ToolMetadataBudget.State.from(it as? JsonObject ?: error("Invalid metadata allowance"))
        }
        state["result_bytes"]?.let(::resultAllowance)
    }

    private fun renewalIdentity(value: kotlinx.serialization.json.JsonElement): String {
        require(value is JsonPrimitive && value.isString)
        return value.content.also { require(it.isNotBlank() && it.length <= 256) }
    }

    private fun used(state: JsonObject): Int {
        require(state["version"] in setOf(JsonPrimitive(1), JsonPrimitive(2), JsonPrimitive(3))) { "Unsupported tool budget checkpoint." }
        if (state["version"] == JsonPrimitive(2)) require(state["metadata_requests"] is JsonObject) { "The retained metadata allowance is unreadable; it cannot be renewed." }
        if (state["version"] == JsonPrimitive(3)) {
            require(state["result_bytes"] is JsonObject) { "The retained result allowance is unreadable; it cannot be renewed." }
            require(state["metadata_requests"] is JsonObject || state["metadata_requests"] == JsonNull) { "The retained metadata initialization state is unreadable; it cannot be renewed." }
        }
        return requireNotNull((state["used"] as? JsonPrimitive)?.intOrNull).also { require(it >= 0) }
    }

    companion object {
        private const val MAX_RETIRED_RENEWALS = 256
        private val locks = Array(64) { Mutex() }
        private data class MemoryKey(val chatId: Int, val binding: String)
        private class MemoryState(var value: JsonObject? = null, var deleted: Boolean = false)
        private val memoryLock = Any()
        private val memoryStates = mutableMapOf<MemoryKey, MemoryState>()

        /** Includes registered workers and tombstones without exposing or creating counter data. */
        fun hasInMemoryAllowance(chatId: Int, binding: String): Boolean {
            require(chatId > 0 && binding.isNotBlank())
            return synchronized(memoryLock) { memoryStates.containsKey(MemoryKey(chatId, binding)) }
        }

        /** Temporary conversations share counters in this process without retaining a disk record. */
        fun inMemory(chatId: Int, binding: String): ToolCallBudgetCheckpoint {
            require(chatId > 0 && binding.isNotBlank())
            // Register before initialization so cleanup also closes a worker that
            // was created earlier but has not reserved its first allowance yet.
            val state = synchronized(memoryLock) { memoryStates.getOrPut(MemoryKey(chatId, binding)) { MemoryState() } }
            return ToolCallBudgetCheckpoint(
                scope = "memory:$chatId:$binding",
                read = { synchronized(memoryLock) { state.value } },
                write = { value ->
                    synchronized(memoryLock) {
                        check(!state.deleted) { "The conversation's tool allowance was cleared; no stale worker may recreate it." }
                        state.value = value
                    }
                },
                hasRecord = { synchronized(memoryLock) { state.deleted || state.value != null } }
            )
        }

        /** Discard counters and fence known bindings; a genuinely new task in this chat remains possible. */
        fun clearInMemoryChat(chatId: Int) {
            require(chatId > 0)
            synchronized(memoryLock) {
                memoryStates.forEach { (key, state) ->
                    if (key.chatId == chatId) {
                        state.value = null
                        state.deleted = true
                    }
                }
            }
        }
    }
}
