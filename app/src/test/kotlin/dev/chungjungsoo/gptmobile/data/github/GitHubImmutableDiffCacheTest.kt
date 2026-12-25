package dev.chungjungsoo.gptmobile.data.github

import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubImmutableDiffCacheTest {
    private val base = "a".repeat(40)
    private val head = "b".repeat(40)
    private val path = "/repos/owner/repo/compare/$base...$head?per_page=10&page=1"
    private val body = buildJsonObject { put("patch", "PRIVATE_DIFF_CANARY") }

    @Test fun pinnedBodiesSurviveRestartAndRetainTheirOriginalObservationAndPagination() = runBlocking {
        val directory = Files.createTempDirectory("immutable-diff-cache").toFile()
        try {
            GitHubImmutableDiffCache(GitHubRepositoryStateStore(directory), "connection").retain("account-and-credential", path, body, "etag", "next", 1000)
            val cache = GitHubImmutableDiffCache(GitHubRepositoryStateStore(directory), "connection")
            val restored = requireNotNull(cache.read("account-and-credential", path))
            assertEquals(body, restored.value)
            assertEquals(1000L, restored.storedAtMillis)
            assertEquals("etag", restored.etag)
            assertEquals("next", restored.link)
            assertTrue(restored.immutable)
            assertEquals(3, directory.resolve("source-blobs").listFiles()!!.size)
            assertTrue(directory.resolve("source-blobs").listFiles()!!.none { it.readBytes().decodeToString().contains("PRIVATE_DIFF_CANARY") })
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun accountConnectionHostCredentialAndPageIdentityCannotShareDifferentBodies() = runBlocking {
        val store = GitHubRepositoryStateStore()
        val cache = GitHubImmutableDiffCache(store, "connection")
        cache.retain("https://github.com:account:credential", path, body, null, null, 1000)
        for (identity in listOf("https://enterprise.test:account:credential", "https://github.com:other:credential", "https://github.com:account:rotated")) {
            assertNull(cache.read(identity, path))
        }
        assertNull(GitHubImmutableDiffCache(store, "other").read("https://github.com:account:credential", path))
        assertNull(cache.read("https://github.com:account:credential", path.replace("page=1", "page=2")))
        assertNull(cache.read("https://github.com:account:credential", path.replace(head, "c".repeat(40))))
    }

    @Test fun movingRefsChecksPullsAndMalformedPairsNeverBecomeImmutable() = runBlocking {
        val cache = GitHubImmutableDiffCache(GitHubRepositoryStateStore(), "connection")
        for (candidate in listOf(path.replace(base, "main"), path.replace(head, "main"), path.replace("...", ".."), "/repos/owner/repo/commits/$head/check-runs", "/repos/owner/repo/pulls/1/files", path.substringBefore('?') + "/extra")) {
            assertFalse(candidate, GitHubResponseCache.isImmutableComparison(candidate))
            cache.retain("identity", candidate, body, null, null, 1000)
            assertNull(candidate, cache.read("identity", candidate))
        }
        assertTrue(GitHubResponseCache.isImmutableComparison(path.replace(base, "a".repeat(64)).replace(head, "b".repeat(64))))
    }

    @Test fun unreadableOrOversizedOptionalCacheDoesNotDiscardASuccessfulObservation() = runBlocking {
        val directory = Files.createTempDirectory("immutable-diff-unavailable").toFile()
        try {
            val blocked = directory.resolve("not-directory").apply { writeText("occupied") }
            val cache = GitHubImmutableDiffCache(GitHubRepositoryStateStore(blocked), "connection")
            cache.retain("identity", path, body, null, null, 1000)
            assertNull(cache.read("identity", path))
            val memory = GitHubImmutableDiffCache(GitHubRepositoryStateStore(), "connection")
            memory.retain("identity", path, buildJsonObject { put("patch", "x".repeat(GitHubRepositoryStateStore.MAX_RECORD_BYTES)) }, null, null, 1000)
            assertNull(memory.read("identity", path))
            memory.retain("identity", path, JsonPrimitive("invalid comparison"), null, null, 1000)
            assertNull(memory.read("identity", path))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun repositoryDenialInvalidatesRestartedAndAlreadyOpenClientsButKeepsOtherRepositories() = runBlocking {
        val directory = Files.createTempDirectory("immutable-diff-denied").toFile()
        try {
            val original = GitHubImmutableDiffCache(GitHubRepositoryStateStore(directory), "connection")
            original.retain("identity", path, body)
            val otherPath = path.replace("/owner/repo/", "/owner/other/")
            original.retain("identity", otherPath, body)
            val beforeDenial = requireNotNull(original.capture("identity", path))
            GitHubImmutableDiffCache(GitHubRepositoryStateStore(directory), "connection").invalidate("identity", "/repos/owner/repo/issues", 403)
            assertNull(original.read("identity", path))
            assertEquals(body, original.read("identity", otherPath)?.value)
            val restarted = GitHubImmutableDiffCache(GitHubRepositoryStateStore(directory), "connection")
            assertNull(restarted.read("identity", path))
            original.write("identity", path, body, null, null, 2000, beforeDenial)
            assertNull(restarted.read("identity", path))
            restarted.retain("identity", path, body, observed = 3000)
            assertEquals(3000L, restarted.read("identity", path)?.storedAtMillis)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun globalAuthenticationDenialInvalidatesEveryRepositoryAcrossRestart() = runBlocking {
        val directory = Files.createTempDirectory("immutable-diff-auth").toFile()
        try {
            val cache = GitHubImmutableDiffCache(GitHubRepositoryStateStore(directory), "connection")
            val otherPath = path.replace("/owner/repo/", "/owner/other/")
            cache.retain("identity", path, body)
            cache.retain("identity", otherPath, body)
            cache.invalidate("identity", "/rate_limit", 401)
            val restored = GitHubImmutableDiffCache(GitHubRepositoryStateStore(directory), "connection")
            assertNull(restored.read("identity", path))
            assertNull(restored.read("identity", otherPath))
            restored.retain("identity", path, body, observed = 4000)
            assertEquals(4000L, restored.read("identity", path)?.storedAtMillis)
            assertNull(restored.read("identity", otherPath))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun evictedGenerationNeverRequalifiesAnOlderBody() = runBlocking {
        val store = GitHubRepositoryStateStore()
        val cache = GitHubImmutableDiffCache(store, "connection")
        cache.retain("identity", path, body)
        store.remove("immutable-diff:" + GitHubRepositoryStateStore.digest("connection:identity"), "source-diff:authority:credential")
        assertNull(cache.read("identity", path))
        requireNotNull(cache.capture("identity", path))
        assertNull(cache.read("identity", path))
    }

    private suspend fun GitHubImmutableDiffCache.retain(identity: String, path: String, body: JsonElement, etag: String? = null, link: String? = null, observed: Long = 1000) {
        capture(identity, path)?.let { write(identity, path, body, etag, link, observed, it) }
    }

    @Test fun cancellationDoesNotBecomeACacheMiss() = runBlocking {
        val cache = GitHubImmutableDiffCache(GitHubRepositoryStateStore(), "connection")
        val failure = runCatching {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Job().apply { cancel() }) { cache.read("identity", path) }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
    }
}
