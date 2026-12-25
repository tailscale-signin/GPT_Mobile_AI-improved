package dev.chungjungsoo.gptmobile.data.agent

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal class ToolMetadataBudgetExceeded(val code: String, cause: Throwable? = null) : IllegalStateException("$code: The original task's metadata allowance is unavailable; this metadata request was not dispatched.", cause)

/** Metadata requests have their own units; they cannot borrow logical calls or renew a task clock. */
internal class ToolMetadataBudget(
    requestLimit: Int,
    runtimeMillis: Long,
    private val checkpoint: ToolCallBudgetCheckpoint? = null,
    private val now: () -> Long = System::currentTimeMillis
) {
    internal data class State(val limit: Int, val used: Int, val deadlineAtMillis: Long) {
        fun json(): JsonObject = buildJsonObject {
            put("version", 1)
            put("request_limit", limit)
            put("requests_reserved", used)
            put("deadline_at_ms", deadlineAtMillis)
        }

        companion object {
            fun from(value: JsonObject): State {
                require(value["version"] == JsonPrimitive(1))
                val limit = requireNotNull((value["request_limit"] as? JsonPrimitive)?.intOrNull).also { require(it >= 0) }
                val used = requireNotNull((value["requests_reserved"] as? JsonPrimitive)?.intOrNull).also { require(it >= 0) }
                val deadline = requireNotNull((value["deadline_at_ms"] as? JsonPrimitive)?.longOrNull).also { require(it >= 0) }
                return State(limit, used, deadline)
            }
        }
    }

    private val lock = Mutex()

    @Volatile private var state = State(requestLimit.also { require(it >= 0) }, 0, deadline(now(), runtimeMillis))
    val knownDeadlineExpired: Boolean get() = now() >= state.deadlineAtMillis

    /** Only an accepted parent deadline narrows retained task state; a joining caller never renews it. */
    suspend fun narrowDeadline(remainingMillis: Long) = lock.withLock {
        state = state.copy(deadlineAtMillis = minOf(state.deadlineAtMillis, deadline(now(), remainingMillis)))
        state = checkpoint?.metadataState(state, now(), reserve = false) ?: state
    }

    suspend fun snapshot(): State = lock.withLock {
        (checkpoint?.metadataState(state, now(), reserve = false) ?: state).also { state = it }
    }

    suspend fun remainingMillis(): Long = (snapshot().deadlineAtMillis - now()).coerceAtLeast(0)

    suspend fun requireAvailable() {
        val current = snapshot()
        requireAvailable(current, now())
    }

    /** Called at each metadata HTTP send, including retries; an unknown attempt remains reserved. */
    suspend fun reserveRequest(): State = lock.withLock {
        state = if (checkpoint != null) {
            checkpoint.metadataState(state, now(), reserve = true)
        } else {
            requireAvailable(state, now())
            state.copy(used = state.used + 1)
        }
        state
    }

    companion object {
        private fun deadline(now: Long, remaining: Long): Long = now + remaining.coerceIn(0, Long.MAX_VALUE - now)

        internal fun requireAvailable(state: State, now: Long) {
            if (now >= state.deadlineAtMillis) throw ToolMetadataBudgetExceeded("TOOL_METADATA_DEADLINE_REACHED")
            if (state.used >= state.limit) throw ToolMetadataBudgetExceeded("TOOL_METADATA_REQUEST_LIMIT")
        }
    }
}

/** Shared by nested tools; a freshly created child budget cannot replace the originating owner. */
internal class ToolMetadataBudgetScope(val budget: ToolMetadataBudget) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ToolMetadataBudgetScope>
}
