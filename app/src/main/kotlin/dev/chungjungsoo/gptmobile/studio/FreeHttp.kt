package dev.chungjungsoo.gptmobile.studio

import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.isSuccess
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.RequestBody
import okio.Buffer

internal interface FreeHttp {
    val key: String
    val account: String
    suspend fun call(url: String, body: RequestBody? = null, headers: Map<String, String> = emptyMap()): ByteArray
    suspend fun delete(url: String, headers: Map<String, String>): ByteArray
    suspend fun download(url: String): ByteArray
}

// A shared-IP limit can outlast the on-device timer. Only a definite rejection of
// the anonymous preview is safe to repeat. Never replay a paid or ambiguous request.
internal fun FreeSource.previewWait(status: Int, attempt: Int, retryAfter: Long?, body: ByteArray): Long? {
    if (id != "pollinations" || !keyless || metered || status != 402 || attempt != 0) return null
    if (retryAfter == null || retryAfter !in 1L..45L || body.size !in 1..8192) return null
    val response = try {
        Json.parseToJsonElement(body.decodeToString()) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    } ?: return null
    val error = response["error"] as? JsonObject ?: return null
    if (response["success"] != JsonPrimitive(false) || error["code"] != JsonPrimitive("FREE_LIMIT")) return null
    return retryAfter + 1L
}

/** A credential stays on the selected vendor's origins. Untrusted result links always use an unsigned GET. */
internal class FreeTransport(
    private val source: FreeSource,
    credential: FreeCredential,
    private val authorize: suspend () -> Unit
) : FreeHttp {
    override val key = credential.key
    override val account = credential.account

    override suspend fun download(url: String): ByteArray {
        authorize()
        return StudioDownloads.download(url)
    }

    override suspend fun call(url: String, body: RequestBody?, headers: Map<String, String>) =
        send(if (body == null) HttpMethod.Get else HttpMethod.Post, url, body, headers)

    override suspend fun delete(url: String, headers: Map<String, String>) = send(HttpMethod.Delete, url, null, headers)

    private suspend fun send(verb: HttpMethod, url: String, body: RequestBody?, authHeaders: Map<String, String>): ByteArray {
        require(StudioDownloads.allowed(url) && source.permits(url.toHttpUrl().host, account)) { "Unexpected image service address." }
        val encoded = body?.let { Buffer().apply { it.writeTo(this) }.readByteArray() }
        require(encoded == null || encoded.size <= STUDIO_JSON_LIMIT)
        repeat(30) { attempt ->
            currentCoroutineContext().ensureActive()
            authorize()
            PrivacyModeStore.requireUnprotectedTransport()
            var wait = 0L
            val bytes = try {
                StudioDownloads.client.prepareRequest(url) {
                    method = verb
                    authHeaders.forEach { (k, v) -> header(k, v) }
                    timeout {
                        requestTimeoutMillis = if (source.id == "clipcloud") 550_000L else STUDIO_PAID_TIMEOUT_MS
                        socketTimeoutMillis = requestTimeoutMillis
                    }
                    if (encoded != null) {
                        header(HttpHeaders.ContentType, requireNotNull(body.contentType()).toString())
                        setBody(encoded)
                    }
                }.execute { response ->
                    val status = response.status.value
                    val seconds = response.headers["Retry-After"]?.toLongOrNull()
                    val retry = seconds?.coerceAtLeast(1)
                    if (verb == HttpMethod.Get && source.id == "pollinations" && status == 402 && attempt == 0 && seconds != null) {
                        val pause = source.previewWait(status, attempt, seconds, response.studioBytes(8192))
                        if (pause != null) {
                            wait = pause
                            return@execute null
                        }
                    }
                    if (status == 429 || status == 402) {
                        val retryText = retry?.let { " Retry after $it seconds." }.orEmpty()
                        error("Image quota or rate limit reached.$retryText Choose another profile or wait for reset.")
                    }
                    if (!response.status.isSuccess()) throw StudioHttpFailure(status)
                    if (verb == HttpMethod.Get && source.id == "placeholdr" && status == 202) {
                        wait = maxOf(5L, retry ?: 5L)
                        check(wait <= 60) { "Image preview is still pending. Try again later." }
                        null
                    } else {
                        response.studioBytes(STUDIO_JSON_LIMIT)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                throw IOException("Image provider connection interrupted.")
            }
            if (bytes != null) return bytes
            delay(wait * 1000)
        }
        error("Preview did not finish in time.")
    }
}
