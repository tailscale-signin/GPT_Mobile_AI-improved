package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonElement

/**
 * Small in-memory conditional-request cache for GitHub JSON responses.
 *
 * GitHub returns ETags for many REST resources. Keeping the parsed value next
 * to the ETag lets callers send If-None-Match and reuse the parsed response on
 * HTTP 304 instead of spending quota and model context on duplicate payloads.
 */
class GitHubResponseCache(
    private val maxEntries: Int = 128,
    private val maxCharacters: Int = 3 * 1024 * 1024,
    private val now: () -> Long = System::currentTimeMillis
) {
    internal companion object {
        const val MAX_CI_LOG_BYTES = 4 * 1024 * 1024
        private const val CI_LOG_RETENTION_MILLIS = 5 * 60 * 1000L
        private const val OBJECT_ID = "(?:[a-fA-F0-9]{40}|[a-fA-F0-9]{64})"
        private val gitObject = Regex("/repos/[^/?]+/[^/?]+/(?:git/(?:blobs|trees|commits)|commits)/$OBJECT_ID")
        private val comparison = Regex("/repos/[^/?]+/[^/?]+/compare/$OBJECT_ID\\.\\.\\.$OBJECT_ID")
        private val contents = Regex("/repos/[^/?]+/[^/?]+/contents(?:/.*)?")
        private val pinnedRef = Regex("ref=$OBJECT_ID")

        fun isImmutableRequest(path: String): Boolean {
            val endpoint = path.substringBefore('?')
            if (gitObject.matches(endpoint) || isImmutableComparison(path)) return true
            if (!contents.matches(endpoint)) return false
            val refs = path.substringAfter('?', "").split('&').filter { it.startsWith("ref=") }
            return refs.singleOrNull()?.matches(pinnedRef) == true
        }

        fun isImmutableComparison(path: String): Boolean = comparison.matches(path.substringBefore('?'))
    }

    data class Entry(
        val etag: String,
        val value: JsonElement,
        val storedAtMillis: Long = System.currentTimeMillis(),
        val immutable: Boolean = false,
        val link: String? = null
    )
    data class DecodedBlob(val content: String, val storedAtMillis: Long = System.currentTimeMillis())
    internal data class CiLogSource(val content: String, val bytes: Int, val sha256: String, val storedAtMillis: Long = System.currentTimeMillis())

    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)
    private val decodedBlobs = LinkedHashMap<String, DecodedBlob>(16, 0.75f, true)
    private val entrySizes = mutableMapOf<String, Int>()
    private val mutationInvalidations = linkedSetOf<String>()
    private var entryCharacters = 0
    private var blobCharacters = 0

    // One source up to the ingestion ceiling, independent of the smaller generic
    // blob budget. Never retain a sanitized copy or a second large job log here.
    private var ciLogSource: Pair<String, CiLogSource>? = null

    @Synchronized fun get(key: String): Entry? = entries[key]

    @Synchronized internal fun revalidated(key: String, previous: Entry, link: String? = null) {
        if (entries[key] === previous) {
            storeResponse(key, previous.etag, previous.value, previous.immutable, entrySizes[key]?.minus(previous.link?.length ?: 0), link ?: previous.link)
        }
    }

    @Synchronized internal fun invalidatedByMutation(key: String): Boolean = key in mutationInvalidations

    fun put(key: String, etag: String?, value: JsonElement, immutable: Boolean = false, allowWithoutEtag: Boolean = false) {
        val size = if (etag.isNullOrBlank() && !immutable && !allowWithoutEtag) null else value.toString().length
        storeResponse(key, etag, value, immutable, size, null)
    }

    /** The HTTP reader already measured the response. Avoid re-encoding large trees while holding the cache lock. */
    internal fun putResponse(key: String, etag: String?, value: JsonElement, immutable: Boolean, bodyCharacters: Int, link: String? = null) {
        storeResponse(key, etag, value, immutable, bodyCharacters.takeIf { immutable || !etag.isNullOrBlank() }, link)
    }

    @Synchronized private fun storeResponse(key: String, etag: String?, value: JsonElement, immutable: Boolean, bodySize: Int?, link: String?) {
        val measured = bodySize?.toLong()?.plus(link?.length ?: 0)
        if (bodySize == null || bodySize < 0 || measured == null || measured !in 0..maxCharacters.toLong()) {
            removeEntry(key)
            return
        }
        val size = measured.toInt()
        entryCharacters += size - (entrySizes.put(key, size) ?: 0)
        entries[key] = Entry(etag.orEmpty(), value, immutable = immutable, link = link)
        mutationInvalidations.remove(key)
        while (entries.size > maxEntries.coerceAtLeast(1) || entryCharacters > maxCharacters) {
            removeEntry(entries.keys.first())
        }
    }

    @Synchronized fun getDecodedBlob(sha: String): String? = decodedBlobs[sha]?.content

    @Synchronized fun getDecodedBlobObservation(sha: String): DecodedBlob? = decodedBlobs[sha]

    @Synchronized fun putDecodedBlob(sha: String, content: String) {
        if (sha.isBlank() || content.length > maxCharacters) return
        blobCharacters += content.length - (decodedBlobs.put(sha, DecodedBlob(content))?.content?.length ?: 0)
        while (decodedBlobs.size > maxEntries.coerceAtLeast(1) || blobCharacters > maxCharacters) {
            blobCharacters -= decodedBlobs.remove(decodedBlobs.keys.first())?.content?.length ?: 0
        }
    }

    @Synchronized internal fun getCiLogSource(key: String): CiLogSource? {
        val entry = ciLogSource ?: return null
        if (now() - entry.second.storedAtMillis !in 0..CI_LOG_RETENTION_MILLIS) {
            ciLogSource = null
            return null
        }
        return entry.second.takeIf { entry.first == key }
    }

    @Synchronized internal fun putCiLogSource(key: String, content: String, bytes: Int, sha256: String) {
        require(key.isNotBlank() && bytes in 0..MAX_CI_LOG_BYTES && content.length <= bytes && sha256.matches(Regex("[a-f0-9]{64}")))
        ciLogSource = key to CiLogSource(content, bytes, sha256, now())
    }

    @Synchronized fun invalidateMutable(repositoryPrefix: String = "") {
        val remove = entries.filter { (key, entry) -> !entry.immutable && (repositoryPrefix.isBlank() || repositoryPrefix in key) }.keys
        for (key in remove) {
            removeEntry(key)
            mutationInvalidations.add(key)
        }
        while (mutationInvalidations.size > maxEntries.coerceAtLeast(1)) mutationInvalidations.remove(mutationInvalidations.first())
    }

    private fun removeEntry(key: String) {
        entries.remove(key)
        entryCharacters -= entrySizes.remove(key) ?: 0
    }

    @Synchronized fun clear() {
        entries.clear()
        decodedBlobs.clear()
        ciLogSource = null
        entrySizes.clear()
        mutationInvalidations.clear()
        entryCharacters = 0
        blobCharacters = 0
    }
}
