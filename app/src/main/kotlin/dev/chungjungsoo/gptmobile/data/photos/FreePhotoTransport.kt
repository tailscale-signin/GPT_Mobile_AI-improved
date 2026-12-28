package dev.chungjungsoo.gptmobile.data.photos

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import java.net.URI
import java.security.MessageDigest
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val MAX_METADATA = 768 * 1024
private const val MAX_PREVIEW = 1024 * 1024
private const val MAX_TURN = 14 * MAX_PREVIEW
private const val MAX_EDGE = 1024
private const val MAX_PIXELS = 512_000
private val libraryHosts = setOf("www.loc.gov", "tile.loc.gov", "cdn.loc.gov")
private val imageTypes = setOf("image/jpeg", "image/png", "image/webp")

/** A new instance owns each accepted turn. No profile headers, automatic retries or redirect hops. */
internal class FreePhotoTransport(
    private val networkClient: NetworkClient,
    private val cooldowns: PhotoHostCooldowns,
    private val permitted: suspend () -> Boolean
) {
    constructor(networkClient: NetworkClient, permitted: suspend () -> Boolean) : this(networkClient, sharedCooldowns, permitted)

    private val budget = PhotoByteBudget()
    private val previews = PhotoPreviewSession()
    private val refusedHosts = ConcurrentHashMap.newKeySet<String>()
    val accessDenied: Boolean get() = refusedHosts.isNotEmpty()

    @Volatile var rateLimitEncountered = false
        private set

    suspend fun search(request: PhotoRequest): String? = fetch(request, false)?.decodeToString()

    suspend fun preview(hit: PhotoHit): PhotoHit? {
        val bytes = fetch(PhotoRequest(hit.thumbnail), true) ?: return null
        return withContext(Dispatchers.Default) { previews.admit(hit, bytes) }
    }

    private suspend fun fetch(request: PhotoRequest, image: Boolean): ByteArray? {
        val host = request.approvedHost(image) ?: return null
        val gate = when {
            host in libraryHosts -> if (image) libraryImages else librarySearch
            host == "api.tavily.com" -> keylessSearch
            host == "commons.wikimedia.org" -> commonsSearch
            host == "www.artic.edu" -> artworkImages
            else -> null
        }
        if (gate != null) {
            return gate.run({ available(host) }, permitted) { exchange(request, image, host) }
        }
        currentCoroutineContext().ensureActive()
        if (!available(host) || !permitted() || !available(host)) return null
        currentCoroutineContext().ensureActive()
        return exchange(request, image, host)
    }

    private fun available(host: String): Boolean {
        if (host in refusedHosts) return false
        if (cooldowns.limited(host)) {
            rateLimitEncountered = true
            return false
        }
        return budget.available()
    }

    private suspend fun exchange(request: PhotoRequest, image: Boolean, host: String): ByteArray? {
        val limit = if (image) MAX_PREVIEW else MAX_METADATA
        return try {
            // Block-form execute streams the body and cancels unread bytes on early return.
            networkClient.searchClient().prepareRequest(request.url) {
                method = if (request.body == null) HttpMethod.Get else HttpMethod.Post
                header(HttpHeaders.Accept, if (image) "image/jpeg,image/png,image/webp" else "application/json")
                if (HttpHeaders.UserAgent !in request.headers) header(HttpHeaders.UserAgent, FreePhotoSources.AGENT)
                if (image && host == "www.artic.edu") header("AIC-User-Agent", FreePhotoSources.AGENT)
                request.headers.forEach { (name, value) -> header(name, value) }
                request.body?.let { setBody(it) }
                timeout {
                    requestTimeoutMillis = if (image) 6_000L else 9_000L
                    connectTimeoutMillis = 4_000L
                    socketTimeoutMillis = if (host in libraryHosts) 8_000L else 5_000L
                }
            }.execute { response ->
                val code = response.status.value
                if (code == 403 || response.headers["cf-mitigated"] == "challenge") {
                    refusedHosts.add(host)
                    return@execute null
                }
                val overloaded = host == "commons.wikimedia.org" &&
                    response.headers["MediaWiki-API-Error"]?.split(',')?.any { it.trim() == "cirrussearch-too-busy-error" } == true
                if (code == 429 || code == 503 || overloaded) {
                    rateLimitEncountered = true
                    cooldowns.defer(host, response.headers[HttpHeaders.RetryAfter], code == 429)
                    return@execute null
                }
                if (code != 200) return@execute null
                val length = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                if (length != null && length !in 1..limit.toLong()) return@execute null
                val type = response.headers[HttpHeaders.ContentType]?.substringBefore(';')?.trim()?.lowercase().orEmpty()
                if (image) {
                    if (type !in imageTypes) return@execute null
                } else if (type != "application/json" && !type.endsWith("+json") && type != "text/plain" && type != "text/json") {
                    return@execute null
                }
                budget.read(response.bodyAsChannel(), limit)?.takeIf { length == null || it.size.toLong() == length }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

    private fun PhotoRequest.approvedHost(image: Boolean): String? {
        if (url.length !in 10..4096 || !url.startsWith("https://") || '\\' in url) return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host ?: return null
        if (uri.rawAuthority != host || uri.rawFragment != null) return null
        if (image) return host.takeIf { it in FreePhotoSources.previewHosts }
        if (host !in FreePhotoSources.searchHosts) return null
        if (host == "api.tavily.com") {
            if (url != "https://api.tavily.com/search" || body.isNullOrBlank() || headers["X-Tavily-Access-Mode"] != "keyless") return null
            if (headers.keys.any { it != "X-Tavily-Access-Mode" && it != HttpHeaders.ContentType }) return null
        } else if (body != null || headers.keys.any { it != HttpHeaders.UserAgent && it != "AIC-User-Agent" }) {
            return null
        }
        return host
    }

    private companion object {
        // Keys are restricted to the fixed endpoint and thumbnail sets, never a user query.
        // The Library of Congress allows 20 metadata and 150 image requests per minute.
        private val librarySearch = PhotoRequestGate(3_100L)
        private val libraryImages = PhotoRequestGate(410L)
        private val keylessSearch = PhotoRequestGate(1_000L)
        private val commonsSearch = PhotoRequestGate(500L)
        private val artworkImages = PhotoRequestGate(250L)
        private val sharedCooldowns = PhotoHostCooldowns()
    }
}

/** Production turns share one host cooldown table. Offline tests use their own clock and table. */
internal class PhotoHostCooldowns(private val clock: () -> Long = System::currentTimeMillis) {
    private val blockedUntil = ConcurrentHashMap<String, Long>()
    fun limited(host: String): Boolean = (blockedUntil[host] ?: 0L) > clock()

    fun defer(host: String, header: String?, limited: Boolean) {
        val now = clock()
        val seconds = header?.toLongOrNull() ?: header?.let {
            runCatching { ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() - now / 1000 }.getOrNull()
        } ?: 60L
        val library = limited && host in libraryHosts
        val until = now + seconds.coerceIn(if (library) 3_600L else 1L, 86_400L) * 1_000L
        for (target in if (library) libraryHosts else setOf(host)) blockedUntil.merge(target, until, ::maxOf)
    }
}

/** Share pacing between chats. Caller timeouts and revocation still apply after waiting. */
internal class PhotoRequestGate(
    private val intervalMillis: Long,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val waitFor: suspend (Long) -> Unit = { delay(it) }
) {
    private val mutex = Mutex()
    private var nextStart: Long? = null

    suspend fun <T> run(available: () -> Boolean, permitted: suspend () -> Boolean, operation: suspend () -> T): T? {
        currentCoroutineContext().ensureActive()
        if (!available()) return null
        return mutex.withLock {
            // The preceding exchange can refuse the host or consume the last bytes while we queue.
            if (!available()) return@withLock null
            val earliest = nextStart
            if (earliest != null && earliest > clock()) {
                if (!permitted() || !available()) return@withLock null
                val remaining = earliest - clock()
                if (remaining > 0L) waitFor(remaining)
            }
            currentCoroutineContext().ensureActive()
            if (!available() || !permitted() || !available()) return@withLock null
            currentCoroutineContext().ensureActive()
            nextStart = clock() + intervalMillis
            operation()
        }
    }
}

/** Reserve before reading each chunk so concurrent, truncated and rejected streams share one ceiling. */
internal class PhotoByteBudget(private var remaining: Int = MAX_TURN) {
    @Synchronized fun available() = remaining > 0

    @Synchronized private fun reserve(size: Int): Int = minOf(size, remaining).also { remaining -= it }

    @Synchronized private fun refund(size: Int) {
        remaining += size
    }

    suspend fun read(channel: ByteReadChannel, limit: Int): ByteArray? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (!channel.isClosedForRead) {
            currentCoroutineContext().ensureActive()
            val size = reserve(minOf(buffer.size, limit - output.size() + 1))
            if (size <= 0) return null
            val count = channel.readAvailable(buffer, 0, size)
            refund(size - count.coerceAtLeast(0))
            if (count < 0) break
            if (count + output.size() > limit) return null
            output.write(buffer, 0, count)
        }
        if (channel.closedCause != null || output.size() == 0) return null
        return output.toByteArray()
    }
}

/** Equal bytes have the same opaque identity only within this turn. */
internal class PhotoPreviewSession {
    private val salt = UUID.randomUUID().toString().encodeToByteArray()

    fun admit(hit: PhotoHit, bytes: ByteArray): PhotoHit? {
        if (bytes.size !in 1..MAX_PREVIEW) return null
        val digest = MessageDigest.getInstance("SHA-256").apply { update(salt) }.digest(bytes)
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        if (PhotoPreviewCache.get(key) == null) {
            decodePreview(bytes)?.recycle() ?: return null
            PhotoPreviewCache.put(key, bytes)
        }
        return hit.copy(thumbnail = "", previewId = key)
    }
}

/** Memory only. Evicted, restored and unknown references must never initiate a network fetch. */
private object PhotoPreviewCache {
    private val items = LinkedHashMap<String, ByteArray>(64, 0.75f, true)
    private var size = 0

    @Synchronized fun get(key: String) = items[key]

    @Synchronized fun put(key: String, bytes: ByteArray) {
        if (items.containsKey(key)) return
        val iterator = items.entries.iterator()
        while (size + bytes.size > 16 * MAX_PREVIEW || items.size >= 128) {
            size -= iterator.next().value.size
            iterator.remove()
        }
        size += bytes.size
        items[key] = bytes
    }
}

internal suspend fun loadPhotoPreview(hit: PhotoHit): Bitmap? {
    val bytes = PhotoPreviewCache.get(hit.previewId) ?: return null
    return withContext(Dispatchers.Default) { decodePreview(bytes) }
}

private fun decodePreview(bytes: ByteArray): Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    val w = options.outWidth
    val h = options.outHeight
    if (options.outMimeType !in imageTypes || w !in 48..8192 || h !in 48..8192 || w.toLong() * h > 12_000_000L) return null
    var sample = 1

    // Some codecs round each dimension up independently for odd-sized images.
    fun sampled(dimension: Int) = (dimension + sample - 1) / sample
    while (sampled(maxOf(w, h)) > MAX_EDGE || sampled(w) * sampled(h) > MAX_PIXELS) sample *= 2
    options.inJustDecodeBounds = false
    options.inSampleSize = sample
    options.inPreferredConfig = Bitmap.Config.ARGB_8888
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
    if (maxOf(bitmap.width, bitmap.height) > MAX_EDGE || bitmap.width.toLong() * bitmap.height > MAX_PIXELS) {
        bitmap.recycle()
        return null
    }
    return bitmap
}
