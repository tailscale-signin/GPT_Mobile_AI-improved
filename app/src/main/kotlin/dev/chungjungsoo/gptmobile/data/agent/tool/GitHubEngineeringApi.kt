package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.github.GitHubCooldownActive
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject

/** Fixed host, no redirects, bounded responses, and a fresh credential for every request. */
internal open class GitHubEngineeringApi(private val token: suspend () -> String?) {
    private var http = transport
    private var origins = dev.chungjungsoo.gptmobile.data.github.GitHubApiOrigins.GITHUB_COM
    internal fun configureOrigins(value: dev.chungjungsoo.gptmobile.data.github.GitHubApiOrigins): GitHubEngineeringApi = apply { origins = value }
    internal constructor(http: OkHttpClient, token: suspend () -> String?) : this(token) {
        this.http = http
    }
    internal var expectedWriteActor: String? = null
    open suspend fun request(path: String, method: String = "GET", body: JSONObject? = null): String = execute(path, method, body)

    /** Contents larger than 1 MiB require raw media. Keep exact bytes for receipt hashes. */
    open suspend fun readRepositoryText(owner: String, repo: String, path: String, revision: String): String {
        require(revision.matches(Regex("[a-fA-F0-9]{40}"))) { "Repository reports require an immutable revision." }
        require(path.length in 1..1024 && !path.startsWith('/') && '\\' !in path && path.none { it.code < 32 || it.code == 127 })
        val segments = path.split('/')
        require(segments.none { it.isBlank() || it == "." || it == ".." })
        return execute(
            "${root(owner, repo)}/contents/${segments.joinToString("/") { segment(it) }}?ref=$revision",
            "GET",
            null,
            rawRepositoryText = true
        )
    }

    // Fixed query only: arbitrary GraphQL mutations still require approved write identity.
    open suspend fun pullRequestHealth(owner: String, repo: String, number: Int): String {
        root(owner, repo)
        require(number > 0)
        return dev.chungjungsoo.gptmobile.data.github.collectGitHubHealth { cursor ->
            Json.parseToJsonElement(
                execute(
                    "/graphql",
                    "POST",
                    JSONObject().put("query", dev.chungjungsoo.gptmobile.data.github.gitHubPullRequestHealthQuery)
                        .put("variables", JSONObject().put("owner", owner).put("repo", repo).put("number", number).put("cursor", cursor ?: JSONObject.NULL)),
                    readOnlyHealthQuery = true
                )
            ) as JsonObject
        }.toString()
    }

    private var reportsReads = false

    /** A direct observation reports its physical reads to the calling tool's receipt. */
    internal fun reportingReads(): GitHubEngineeringApi = apply { reportsReads = true }

    private suspend fun <T> observedRead(path: String, method: String, request: suspend ((Response) -> Unit) -> T): T {
        if (!reportsReads || method != "GET") return request {}
        val observation = dev.chungjungsoo.gptmobile.data.github.GitHubDispatchAccounting.started(false, path)
        var status = 0
        var serverRequestId: String? = null
        try {
            return request { response ->
                status = response.code
                serverRequestId = response.header("X-GitHub-Request-Id")
            }
        } finally {
            if (status > 0) dev.chungjungsoo.gptmobile.data.github.GitHubDispatchAccounting.responded(false, status, observation, serverRequestId)
        }
    }

    private suspend fun execute(path: String, method: String, body: JSONObject?, readOnlyHealthQuery: Boolean = false, rawRepositoryText: Boolean = false): String = withContext(Dispatchers.IO) {
        dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.requireUnprotectedTransport()
        val privacy = dev.chungjungsoo.gptmobile.data.network.CapturedRequestPrivacy.capture(kotlinx.coroutines.currentCoroutineContext())
        require(path.startsWith("/") && !path.startsWith("//") && '\r' !in path && '\n' !in path)
        val credential = requireNotNull(token()?.takeIf { it.isNotBlank() && '\r' !in it && '\n' !in it }) { "Reconnect the GitHub account" }
        if (method != "GET" && !readOnlyHealthQuery) {
            val expectedActor = requireNotNull(expectedWriteActor) { "Engineering write has no approved account" }
            val actualActor = JSONObject(GitHubEngineeringApi(http) { credential }.configureOrigins(origins).request("/user")).getLong("id").toString()
            check(actualActor == expectedActor) { "GitHub credential changed accounts; review approval again" }
        }
        val scheduler = dev.chungjungsoo.gptmobile.data.github.GitHubSessionCaches.schedulerForCredential(credential, origins.hostIdentity)
        val limits = dev.chungjungsoo.gptmobile.data.github.GitHubSessionCaches.rateLimitsForCredential(credential, origins.hostIdentity)
        val cache = dev.chungjungsoo.gptmobile.data.github.GitHubSessionCaches.forCredential(credential, origins.hostIdentity)
        val authentication = dev.chungjungsoo.gptmobile.data.github.GitHubSessionCaches.authenticationForCredential(credential, origins.hostIdentity)
        val media = if (rawRepositoryText) "application/vnd.github.raw+json" else "application/vnd.github+json"
        val key = "${origins.rest}:${dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(credential)}:$method:$path" + if (rawRepositoryText) ":raw" else ""
        try {
            scheduler.executeForPath(path, key = if (method == "GET") "engineering:$key" else null, readOnly = method == "GET" || readOnlyHealthQuery) {
                check(!authentication.get()) { "GitHub authentication was rejected. Reconnect before retrying." }
                val route = path.substringBefore('?').substringBefore('#')
                limits.requireAvailable(
                    when {
                        route == "/graphql" -> "graphql"
                        route.startsWith("/search/") -> "search"
                        else -> "core"
                    }
                )
                // JSON reserialization changes receipt bytes; compact parsed snapshots are
                // retained by the report owner instead of caching raw source in this cache.
                val cached = if (method == "GET" && !rawRepositoryText) cache.get(key) else null
                val requestBody = body?.toString()?.toRequestBody(JSON_MEDIA)
                    ?: if (method in setOf("POST", "PUT", "PATCH")) ByteArray(0).toRequestBody(JSON_MEDIA) else null
                val request = Request.Builder()
                    .tag(dev.chungjungsoo.gptmobile.data.network.CapturedRequestPrivacy::class.java, privacy)
                    .url(if (path == "/graphql") origins.graphQl else "${origins.rest}$path")
                    .header("Authorization", "Bearer $credential")
                    .header("Accept", media)
                    .header("X-GitHub-Api-Version", dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceClient.API_VERSION)
                    .apply { cached?.etag?.takeIf(String::isNotBlank)?.let { header("If-None-Match", it) } }
                    .method(method, requestBody)
                    .build()
                fun readResponse(response: Response): String {
                    check(response.code != 304 || cached != null) { "GITHUB_CACHE_BODY_MISSING: unconditional revalidation returned no body." }
                    limits.record(io.ktor.http.Headers.build { response.headers.names().forEach { name -> appendAll(name, response.headers.values(name)) } }, response.code)
                    if (response.code == 401) authentication.set(true)
                    if (response.code in setOf(401, 403)) cache.clear()
                    if (response.code == 304 && cached != null) {
                        cache.revalidated(key, cached)
                        scheduler.recordCacheHit()
                        return cached.value.toString()
                    }
                    if (response.code !in 200..299) {
                        // Error text is inspected locally and bounded; never include response
                        // bodies, repository content or credentials in the exception/log.
                        val message = runCatching {
                            val payload = Json.parseToJsonElement(response.peekBody(8192).string()) as? JsonObject
                            (payload?.get("message") as? JsonPrimitive)?.contentOrNull.orEmpty()
                        }.getOrDefault("")
                        if (method == "GET" && response.code == 404 && path.endsWith("/protection") && message == "Branch not protected") {
                            throw EngineeringApiException(404, null, "EXPLICIT_BRANCH_NOT_PROTECTED")
                        }
                        throw engineeringApiFailure(
                            response.code,
                            response.header("Retry-After"),
                            response.header("X-RateLimit-Reset"),
                            response.header("X-RateLimit-Remaining"),
                            response.header("X-GitHub-SSO"),
                            message,
                            System.currentTimeMillis()
                        )
                    }
                    val output = java.io.ByteArrayOutputStream()
                    response.body?.byteStream()?.use { input ->
                        val buffer = ByteArray(8192)
                        while (output.size() <= 4 * 1024 * 1024) {
                            val count = input.read(buffer, 0, minOf(buffer.size, 4 * 1024 * 1024 + 1 - output.size()))
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                    check(output.size() <= 4 * 1024 * 1024) { "GitHub response exceeds inspection budget" }
                    val text = output.toString(Charsets.UTF_8.name())
                    scheduler.recordBytes(output.size().toLong())
                    if (method == "GET" && !rawRepositoryText) {
                        runCatching { Json.parseToJsonElement(text) }.getOrNull()?.let { cache.put(key, response.header("ETag"), it) }
                    } else if (method != "GET" && !readOnlyHealthQuery) {
                        cache.invalidateMutable()
                    }
                    return text
                }
                scheduler.recordRequest()
                val first = observedRead(path, method) { seen ->
                    http.newCall(request).awaitEngineeringResponse { response ->
                        seen(response)
                        if (method == "GET" && response.code == 304 && cached == null) null else readResponse(response)
                    }
                }
                first ?: run {
                    scheduler.recordRequest()
                    observedRead(path, method) { seen ->
                        http.newCall(request.newBuilder().removeHeader("If-None-Match").build()).awaitEngineeringResponse { response ->
                            seen(response)
                            readResponse(response)
                        }
                    }
                }
            }
        } catch (cooldown: GitHubCooldownActive) {
            // Keep the native watcher's deadline without counting local quota
            // admission as an HTTP transport failure in the scheduler circuit.
            val category = if (cooldown.remainingRequests == 0L) "GITHUB_PRIMARY_RATE_LIMITED" else "GITHUB_SECONDARY_RATE_LIMITED"
            throw EngineeringApiException(429, cooldown.retryNotBeforeMillis, category).apply { initCause(cooldown) }
        }
    }

    companion object {
        private val JSON_MEDIA = "application/json".toMediaType()

        // A lost response is an uncertain remote outcome, never permission to
        // replay an engineering mutation inside the HTTP transport.
        private val transport = OkHttpClient.Builder()
            .addNetworkInterceptor { chain ->
                val privacy = dev.chungjungsoo.gptmobile.data.network.ConversationPrivacyHttp.policy(chain.request())
                privacy.recheckAuthorization()
                if (privacy.conversation?.enabled == true) throw IOException("PRIVACY_SERVICE_UNVERIFIED")
                chain.proceed(chain.request())
            }
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .build()
        fun segment(value: String): String = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        fun root(owner: String, repo: String): String {
            require(owner.matches(Regex("[A-Za-z0-9-]+")) && repo.matches(Regex("[A-Za-z0-9._-]+")) && repo !in setOf(".", ".."))
            return "/repos/$owner/$repo"
        }
    }
}

/** Keep cancellation attached until bounded body consumption has closed the response. */
private suspend fun <T> Call.awaitEngineeringResponse(read: (Response) -> T): T = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            try {
                if (!continuation.isActive) {
                    response.close()
                    return
                }
                val result = response.use(read)
                if (continuation.isActive) continuation.resume(result)
            } catch (failure: Throwable) {
                if (continuation.isActive) continuation.resumeWithException(failure)
            }
        }
    })
}

/** Injectable transport construction also permits end-to-end controller tests without credentials. */
open class GitHubEngineeringApiFactory @javax.inject.Inject constructor() {
    internal open fun create(token: suspend () -> String?): GitHubEngineeringApi = GitHubEngineeringApi(token)
    internal fun createForEndpoint(endpoint: String?, token: suspend () -> String?): GitHubEngineeringApi =
        create(token).configureOrigins(dev.chungjungsoo.gptmobile.data.github.GitHubApiOrigins.fromEndpoint(endpoint))
}
