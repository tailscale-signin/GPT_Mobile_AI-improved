package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Monotonic, metadata-only spans. A span observes work; it never establishes acceptance. */
internal class GitHubEvidencePhase(
    private val clock: () -> Long = System::nanoTime,
    private val observe: (JsonObject) -> Unit
) {
    enum class Kind { RECEIPT_SNAPSHOT, APPROVAL_RESOLUTION, CHECKLIST_EVALUATION, PROTECTED_LOAD, QUALIFICATION, LEDGER_PROJECTION, CHECKPOINT_SERIALIZATION, CHECKPOINT_VAULT_WRITE, CHECKPOINT_PUBLICATION, CHECKPOINT_PERSISTENCE }

    suspend fun <T> measure(kind: Kind, cached: Boolean = false, block: suspend () -> T): T {
        val started = clock()
        var completed = false
        return try {
            block().also { completed = true }
        } finally {
            val elapsed = (clock() - started).coerceAtLeast(0)
            try {
                observe(
                    buildJsonObject {
                        put("schema", "github.evidence-phase.v1")
                        put("phase", kind.name)
                        put("started_monotonic_ns", started)
                        put("duration_ns", elapsed)
                        put("completed", completed)
                        put("cache_hit", cached)
                        put("authority", "OBSERVATION_ONLY")
                    }
                )
            } catch (_: Exception) {
                // Capture cannot turn a committed checkpoint into a failed operation.
            }
        }
    }
}

/** One bounded, exact-input projection. Callers still acquire current authorization before every lookup. */
internal class GitHubEvidenceEpochCache(private val maximumCharacters: Int = 512 * 1024) {
    private var key: JsonObject? = null
    private var value: JsonObject? = null

    @Synchronized fun get(current: JsonObject): JsonObject? = value.takeIf { key == current }

    @Synchronized fun retain(current: JsonObject, projection: JsonObject) {
        if (projection.toString().length > maximumCharacters) {
            clear()
            return
        }
        key = current
        value = projection
    }

    @Synchronized fun clear() {
        key = null
        value = null
    }
}
