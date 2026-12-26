package dev.chungjungsoo.gptmobile.data.github

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Read-only discovery for the workspace Builds tab. One page loads 30 releases or
 * 10 successful branch runs. Artifact enumeration and response bodies are bounded;
 * cancellation never becomes a normal failure and credentials never enter errors.
 */
class GitHubBuildCatalog(
    private val token: String,
    private val client: HttpClient = sharedClient,
    private val scheduler: GitHubRequestScheduler = GitHubSessionCaches.schedulerForCredential(token)
) {
    private val rateLimits = if (client === sharedClient) {
        GitHubSessionCaches.rateLimitsForCredential(token)
    } else {
        GitHubRateLimitManager()
    }

    private val cache = if (client === sharedClient) GitHubSessionCaches.forCredential(token) else GitHubResponseCache()

    /** Pin once, then refresh evidence for that exact revision even if another worker pushes. */
    suspend fun candidateReadiness(owner: String, repo: String, branch: String, pinnedSha: String? = null): GitHubReleaseCandidate {
        val root = repositoryRoot(owner, repo)
        require(branch.isNotBlank() && branch.length <= 512 && branch.none(Char::isISOControl)) { "Choose a valid candidate branch." }
        require(pinnedSha == null || COMMIT_SHA.matches(pinnedSha)) { "Choose an immutable candidate revision." }
        suspend fun head(): String {
            val branchValue = get("$root/branches/${GitHubWorkspaceClient.segment(branch)}", fresh = true).value as? JsonObject ?: invalidResponse()
            return (branchValue["commit"] as? JsonObject)?.string("sha")?.takeIf(COMMIT_SHA::matches) ?: invalidResponse()
        }
        val before = head()
        val candidate = pinnedSha ?: before
        val evidence = coroutineScope {
            listOf(
                "$root/commits/$candidate/check-runs?filter=latest&per_page=100",
                "$root/commits/$candidate/status?per_page=100",
                "$root/commits/$candidate/pulls?per_page=100"
            ).map { path -> async { get(path, fresh = true) } }.awaitAll()
        }
        val after = head()
        val pulls = evidence[2].value as? JsonArray ?: invalidResponse()
        return GitHubReleaseCandidate.project(
            "$owner/$repo", branch, candidate, before, after,
            evidence[0].value as? JsonObject ?: invalidResponse(),
            evidence[1].value as? JsonObject ?: invalidResponse(),
            pulls,
            complete = evidence.none { it.hasNext == true } && (pulls.size < 100 || evidence[2].hasNext == false)
        )
    }

    suspend fun releases(owner: String, repo: String, page: Int = 1): GitHubBuildPage {
        val root = repositoryRoot(owner, repo)
        require(page in 1..MAX_PAGES) { "Choose a valid release page." }
        val response = get("$root/releases?per_page=$RELEASES_PER_PAGE&page=$page")
        val releases = response.value as? JsonArray ?: invalidResponse()
        val builds = releases.mapNotNull { it as? JsonObject }.filter {
            it.boolean("draft") != true && it.string("published_at").isNotBlank()
        }.flatMap { release ->
            val tag = release.string("tag_name")
            if (tag.isBlank()) return@flatMap emptyList()
            val nexus = "$owner/$repo".equals("tailscale-signin/GPT_Mobile_AI-improved", ignoreCase = true)
            if (nexus && dev.chungjungsoo.gptmobile.CompanionUpdates.Kind.entries.any { tag.startsWith(it.tagPrefix) }) {
                return@flatMap emptyList()
            }
            val title = release.string("name").ifBlank { tag }
            (release["assets"] as? JsonArray).orEmpty().mapNotNull asset@{ item ->
                val asset = item as? JsonObject ?: return@asset null
                val name = asset.string("name")
                if (nexus && tag.endsWith("-modular") && name != "base.apk") return@asset null
                val id = asset.positiveId("id") ?: return@asset null
                if (!name.endsWith(".apk", ignoreCase = true) || asset.string("state") != "uploaded") return@asset null
                GitHubApkBuild(
                    id = "release:$owner/$repo:$id",
                    owner = owner,
                    repo = repo,
                    source = GitHubBuildSource.RELEASE,
                    assetId = id,
                    title = title,
                    fileName = name,
                    sizeBytes = asset.long("size")?.coerceAtLeast(0) ?: 0,
                    createdAt = release.string("published_at"),
                    detailsUrl = "$WEB_ROOT/${GitHubWorkspaceClient.segment(owner)}/${GitHubWorkspaceClient.segment(repo)}/releases/tag/${GitHubWorkspaceClient.segment(tag)}",
                    commitSha = release.string("target_commitish").takeIf(COMMIT_SHA::matches),
                    releaseTag = tag,
                    prerelease = release.boolean("prerelease") == true,
                    digest = asset.string("digest").takeIf { it.isNotBlank() }
                )
            }
        }
        return GitHubBuildPage(
            builds = newestFirst(builds),
            hasMore = page < MAX_PAGES && (response.hasNext ?: (releases.size == RELEASES_PER_PAGE))
        )
    }

    suspend fun workflowBuilds(owner: String, repo: String, branch: String, page: Int = 1): GitHubBuildPage {
        val root = repositoryRoot(owner, repo)
        require(branch.isNotBlank() && branch.length <= 512 && branch.none(Char::isISOControl)) { "Choose a valid branch for workflow builds." }
        require(page in 1..MAX_WORKFLOW_PAGES) { "Choose a valid workflow page." }
        val response = get("$root/actions/runs?branch=${GitHubWorkspaceClient.segment(branch)}&status=success&per_page=$RUNS_PER_PAGE&page=$page")
        val result = response.value as? JsonObject ?: invalidResponse()
        val runs = result["workflow_runs"] as? JsonArray ?: invalidResponse()
        // Branch filters also match fork PR heads; verify the selected repository before listing artifacts.
        val successfulRuns = runs.mapNotNull { it as? JsonObject }.filter {
            it.string("status") == "completed" &&
                it.string("conclusion") == "success" &&
                it.string("head_branch") == branch &&
                (it["head_repository"] as? JsonObject)?.string("full_name")?.equals("$owner/$repo", ignoreCase = true) == true &&
                it.positiveId("id") != null
        }.take(RUNS_PER_PAGE)
        val permits = Semaphore(3)
        val builds = coroutineScope {
            successfulRuns.map { run ->
                async {
                    permits.withPermit { artifactsForRun(owner, repo, root, branch, run) }
                }
            }.awaitAll().flatten()
        }
        val moreByCount = result.long("total_count")?.let { page.toLong() * RUNS_PER_PAGE < it }
        return GitHubBuildPage(
            builds = newestFirst(builds),
            hasMore = page < MAX_WORKFLOW_PAGES &&
                runs.isNotEmpty() &&
                (response.hasNext ?: moreByCount ?: (runs.size == RUNS_PER_PAGE))
        )
    }

    private suspend fun artifactsForRun(owner: String, repo: String, root: String, branch: String, run: JsonObject): List<GitHubApkBuild> {
        val runId = run.positiveId("id") ?: return emptyList()
        val builds = mutableListOf<GitHubApkBuild>()
        for (page in 1..MAX_ARTIFACT_PAGES) {
            val response = get("$root/actions/runs/$runId/artifacts?per_page=$ARTIFACTS_PER_PAGE&page=$page", immutable = true, identitySuffix = run.string("run_attempt") + ":" + run.string("updated_at"))
            val result = response.value as? JsonObject ?: invalidResponse()
            val artifacts = result["artifacts"] as? JsonArray ?: invalidResponse()
            artifacts.mapNotNull { it as? JsonObject }.forEach { artifact ->
                val id = artifact.positiveId("id") ?: return@forEach
                val name = artifact.string("name")
                if (!likelyApkArtifact(name)) return@forEach
                builds += GitHubApkBuild(
                    id = "workflow:$owner/$repo:$id",
                    owner = owner,
                    repo = repo,
                    source = GitHubBuildSource.WORKFLOW,
                    assetId = id,
                    title = run.string("display_title").ifBlank { run.string("name") }.ifBlank { "Workflow build #$runId" },
                    fileName = if (name.endsWith(".zip", ignoreCase = true)) name else "$name.zip",
                    sizeBytes = artifact.long("size_in_bytes")?.coerceAtLeast(0) ?: 0,
                    createdAt = artifact.string("created_at").ifBlank { run.string("created_at") },
                    detailsUrl = "$WEB_ROOT/${GitHubWorkspaceClient.segment(owner)}/${GitHubWorkspaceClient.segment(repo)}/actions/runs/$runId",
                    branch = branch,
                    commitSha = run.string("head_sha").takeIf(COMMIT_SHA::matches),
                    expired = artifact.boolean("expired") == true || runCatching { java.time.Instant.parse(artifact.string("expires_at")).toEpochMilli() <= System.currentTimeMillis() }.getOrDefault(false),
                    digest = artifact.string("digest").takeIf { it.isNotBlank() },
                    runId = runId,
                    runAttempt = run.long("run_attempt")?.takeIf { it in 1..Int.MAX_VALUE }?.toInt()
                )
            }
            val more = response.hasNext ?: result.long("total_count")?.let { page.toLong() * ARTIFACTS_PER_PAGE < it }
                ?: (artifacts.size == ARTIFACTS_PER_PAGE)
            if (!more) return builds
        }
        throw CatalogFailure("A workflow run has too many artifacts to list here. Open the run on GitHub to inspect its builds.")
    }

    private suspend fun get(path: String, immutable: Boolean = false, identitySuffix: String = "", fresh: Boolean = false): ApiPage {
        val key = "build-catalog:$path:$identitySuffix"
        val cached = cache.get(key)
        fun cachedPage(): ApiPage = ApiPage(requireNotNull(cached).value.jsonObject.getValue("value"), cached.value.jsonObject["has_next"]?.jsonPrimitive?.booleanOrNull)
        if (!fresh && cached != null && (immutable || System.currentTimeMillis() - cached.storedAtMillis < 15000)) {
            scheduler.recordCacheHit()
            return cachedPage()
        }
        try {
            return scheduler.executeForPath(path, key = if (immutable) key else null) {
                try {
                    rateLimits.requireAvailable("core")
                } catch (_: IllegalStateException) {
                    throw CatalogFailure("GitHub is limiting requests. Wait for its limit to reset, then refresh the builds.")
                }
                scheduler.recordRequest()
                client.prepareGet("$API_ROOT$path") {
                    header(HttpHeaders.Accept, "application/vnd.github+json")
                    header(HttpHeaders.UserAgent, "GPT-Mobile-App")
                    header("X-GitHub-Api-Version", GitHubWorkspaceClient.API_VERSION)
                    if (token.isNotBlank()) header(HttpHeaders.Authorization, "Bearer $token")
                    if (!fresh) cached?.etag?.takeIf { it.isNotBlank() }?.let { header(HttpHeaders.IfNoneMatch, it) }
                }.execute response@{ response ->
                    rateLimits.record(response.headers, response.status.value)
                    if (response.status.value == 304 && cached != null) {
                        cache.revalidated(key, cached)
                        scheduler.recordCacheHit()
                        return@response cachedPage()
                    }
                    if (!response.status.isSuccess()) {
                        response.bodyAsChannel().cancel(null)
                        val rateLimited = response.status.value == 429 ||
                            response.status.value == 403 &&
                            (response.headers["X-RateLimit-Remaining"] == "0" || response.headers["Retry-After"] != null)
                        throw CatalogFailure(
                            when {
                                rateLimited -> "GitHub is limiting requests. Wait for its limit to reset, then refresh the builds."
                                response.status.value == 401 -> "Reconnect this GitHub account to load its builds."
                                response.status.value == 403 -> "GitHub denied build access. Check repository access and Actions read permission for workflow builds."
                                response.status.value == 404 -> "GitHub could not find these builds or this account cannot access them."
                                else -> "GitHub could not load builds (HTTP ${response.status.value}). Try again."
                            }
                        )
                    }
                    val declaredSize = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                    val channel = response.bodyAsChannel()
                    val output = ByteArrayOutputStream()
                    try {
                        if (declaredSize != null && declaredSize > MAX_METADATA_BYTES) throw CatalogFailure("GitHub build metadata is too large to display.")
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (output.size() <= MAX_METADATA_BYTES) {
                            val count = channel.readAvailable(buffer, 0, minOf(buffer.size, MAX_METADATA_BYTES + 1 - output.size()))
                            if (count < 0) break
                            if (count == 0) {
                                yield()
                            } else {
                                output.write(buffer, 0, count)
                                scheduler.recordBytes(count.toLong())
                            }
                        }
                        if (output.size() > MAX_METADATA_BYTES) throw CatalogFailure("GitHub build metadata is too large to display.")
                    } finally {
                        channel.cancel(null)
                    }
                    ApiPage(
                        value = Json.parseToJsonElement(output.toByteArray().decodeToString(throwOnInvalidSequence = true)),
                        // Pagination URLs never become request targets; later calls construct their own page path.
                        hasNext = response.headers[HttpHeaders.Link]?.let { NEXT_LINK.containsMatchIn(it) }
                    ).also { result ->
                        cache.put(
                            key,
                            response.headers[HttpHeaders.ETag] ?: "",
                            kotlinx.serialization.json.buildJsonObject {
                                put("value", result.value)
                                result.hasNext?.let { put("has_next", JsonPrimitive(it)) }
                            },
                            immutable = immutable,
                            allowWithoutEtag = true
                        )
                    }
                }
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: CatalogFailure) {
            throw failure
        } catch (_: Exception) {
            throw CatalogFailure("Could not load GitHub builds. Check the connection and try again.")
        }
    }

    private data class ApiPage(val value: JsonElement, val hasNext: Boolean?)
    private class CatalogFailure(message: String) : IllegalStateException(message)

    companion object {
        private const val API_ROOT = "https://api.github.com"
        private const val WEB_ROOT = "https://github.com"
        private const val RELEASES_PER_PAGE = 30
        private const val RUNS_PER_PAGE = 10
        private const val ARTIFACTS_PER_PAGE = 100
        private const val MAX_ARTIFACT_PAGES = 3
        private const val MAX_PAGES = 1000

        // GitHub limits filtered workflow searches to 1,000 runs.
        private const val MAX_WORKFLOW_PAGES = 100
        private const val MAX_METADATA_BYTES = 4 * 1024 * 1024
        private val REPOSITORY_PART = Regex("[A-Za-z0-9_.-]+")
        private val COMMIT_SHA = Regex("[a-fA-F0-9]{40}")
        private val NEXT_LINK = Regex("rel\\s*=\\s*\"?next(?:\"|[;\\s]|$)")
        private val APK_TOKEN = Regex("(?:^|[-_. ])apk(?:$|[-_. ])")
        private val NON_BUILD_TOKEN = Regex("(?:^|[-_. ])(?:report|reports|coverage|log|logs|symbols|mapping|idsig|aab|provenance)(?:$|[-_. ])")
        private val APP_BUILD = Regex("^(?:app|android)[-_.](?:.*[-_.])?(?:debug|release)(?:[-_.].*)?$")
        private val sharedClient by lazy {
            HttpClient(OkHttp) {
                followRedirects = false
                install(dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolStatisticsHttpPlugin)
                install(HttpTimeout) {
                    requestTimeoutMillis = 30_000
                    connectTimeoutMillis = 15_000
                    socketTimeoutMillis = 30_000
                }
            }
        }

        private fun repositoryRoot(owner: String, repo: String): String {
            require(
                owner.length in 1..100 &&
                    repo.length in 1..100 &&
                    REPOSITORY_PART.matches(owner) &&
                    REPOSITORY_PART.matches(repo) &&
                    owner !in setOf(".", "..") &&
                    repo !in setOf(".", "..")
            ) {
                "Choose a valid GitHub repository."
            }
            return "/repos/${GitHubWorkspaceClient.segment(owner)}/${GitHubWorkspaceClient.segment(repo)}"
        }

        private fun likelyApkArtifact(name: String): Boolean {
            val normalized = name.lowercase(Locale.ROOT).removeSuffix(".zip")
            if (normalized.isBlank() || NON_BUILD_TOKEN.containsMatchIn(normalized)) return false
            return normalized.endsWith(".apk") ||
                APK_TOKEN.containsMatchIn(normalized) ||
                APP_BUILD.matches(normalized) ||
                normalized.startsWith("signed-release-")
        }

        private fun newestFirst(builds: List<GitHubApkBuild>): List<GitHubApkBuild> = builds.distinctBy { it.id }
            .sortedWith(compareByDescending<GitHubApkBuild> { it.createdAt }.thenBy { it.fileName.lowercase(Locale.ROOT) })

        private fun JsonObject.string(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
        private fun JsonObject.boolean(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
        private fun JsonObject.positiveId(key: String): Long? = long(key)?.takeIf { it > 0 }
        private fun invalidResponse(): Nothing = throw CatalogFailure("GitHub returned incomplete build metadata. Refresh and try again.")
    }
}
