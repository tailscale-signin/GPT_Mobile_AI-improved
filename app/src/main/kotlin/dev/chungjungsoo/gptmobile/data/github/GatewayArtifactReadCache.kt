package dev.chungjungsoo.gptmobile.data.github

/** Bounded private pages. Every reuse requires a fresh authorized HTTP response. */
internal class GatewayArtifactReadCache(
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val maximumEntries: Int = 8,
    private val maximumBytes: Int = 1_048_576,
    private val lifetimeMillis: Long = 60_000
) {
    internal data class Response(val status: Int, val validator: String?, val body: String)
    private data class Entry(val validator: String, val body: String, val bytes: Int, val expiresAt: Long)
    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)
    private var authority: String? = null
    private var generation = 0L
    private var retainedBytes = 0

    init {
        require(maximumEntries in 1..32 && maximumBytes in 1..4_194_304 && lifetimeMillis in 1..60_000)
    }

    @Synchronized fun clear() {
        entries.clear()
        retainedBytes = 0
        authority = null
        generation++
    }

    private fun remove(key: String) {
        entries.remove(key)?.let { retainedBytes -= it.bytes }
    }

    suspend fun read(
        currentAuthority: suspend () -> String,
        resource: String,
        exchange: suspend (String?) -> Response
    ): String {
        val selected = try {
            currentAuthority()
        } catch (failure: Exception) {
            clear()
            throw failure
        }
        val (epoch, cached) = synchronized(this) {
            if (authority != selected) {
                clear()
                authority = selected
            }
            entries[resource]?.takeIf { now() >= it.expiresAt }?.let { remove(resource) }
            generation to entries[resource]
        }
        suspend fun current() {
            check(currentAuthority() == selected && synchronized(this) { authority == selected && generation == epoch }) {
                "The original Gateway artifact authority changed."
            }
        }
        try {
            var response = exchange(cached?.validator)
            current()
            if (response.status == 304) {
                val eligible = synchronized(this) {
                    cached != null && entries[resource] === cached && now() < cached.expiresAt && response.validator == cached.validator
                }
                if (eligible) return requireNotNull(cached).body
                // Eviction, expiry, a foreign validator or an unsolicited 304
                // cannot fabricate a complete body. Retry once without a tag.
                response = exchange(null)
                current()
            }
            check(response.status == 200) { "The Gateway did not return the requested artifact page." }
            val bytes = response.body.toByteArray(Charsets.UTF_8).size
            synchronized(this) {
                check(authority == selected && generation == epoch) { "The original Gateway artifact authority changed." }
                remove(resource)
                if (response.validator?.matches(Regex("\"gateway-artifact-v1-[a-f0-9]{64}\"")) == true && bytes <= minOf(maximumBytes, 131_072)) {
                    while (entries.isNotEmpty() && (entries.size >= maximumEntries || retainedBytes + bytes > maximumBytes)) remove(entries.keys.first())
                    entries[resource] = Entry(requireNotNull(response.validator), response.body, bytes, now() + lifetimeMillis)
                    retainedBytes += bytes
                }
            }
            return response.body
        } catch (failure: Exception) {
            synchronized(this) { if (authority == selected && generation == epoch) clear() }
            throw failure
        }
    }
}
