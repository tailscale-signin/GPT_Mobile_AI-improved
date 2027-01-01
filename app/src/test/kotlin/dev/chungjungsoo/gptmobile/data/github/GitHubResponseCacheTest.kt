package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubResponseCacheTest {
    private val root = "/repos/owner/project"
    private val sha = "a".repeat(40)

    @Test fun completedLogSourcesShareAnAggregateByteAndEntryBoundWithAccessOrderEviction() {
        val cache = GitHubResponseCache()
        val digest = "d".repeat(64)
        repeat(8) { cache.putCiLogSource("job-$it", "log-$it", 5, digest) }
        assertEquals("log-0", cache.getCiLogSource("job-0")?.content)
        cache.putCiLogSource("job-8", "log-8", 5, digest)
        assertNull(cache.getCiLogSource("job-1"))
        assertEquals("log-0", cache.getCiLogSource("job-0")?.content)
        cache.putCiLogSource("large", "x".repeat(GitHubResponseCache.MAX_CI_LOG_BYTES), GitHubResponseCache.MAX_CI_LOG_BYTES, digest)
        assertNull(cache.getCiLogSource("job-0"))
        assertEquals(GitHubResponseCache.MAX_CI_LOG_BYTES, cache.getCiLogSource("large")?.bytes)
        cache.clear()
        assertNull(cache.getCiLogSource("large"))
    }

    @Test fun immutableReadsRequireTheExactGitObjectEndpointOrPinnedContents() {
        for (path in listOf("/commits/$sha?page=2", "/git/commits/$sha", "/git/trees/$sha?recursive=1", "/git/blobs/$sha", "/contents?ref=$sha", "/contents/src/check-runs.kt?ref=$sha", "/compare/$sha...$sha?per_page=10&page=2")) {
            assertTrue(path, GitHubResponseCache.isImmutableRequest(root + path))
        }
        for (path in listOf("/commits/$sha/check-runs", "/commits/$sha/pulls", "/commits/$sha/status", "/commits/${sha}a", "/issues?ref=$sha", "/contents/docs/commits/$sha", "/contents/file?ref=main&ref=$sha", "/compare/main...$sha", "/compare/$sha...main", "/compare/$sha...$sha/files")) {
            assertFalse(path, GitHubResponseCache.isImmutableRequest(root + path))
        }
    }

    @Test fun lateNotModifiedCannotRestoreAnInvalidatedOrReplacedBody() {
        val cache = GitHubResponseCache()
        cache.put("key", "old", JsonPrimitive("old"))
        val old = requireNotNull(cache.get("key"))
        cache.revalidated("key", old)
        assertSame(old.value, cache.get("key")?.value)
        cache.invalidateMutable()
        cache.revalidated("key", old)
        assertNull(cache.get("key"))
        cache.put("key", "new", JsonPrimitive("new"))
        cache.revalidated("key", old)
        assertEquals("new", cache.get("key")?.etag)
    }

    @Test fun measuredHttpBodiesRespectReplacementEvictionAndMutationInvalidation() {
        val cache = GitHubResponseCache(maxCharacters = 10)
        val value = JsonPrimitive("ok")
        cache.putResponse("tree", null, value, immutable = true, bodyCharacters = 6)
        cache.putResponse("list", "etag", value, immutable = false, bodyCharacters = 4)
        cache.invalidateMutable()
        assertSame(value, cache.get("tree")?.value)
        assertNull(cache.get("list"))
        cache.putResponse("list", "new", value, immutable = false, bodyCharacters = 5)
        assertNull(cache.get("tree"))
        cache.putResponse("list", "large", value, immutable = false, bodyCharacters = 11)
        assertNull(cache.get("list"))
    }

    @Test fun uncacheableReplacementEvictsPreviouslyEligibleBody() {
        val cache = GitHubResponseCache(maxCharacters = 10)
        for ((etag, replacement) in listOf("new" to "too long to retain", null to "small")) {
            cache.put("key", "old", JsonPrimitive("old"))
            cache.put("key", etag, JsonPrimitive(replacement))
            assertNull(cache.get("key"))
        }
    }

    @Test fun revalidationPreservesOmittedLinkAndReplacesExplicitMetadataWithinTheBudget() {
        val cache = GitHubResponseCache(maxCharacters = 12)
        val value = JsonPrimitive("body")
        cache.putResponse("key", "etag", value, immutable = false, bodyCharacters = 4, link = "next")
        cache.revalidated("key", requireNotNull(cache.get("key")))
        assertEquals("next", cache.get("key")?.link)
        cache.revalidated("key", requireNotNull(cache.get("key")), link = "terminal")
        assertEquals("terminal", cache.get("key")?.link)
        assertSame(value, cache.get("key")?.value)
        cache.revalidated("key", requireNotNull(cache.get("key")), link = "too-long-header")
        assertNull(cache.get("key"))
    }
}
