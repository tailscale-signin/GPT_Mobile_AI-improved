package dev.chungjungsoo.gptmobile.studio.mesh

import dev.chungjungsoo.gptmobile.data.network.PrivateExternalServiceGate
import dev.chungjungsoo.gptmobile.data.network.boundedResponseText
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.RequestBody
import okio.BufferedSink

private const val ORIGIN = "https://openapi.tripo3d.ai/v3"

// This client never receives signed asset URLs. No logging, key rotation, redirects or paid retries.
private val tripoHttp by lazy {
    HttpClient(OkHttp) {
        install(PrivateExternalServiceGate)
        followRedirects = false
        install(HttpTimeout) {
            requestTimeoutMillis = 60_000L
            connectTimeoutMillis = 8_000L
        }
        engine {
            config {
                followRedirects(false)
                followSslRedirects(false)
                retryOnConnectionFailure(false)
                // Even a 503 with Retry-After: 0 must not replay a submission.
                addInterceptor { chain ->
                    val request = chain.request()
                    val body = request.body
                    if (body == null) {
                        chain.proceed(request)
                    } else {
                        val once = object : RequestBody() {
                            override fun isOneShot() = true
                            override fun contentType() = body.contentType()
                            override fun contentLength() = body.contentLength()
                            override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
                        }
                        chain.proceed(request.newBuilder().method(request.method, once).build())
                    }
                }
            }
        }
    }
}

internal class TripoRejected(val httpCode: Int, code: Int?) :
    IllegalStateException(
        "3D · " + when {
            code == 2010 || httpCode == 402 -> "Insufficient Tripo credits."
            code == 2006 || httpCode == 410 -> "Tripo file expired."
            code == 2015 -> "This Tripo model is no longer available."
            httpCode == 401 || httpCode == 403 -> "Tripo denied access. Check the saved API key."
            httpCode == 429 -> "Tripo rate limit reached. Try later."
            else -> "Tripo request failed. Check your account and model settings."
        }
    )

/** A fresh, authorized credential is required for every exchange, including each reference. */
internal class TripoClient(
    private val http: HttpClient = tripoHttp,
    private val authorize: suspend () -> String
) {
    private suspend fun request(path: String, body: JsonObject? = null, png: ByteArray? = null): JsonObject {
        val key = authorize()
        require(validTripoKey(key))
        currentCoroutineContext().ensureActive()
        PrivacyModeStore.requireUnprotectedTransport()
        return http.prepareRequest(ORIGIN + path) {
            bearerAuth(key)
            method = if (body == null && png == null) HttpMethod.Get else HttpMethod.Post
            if (png != null) {
                setBody(
                    MultiPartFormDataContent(
                        formData {
                            append(
                                "file",
                                png,
                                Headers.build {
                                    append(HttpHeaders.ContentType, "image/png")
                                    append(HttpHeaders.ContentDisposition, "filename=\"view.png\"")
                                }
                            )
                        }
                    )
                )
            } else if (body != null) {
                contentType(ContentType.Application.Json)
                setBody(body.toString())
            }
        }.execute { response ->
            val raw = response.boundedResponseText(256 * 1024)
            val doc = try {
                Json.parseToJsonElement(raw) as? JsonObject
            } catch (_: IllegalArgumentException) {
                null
            }
            val code = doc?.str("code")?.toIntOrNull()
            if (!response.status.isSuccess() || (code != null && code != 0)) {
                throw TripoRejected(if (response.status.isSuccess()) 400 else response.status.value, code)
            }
            require(doc != null && code == 0)
            requireNotNull(doc["data"] as? JsonObject)
        }
    }

    suspend fun submit(row: MeshRecord, directory: File, markSending: suspend () -> Unit): String {
        require(row.phase == "queued" && row.remote.isEmpty())
        row.checkTripo(row.engine?.authority)
        val files = List(row.refs) { File(directory, "ref-$it") }
        check(files.all { it.isFile && it.length() in 1..4L * 1024 * 1024 }) { "3D · Reference missing or too large." }
        val balance = request("/account/balance").str("balance").toBigDecimalOrNull()
        checkNotNull(balance) { "3D · Could not verify Tripo credits." }
        if (balance < TRIPO_CREDITS.toBigDecimal()) throw TripoRejected(402, 2010)
        val tokens = files.map { file ->
            tripoId(request("/files", png = file.readBytes()).str("file_token"))
        }
        val body = row.tripoBody(tokens)
        markSending()
        val receipt = request("/generation/" + row.tripoType.replace('_', '-'), body)
        return tripoId(receipt.str("task_id"))
    }

    suspend fun task(id: String) = request("/tasks/" + tripoId(id))
}
