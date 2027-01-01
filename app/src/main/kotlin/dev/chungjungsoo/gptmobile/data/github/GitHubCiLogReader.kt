package dev.chungjungsoo.gptmobile.data.github

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import java.net.URI
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield

internal class GitHubCiLogReader(private val client: HttpClient, private val token: String, private val scheduler: GitHubRequestScheduler, private val cache: GitHubResponseCache, private val requestPriority: Int = 0, private val authenticationRejected: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean(), private val apiOrigins: GitHubApiOrigins = GitHubApiOrigins.GITHUB_COM, private val authorizeRead: suspend () -> Unit = {}) {
    data class Log(
        val text: String,
        val bytes: Int,
        val complete: Boolean,
        val sourceSha256: String = java.security.MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) },
        val transportComplete: Boolean = complete,
        val sourceBytes: Long? = bytes.toLong().takeIf { complete }
    )
    private data class Hop(val redirect: String? = null, val log: Log? = null)

    suspend fun read(path: String, immutable: Boolean, archiveEntry: String? = null, archiveDigest: String? = null, sourceBinding: String = ""): Log {
        currentCoroutineContext().ensureActive()
        authorizeRead()
        require(archiveEntry == null || archiveEntry in setOf("release-publication.json", "result.json", GitHubCiTestEvidence.ENTRY) && archiveDigest?.matches(Regex("[a-f0-9]{64}")) == true && path.endsWith("/zip"))
        require(path.startsWith("/") && !path.startsWith("//")) { "Use a relative GitHub API log path." }
        require(sourceBinding.length <= 4096)
        val cacheKey = "ci-log:${apiOrigins.rest}:${GitHubRepositoryStateStore.digest(token)}:$path:${archiveEntry.orEmpty()}:${archiveDigest.orEmpty()}:${GitHubRepositoryStateStore.digest(sourceBinding)}"
        check(!authenticationRejected.get()) { "GitHub authentication was rejected (HTTP 401). Reconnect the GitHub account before retrying any operation." }
        val forceLive = kotlinx.coroutines.currentCoroutineContext()[GitHubDispatchAccounting]?.forceLiveReads == true
        if (immutable && !forceLive) {
            val cached = if (archiveEntry == null) {
                cache.getCiLogSource(cacheKey)?.let { Log(it.content, it.bytes, true, it.sha256) to it.storedAtMillis }
            } else {
                cache.getDecodedBlobObservation(cacheKey)?.let { Log(it.content, it.content.encodeToByteArray().size, true) to it.storedAtMillis }
            }
            if (cached != null) {
                authorizeRead()
                currentCoroutineContext().ensureActive()
                check(!authenticationRejected.get()) { "GitHub authentication was rejected before cached CI source delivery." }
                GitHubDispatchAccounting.cached(cached.second, immutable = true)
                scheduler.recordCacheHit()
                return cached.first
            }
        }
        val result = scheduler.executeForPath(path, key = if (immutable) cacheKey else null, priority = requestPriority) {
            GitHubReadRetry.run {
                download(path, immutable, cacheKey, archiveEntry, archiveDigest)
            }
        }
        // A joined immutable read has its own caller authority after the wait.
        authorizeRead()
        currentCoroutineContext().ensureActive()
        check(!authenticationRejected.get()) { "GitHub authentication was rejected before CI source delivery." }
        return result
    }

    private suspend fun download(path: String, immutable: Boolean, cacheKey: String, archiveEntry: String?, archiveDigest: String?): Log {
        authorizeRead()
        check(!authenticationRejected.get()) { "GitHub authentication was rejected (HTTP 401). Reconnect the GitHub account before retrying any operation." }
        val network = client.config { followRedirects = false }
        try {
            var url = "${apiOrigins.rest}$path"
            val seen = mutableSetOf<String>()
            var refreshedExpiredRedirect = false
            for (hop in 0..5) {
                authorizeRead()
                require(seen.add(url)) { "CI log redirect loop." }
                val target = URI(url)
                val apiRequest = apiOrigins.acceptsApiUrl(url)
                require(target.scheme == "https" && target.userInfo == null && target.host != null && (apiRequest || target.port == -1 || target.port == 443)) { "Unsafe CI log redirect." }
                val host = target.host.lowercase()
                require(apiRequest || host.endsWith(".githubusercontent.com") || host.endsWith(".blob.core.windows.net") || host.endsWith(".amazonaws.com")) { "CI log redirect is outside GitHub artifact storage." }
                scheduler.recordRequest()
                val observationId = GitHubDispatchAccounting.started(mutation = false, path = path, retryTarget = url)
                val hopResult = network.prepareGet(url) {
                    header(HttpHeaders.UserAgent, "GPT-Mobile-App")
                    if (apiRequest) {
                        header(HttpHeaders.Accept, "application/vnd.github+json")
                        header("X-GitHub-Api-Version", GitHubWorkspaceClient.API_VERSION)
                        if (token.isNotBlank()) header(HttpHeaders.Authorization, "Bearer $token")
                    }
                }.execute responseBlock@{ response ->
                    GitHubDispatchAccounting.responded(mutation = false, status = response.status.value, requestId = observationId, serverRequestId = response.headers["X-GitHub-Request-Id"])
                    val channel = response.bodyAsChannel()
                    try {
                        if (response.status.value in setOf(301, 302, 303, 307, 308)) {
                            val location = response.headers[HttpHeaders.Location] ?: error("CI log redirect has no location.")
                            return@responseBlock Hop(redirect = target.resolve(location).toASCIIString())
                        }
                        if (apiRequest && response.status.value in setOf(401, 403)) {
                            if (response.status.value == 401) authenticationRejected.set(true)
                            cache.clear()
                        }
                        if (!apiRequest && response.status.value in setOf(403, 404) && !refreshedExpiredRedirect) {
                            // Signed storage URLs expire. Refresh the GitHub redirect once;
                            // never retry an API permission denial or forward credentials.
                            refreshedExpiredRedirect = true
                            seen.clear()
                            return@responseBlock Hop(redirect = "${apiOrigins.rest}$path")
                        }
                        if (GitHubReadRetry.transientStatus(response.status.value)) {
                            throw GitHubReadRetry.HttpFailure(response.status.value, response.headers[HttpHeaders.RetryAfter])
                        }
                        check(response.status.value in 200..299) { "GitHub CI log HTTP ${response.status.value}." }
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        var eof = false
                        while (output.size() <= MAX_LOG_BYTES) {
                            val read = channel.readAvailable(buffer, 0, minOf(buffer.size, MAX_LOG_BYTES + 1 - output.size()))
                            if (read < 0) {
                                eof = true
                                break
                            }
                            if (read == 0) {
                                yield()
                                continue
                            }
                            output.write(buffer, 0, read)
                            scheduler.recordBytes(read.toLong())
                            if (output.size() > MAX_LOG_BYTES) break
                        }
                        val bytes = output.toByteArray()
                        val complete = eof && bytes.size <= MAX_LOG_BYTES
                        val declaredBytes = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                        if (complete && declaredBytes != null && response.headers[HttpHeaders.ContentEncoding] == null && bytes.size.toLong() != declaredBytes) {
                            throw java.io.EOFException("Incomplete GitHub CI log body")
                        }
                        val text = if (archiveEntry != null) {
                            check(complete) { "CI evidence archive exceeds the byte limit." }
                            if (archiveEntry == "result.json") GitHubPhoneBenchmarkApi.archive(bytes, requireNotNull(archiveDigest)) else GitHubReleaseEvidence.archive(bytes, archiveEntry, requireNotNull(archiveDigest))
                        } else {
                            bytes.copyOf(minOf(bytes.size, MAX_LOG_BYTES)).decodeToString(throwOnInvalidSequence = complete)
                        }
                        authorizeRead()
                        check(!authenticationRejected.get()) { "GitHub authentication was rejected before CI source delivery." }
                        val captured = bytes.copyOf(minOf(bytes.size, MAX_LOG_BYTES))
                        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(if (archiveEntry == null) captured else text.encodeToByteArray()).joinToString("") { "%02x".format(it) }
                        if (immutable && complete) {
                            if (archiveEntry == null) cache.putCiLogSource(cacheKey, text, captured.size, digest) else cache.putDecodedBlob(cacheKey, text)
                        }
                        return@responseBlock Hop(log = Log(text, captured.size, complete, digest, complete, if (complete) captured.size.toLong() else declaredBytes))
                    } finally {
                        channel.cancel(null)
                    }
                }
                if (hopResult.redirect != null) url = hopResult.redirect else return requireNotNull(hopResult.log)
            }
            error("Too many CI log redirects.")
        } finally {
            network.close()
        }
    }

    companion object {
        const val MAX_LOG_BYTES = GitHubResponseCache.MAX_CI_LOG_BYTES
    }
}
