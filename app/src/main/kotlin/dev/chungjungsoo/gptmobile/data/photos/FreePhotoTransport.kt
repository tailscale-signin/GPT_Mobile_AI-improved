package dev.chungjungsoo.gptmobile.data.photos

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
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

private const val MAX_METADATA = 1_900_000
private const val MAX_PREVIEW = 1024 * 1024
private const val MAX_TURN = 14 * MAX_PREVIEW
private const val MAX_EDGE = 1024
private const val MAX_PIXELS = 512_000
private val imageTypes = setOf("image/jpeg", "image/png", "image/webp")

/** A new instance owns each accepted turn. No profile headers, automatic retries or redirect hops. */
internal class FreePhotoTransport(
    private val networkClient: NetworkClient,
    private val cooldowns: PhotoHostCooldowns,
    chatId: Int? = null,
    private val permitted: suspend () -> Boolean
) {
    constructor(networkClient: NetworkClient, chatId: Int? = null, permitted: suspend () -> Boolean) : this(networkClient, sharedCooldowns, chatId, permitted)

    private val budget = PhotoByteBudget()
    private val previews = PhotoPreviewSession(chatId)
    private val refusedHosts = ConcurrentHashMap.newKeySet<String>()
    val accessDenied: Boolean get() = refusedHosts.isNotEmpty()

    @Volatile var rateLimitEncountered = false
        private set

    fun canSearch(source: FreePhotoSource): Boolean {
        val host = FreePhotoSources.request(source, "").approvedHost(image = false) ?: return false
        return available(host)
    }

    suspend fun search(request: PhotoRequest, continuation: suspend () -> Boolean = { true }): String? {
        val source = request.source ?: return null
        if (request != FreePhotoSources.request(source, request.query)) return null
        val text = fetch(request, false)?.decodeToString() ?: return null
        if (source != FreePhotoSource.DUCKDUCKGO && source != FreePhotoSource.GOOGLE_CSE) return text
        val next = FreePhotoSources.continueSearch(request, text) ?: return null
        if (!continuation()) return null
        return fetch(next, false)?.decodeToString()
    }

    suspend fun preview(hit: PhotoHit): PhotoHit? {
        val bytes = fetch(PhotoRequest(hit.thumbnail), true) ?: return null
        return withContext(Dispatchers.Default) { previews.admit(hit, bytes) }
    }

    /** Loads a saved photo again. Its address came from storage, so every host, type and size check still applies. */
    suspend fun reload(hit: PhotoHit): ByteArray? = fetch(PhotoRequest(hit.thumbnail), true)

    private suspend fun fetch(request: PhotoRequest, image: Boolean): ByteArray? {
        val host = request.approvedHost(image) ?: return null
        if (!image) {
            val gate = searchGates.getValue(host)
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
                header(HttpHeaders.Accept, if (image) "image/jpeg,image/png,image/webp" else "application/json,text/html,application/javascript,*/*")
                header(HttpHeaders.UserAgent, FreePhotoSources.AGENT)
                when (host) {
                    // Static SafeSearch preferences only, never a browser cookie jar or a profile credential.
                    "search.brave.com" -> header(HttpHeaders.Cookie, "safesearch=strict; useLocation=0")
                    "api.qwant.com" -> {
                        header("Origin", "https://www.qwant.com")
                        header("Referer", "https://www.qwant.com/")
                    }
                    "duckduckgo.com" -> {
                        header(HttpHeaders.Cookie, "p=1")
                        header("Referer", "https://duckduckgo.com/")
                    }
                    "cse.google.com" -> header("Referer", "https://cse.google.com/")
                }
                timeout {
                    requestTimeoutMillis = if (image) 6_000L else 9_000L
                    connectTimeoutMillis = 4_000L
                    // The widget's second request can need the full metadata window. The turn still owns the deadline.
                    socketTimeoutMillis = if (request.url.startsWith("https://cse.google.com/cse/element/v1?")) 9_000L else 5_000L
                }
            }.execute { response ->
                val code = response.status.value
                if (code == 403 || response.headers["cf-mitigated"] == "challenge") {
                    refusedHosts.add(host)
                    return@execute null
                }
                if (code == 429 || code == 503) {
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
                } else if (!type.endsWith("+json") && type !in metadataTypes) {
                    return@execute null
                }
                val bytes = budget.read(response.bodyAsChannel(), limit) ?: return@execute null
                if (length != null && bytes.size.toLong() != length) return@execute null
                // Some providers signal refusals inside a successful HTTP response. Record them before releasing the host gate.
                val refusal = when (request.source) {
                    FreePhotoSource.QWANT -> FreePhotoSources.qwantRefusal(bytes.decodeToString())
                    FreePhotoSource.GOOGLE_CSE -> FreePhotoSources.cseRefusal(bytes.decodeToString())
                    else -> null
                }
                when (refusal) {
                    403 -> refusedHosts.add(host)
                    429, 503 -> {
                        rateLimitEncountered = true
                        cooldowns.defer(host, response.headers[HttpHeaders.RetryAfter], refusal == 429)
                    }
                    else -> return@execute bytes
                }
                null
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
        return host.takeIf { it in FreePhotoSources.searchHosts }
    }

    private companion object {
        private val metadataTypes = setOf("application/json", "text/json", "application/javascript", "text/javascript", "text/plain", "text/html", "application/x-javascript")
        private val searchGates = FreePhotoSources.searchHosts.associateWith { PhotoRequestGate(350L) }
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
        val until = now + seconds.coerceIn(if (limited) 5L else 1L, 86_400L) * 1_000L
        blockedUntil.merge(host, until, ::maxOf)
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

/** Equal bytes have the same opaque identity only within this turn. Without a [chatId], photos stay in memory. */
internal class PhotoPreviewSession(private val chatId: Int? = null) {
    private val salt = UUID.randomUUID().toString().encodeToByteArray()

    fun admit(hit: PhotoHit, bytes: ByteArray): PhotoHit? {
        if (bytes.size !in 1..MAX_PREVIEW) return null
        val digest = MessageDigest.getInstance("SHA-256").apply { update(salt) }.digest(bytes)
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        if (PhotoPreviewCache.get(key) == null) {
            decodePreview(bytes)?.recycle() ?: return null
            PhotoPreviewCache.put(key, bytes)
            chatId?.let { SavedPhotos.shared?.remember(it, key, bytes) }
        }
        return hit.copy(original = "", previewId = key)
    }
}

/** The photos in use now. [SavedPhotos] answers for everything else. */
internal object PhotoPreviewCache {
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

/** Memory, then this phone's saved copy, then the address in the message. */
internal suspend fun loadPhotoPreview(hit: PhotoHit, chatId: Int? = null): Bitmap? {
    val bytes = PhotoPreviewCache.get(hit.previewId) ?: SavedPhotos.shared?.load(hit, chatId) ?: return null
    return withContext(Dispatchers.Default) { decodePreview(bytes) }
}

internal fun decodePreview(bytes: ByteArray): Bitmap? {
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
