package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ModelCredentialProjection
import dev.chungjungsoo.gptmobile.data.network.PrivateExternalServiceGate
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.header
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.utils.io.readAvailable
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.RequestBody
import okio.BufferedSink

/** The project broker owns installation credentials. Only a completed, revoked read can return data. */
internal class GitHubTemporaryReadClient(
    private val brokerOrigin: String,
    private val transport: HttpClient? = null
) {
    suspend fun read(userToken: String, accountId: String, arguments: Map<String, String>): JsonObject = withContext(Dispatchers.IO) {
        try {
            val origin = URI(brokerOrigin)
            require(origin.scheme == "https" && !origin.host.isNullOrBlank() && origin.port in setOf(-1, 443))
            require(origin.userInfo == null && origin.rawPath in setOf("", "/") && origin.query == null && origin.fragment == null)
            require(userToken.matches(USER_TOKEN) && accountId.matches(ACCOUNT_ID))
            val repository = arguments.getValue("owner") + "/" + arguments.getValue("repo")
            val action = arguments.getValue("action")
            val visibility = arguments["visibility"] ?: "public"
            require(visibility == "public" || visibility == "private")
            val request = buildJsonObject {
                arguments.filterKeys { it != "userToken" && it != "accountId" }.forEach { (key, value) -> put(key, value) }
                put("visibility", visibility)
                put("userToken", userToken)
                put("accountId", accountId)
            }.toString().encodeToByteArray()
            try {
                require(request.size <= 8192)
                withTimeoutOrNull(30_000) {
                    (transport ?: http).preparePost("${brokerOrigin.trimEnd('/')}/v2/github/temporary-read") {
                        header(HttpHeaders.CacheControl, "no-store")
                        contentType(ContentType.Application.Json)
                        setBody(request)
                    }.execute { response ->
                        check(response.status == HttpStatusCode.OK && response.contentType()?.withoutParameters() == ContentType.Application.Json)
                        val envelope = readBounded(response)
                        check(envelope.keys == setOf("revoked", "visibility", "result"))
                        check(envelope["revoked"] == JsonPrimitive(true) && envelope["visibility"] == JsonPrimitive(visibility))
                        val result = envelope["result"] as JsonObject
                        check(result["repository"] == JsonPrimitive(repository) && result["action"] == JsonPrimitive(action))
                        verifyProjection(result, userToken)
                        result
                    }
                } ?: error("Temporary GitHub read timed out.")
            } finally {
                request.fill(0)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Transport and serialization failures can include URLs or fragments of the raw response.
            error("The temporary GitHub read could not be verified. No repository data was released.")
        }
    }

    // Reject the whole response before it can become a tool result, history, evidence or a cache entry.
    // Scan decoded strings so JSON escapes cannot obscure an echoed credential.
    private fun verifyProjection(result: JsonObject, userToken: String) {
        val text = buildString {
            fun collect(item: JsonElement, depth: Int) {
                check(depth <= 4)
                when (item) {
                    is JsonObject -> item.forEach { (key, value) ->
                        check(key in RESULT_FIELDS)
                        collect(value, depth + 1)
                    }
                    is JsonArray -> item.forEach { collect(it, depth + 1) }
                    is JsonPrimitive -> if (item.isString) appendLine(item.content)
                }
            }
            collect(result, 0)
        }
        check(userToken !in text && !DEVELOPER_CREDENTIAL.containsMatchIn(text))
        check(ModelCredentialProjection.document(result) === result)
        val source = GitHubCiLogReader.Log(text, text.encodeToByteArray().size, complete = true)
        check(GitHubCiLogSanitizer.sanitize(source).redactions.isEmpty())
    }

    private suspend fun readBounded(response: HttpResponse): JsonObject {
        val channel = response.bodyAsChannel()
        val buffer = ByteArray(128 * 1024 + 1)
        try {
            var size = 0
            while (size < buffer.size) {
                val count = channel.readAvailable(buffer, size, buffer.size - size)
                if (count == -1) break
                if (count == 0) yield() else size += count
            }
            check(size < buffer.size)
            return Json.parseToJsonElement(buffer.decodeToString(0, size, throwOnInvalidSequence = true)) as JsonObject
        } finally {
            buffer.fill(0)
            channel.cancel(null)
        }
    }

    private companion object {
        val USER_TOKEN = Regex("""ghu_[a-zA-Z0-9_.-]{1,4092}""")
        val ACCOUNT_ID = Regex("[1-9][0-9]{0,19}")

        // Match the bounded server projection. A new broker field needs explicit client review.
        val RESULT_FIELDS = setOf(
            "repository", "action", "id", "name", "full_name", "default_branch", "description", "visibility",
            "archived", "open_issues_count", "stargazers_count", "pushed_at", "commits", "sha", "message",
            "issues", "pull_requests", "number", "title", "state", "updated_at", "created_at", "draft",
            "merged", "body", "truncated", "head", "base", "ref", "entries", "path", "type", "size",
            "page", "has_more", "may_have_more", "possibly_truncated", "text", "start_line", "end_line", "total_lines"
        )
        val DEVELOPER_CREDENTIAL = Regex(
            """\b(?:hf_|npm_|pypi-|gsk_|nvapi-|(?:sk|rk)_(?:live|test)_|xapp-|SG\.)[A-Za-z0-9_.-]{8,}|\b(?:postgres(?:ql)?|mysql|mongodb(?:\+srv)?|rediss?)://[^\s/@]+@""",
            RegexOption.IGNORE_CASE
        )
        val http by lazy {
            HttpClient(OkHttp) {
                install(PrivateExternalServiceGate)
                followRedirects = false
                expectSuccess = false
                engine {
                    config {
                        followRedirects(false)
                        followSslRedirects(false)
                        retryOnConnectionFailure(false)
                        cache(null)
                        // Prevent status-driven POST replays, including HTTP 503 with Retry-After 0.
                        addInterceptor { chain ->
                            val request = chain.request()
                            val body = checkNotNull(request.body)
                            val once = object : RequestBody() {
                                override fun contentType() = body.contentType()
                                override fun contentLength() = body.contentLength()
                                override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
                                override fun isOneShot() = true
                            }
                            chain.proceed(request.newBuilder().post(once).build())
                        }
                    }
                }
            }
        }
    }
}
