package dev.chungjungsoo.gptmobile.data.github

/** Process-local observation; it is never restored from a saved task or backup. */
class GatewayEngineeringControlObservation internal constructor(
    private val sampledAt: Long,
    private val networkEpoch: Long
) {
    @Volatile private var valid = true

    internal fun invalidate() {
        valid = false
    }

    fun ageMillis(now: Long, currentNetworkEpoch: Long): Long? =
        if (!valid || currentNetworkEpoch != networkEpoch || now < sampledAt) null else (now - sampledAt).takeIf { it >= 0 }
}

/** Exact verified metadata, bounded and invalidated by observation failures. */
internal class GatewayEngineeringControlObservations(
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val limit: Int = 256
) {
    data class Key(
        val requestId: String,
        val principalId: String?,
        val gatewayId: String?,
        val endpoint: String,
        val profileUid: String,
        val snapshot: GatewayEngineeringControlPolicy.Snapshot
    )

    private val entries = linkedMapOf<String, Pair<Key, GatewayEngineeringControlObservation>>()

    @Synchronized
    fun record(key: Key, networkEpoch: Long, sampledAt: Long = now()): GatewayEngineeringControlObservation {
        invalidate(key.requestId)
        val observation = GatewayEngineeringControlObservation(sampledAt, networkEpoch)
        entries[key.requestId] = key to observation
        while (entries.size > limit.coerceAtLeast(1)) invalidate(entries.keys.first())
        return observation
    }

    @Synchronized
    fun read(key: Key): GatewayEngineeringControlObservation? {
        val entry = entries[key.requestId] ?: return null
        if (entry.first == key) return entry.second
        invalidate(key.requestId)
        return null
    }

    @Synchronized
    fun invalidate(requestId: String) {
        entries.remove(requestId)?.second?.invalidate()
    }

    @Synchronized
    fun invalidateAll() {
        entries.values.forEach { it.second.invalidate() }
        entries.clear()
    }
}
