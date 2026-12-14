package dev.chungjungsoo.gptmobile.data.github

import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Monotonic, metadata-only spans. A span observes work; it never establishes acceptance. */
internal class GitHubEvidencePhase(
    private val clock: () -> Long = System::nanoTime,
    private val trace: (Kind) -> (() -> Unit)? = { null },
    private val observe: (JsonObject) -> Unit
) {
    enum class Kind { RECEIPT_SNAPSHOT, APPROVAL_RESOLUTION, CHECKLIST_EVALUATION, PROTECTED_LOAD, QUALIFICATION, LEDGER_PROJECTION, CHECKPOINT_SERIALIZATION, CHECKPOINT_VAULT_WRITE, CHECKPOINT_PUBLICATION, CHECKPOINT_PERSISTENCE, CATALOG_PLANNING, SCHEDULER_PLANNING, GRAPH_PREPARATION }

    fun <T> measureBlocking(kind: Kind, block: () -> T): T {
        val started = clock()
        var completed = false
        return try {
            block().also { completed = true }
        } finally {
            try {
                observe(
                    buildJsonObject {
                        put("schema", "github.evidence-phase.v1")
                        put("phase", kind.name)
                        put("started_monotonic_ns", started)
                        put("duration_ns", (clock() - started).coerceAtLeast(0))
                        put("completed", completed)
                        put("cache_hit", false)
                        put("duration_scope", "INCLUSIVE_PHASE_WALL_TIME")
                        put("authority", "OBSERVATION_ONLY")
                    }
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Diagnostics cannot change the planner's result or authorize work.
            }
        }
    }

    suspend fun <T> measure(kind: Kind, cached: Boolean = false, observedCacheHit: (() -> Boolean)? = null, block: suspend () -> T): T {
        val started = clock()
        val endTrace = try {
            trace(kind)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        var completed = false
        return try {
            block().also { completed = true }
        } finally {
            val elapsed = (clock() - started).coerceAtLeast(0)
            try {
                endTrace?.invoke()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A profiler callback cannot change operation success or failure.
            }
            try {
                observe(
                    buildJsonObject {
                        put("schema", "github.evidence-phase.v1")
                        put("phase", kind.name)
                        put("started_monotonic_ns", started)
                        put("duration_ns", elapsed)
                        put("completed", completed)
                        put("cache_hit", observedCacheHit?.invoke() ?: cached)
                        put("authority", "OBSERVATION_ONLY")
                    }
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Capture cannot turn a committed checkpoint into a failed operation.
            }
        }
    }
}

/** One bounded, exact-input projection. Callers still acquire current authorization before every lookup. */
internal class GitHubEvidenceEpochCache(private val maximumCharacters: Int = 512 * 1024) {
    init {
        require(maximumCharacters > 0)
    }
    private val calculation = Mutex()
    private var key: JsonObject? = null
    private var value: JsonObject? = null
    private var retainedCharacters = 0

    @Synchronized fun get(current: JsonObject): JsonObject? = value.takeIf { key == current }

    @Synchronized fun retain(current: JsonObject, projection: JsonObject) {
        val budget = SnapshotBudget(maximumCharacters)
        val frozenKey = budget.copy(current) as? JsonObject
        val frozenValue = budget.copy(projection) as? JsonObject
        if (frozenKey == null || frozenValue == null) {
            clear()
            return
        }
        key = frozenKey
        value = frozenValue
        retainedCharacters = maximumCharacters - budget.remaining
    }

    /** One producer for an exact input; a waiting caller does not repeat expensive evaluation. */
    suspend fun resolve(current: JsonObject, compute: suspend () -> JsonObject): Pair<JsonObject, Boolean> = calculation.withLock {
        get(current)?.let { return@withLock it to true }
        // Capture the admitted generation before a suspending calculation lets
        // another owner mutate its input containers. Such a mutation cannot
        // relabel an earlier calculation as proof for the new generation.
        val generation = SnapshotBudget(maximumCharacters).copy(current) as? JsonObject
        compute().also { if (generation == null) clear() else retain(generation, it) } to false
    }

    @Synchronized fun clear() {
        key = null
        value = null
        retainedCharacters = 0
    }

    @Synchronized fun releaseOptionalMemory(): Long {
        val released = retainedCharacters.toLong() * 2
        clear()
        return released
    }

    /** Bound both the key and projection, and detach any caller-owned mutable containers. */
    private class SnapshotBudget(var remaining: Int) {
        private fun consume(size: Int): Boolean {
            if (size > remaining) return false
            remaining -= size
            return true
        }

        fun copy(source: JsonElement, depth: Int = 0): JsonElement? {
            if (depth > 64 || remaining <= 0) return null
            return when (source) {
                is JsonObject -> {
                    if (!consume(2)) return null
                    val result = linkedMapOf<String, JsonElement>()
                    for ((name, child) in source) {
                        if (name.length > remaining || !consume(JsonPrimitive(name).toString().length + 2)) return null
                        result[name] = copy(child, depth + 1) ?: return null
                    }
                    JsonObject(Collections.unmodifiableMap(result))
                }
                is JsonArray -> {
                    if (!consume(2)) return null
                    val result = ArrayList<JsonElement>()
                    for (child in source) {
                        if (!consume(1)) return null
                        result += copy(child, depth + 1) ?: return null
                    }
                    JsonArray(Collections.unmodifiableList(result))
                }
                else -> {
                    if (source is JsonPrimitive && source.content.length > remaining) return null
                    source.takeIf { consume(it.toString().length) }
                }
            }
        }
    }
}
