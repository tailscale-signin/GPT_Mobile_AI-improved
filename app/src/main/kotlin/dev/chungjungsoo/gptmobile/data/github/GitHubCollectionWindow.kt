package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * A repository snapshot can need more pages than one reading stays current. Expiring its first page while
 * the last is still being read restarts the whole inventory, so a large repository could never finish.
 *
 * Live readings made by the current run therefore stay comparable for a bounded window. The lease is a
 * timestamp on the evaluated copy, never on the saved receipt: it lapses like any other reading, and a
 * later run, another epoch, a cached body and a failed read never receive one.
 */
internal object GitHubCollectionWindow {
    const val MAX_MILLIS = 15 * 60_000L
    private const val HELD_AT = "collection_held_at_ms"

    fun hold(receipts: Map<String, JsonObject>, runId: String?, epoch: Long, now: Long): Map<String, JsonObject> {
        if (runId.isNullOrBlank() || receipts.values.none { heldOnly(it, runId, epoch, now) }) return receipts
        return receipts.mapValues { (_, receipt) ->
            if (heldOnly(receipt, runId, epoch, now)) JsonObject(receipt + (HELD_AT to JsonPrimitive(now))) else receipt
        }
    }

    /** True while the observation itself, or its run's lease, is recent enough to describe the present. */
    fun current(receipt: JsonObject, now: Long): Boolean {
        val observed = observed(receipt) ?: return false
        val age = now - observed
        return age in 0..GitHubEvidencePolicy.MAX_AGE_MS ||
            age in 0..MAX_MILLIS &&
            receipt.time(HELD_AT)?.let { it >= observed && now - it in 0..GitHubEvidencePolicy.MAX_AGE_MS } == true
    }

    /** The reading is older than an ordinary observation and only its own collection still relies on it. */
    fun aged(receipt: JsonObject, now: Long): Boolean = observed(receipt)?.let { now - it > GitHubEvidencePolicy.MAX_AGE_MS } == true

    fun observed(receipt: JsonObject): Long? = receipt.time("observed_at_ms")?.takeIf { it > 0 }

    private fun heldOnly(receipt: JsonObject, runId: String, epoch: Long, now: Long): Boolean =
        receipt["source_run_id"] == JsonPrimitive(runId) &&
            receipt["epoch"] == JsonPrimitive(epoch) &&
            receipt["trusted"] == JsonPrimitive(true) &&
            receipt["success"] == JsonPrimitive(true) &&
            receipt["verification_eligible"] != JsonPrimitive(false) &&
            GitHubEvidenceOrigin.of(receipt) == "LIVE" &&
            aged(receipt, now) &&
            now - (observed(receipt) ?: 0L) <= MAX_MILLIS

    private fun JsonObject.time(key: String): Long? = (get(key) as? JsonPrimitive)?.longOrNull
}
