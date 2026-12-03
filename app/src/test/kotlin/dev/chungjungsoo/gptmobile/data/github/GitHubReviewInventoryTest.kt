package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class GitHubReviewInventoryTest {
    private val repository = "owner/repo"
    private val base = "a".repeat(40)
    private val head = "b".repeat(40)
    private val args = buildJsonObject {
        put("review_inventory", true)
        put("pull_number", 7)
        put("expected_base_sha", base)
        put("expected_head_sha", head)
    }

    private inner class Fixture(val total: Int) {
        val saved = mutableMapOf<String, JsonObject>()
        val reads = mutableListOf<Int>()
        var stopAt: Int? = null
        var duplicate = false
        var moved = false
        var movingDuringRead = false
        var denied = false
        var onFetch: suspend (Int) -> Unit = {}
        suspend fun collect(maxNewPages: Int = Int.MAX_VALUE) = GitHubReviewInventory.collect(
            repository, 7, base, head,
            maxNewPages = maxNewPages,
            metadata = {
                fun ref(sha: String) = buildJsonObject {
                    put("sha", sha)
                    put("repo", buildJsonObject { put("full_name", repository) })
                }
                buildJsonObject {
                    put("number", 7)
                    put("base", ref(base))
                    put("head", ref(if (moved) "c".repeat(40) else head))
                    put("changed_files", total)
                }
            },
            page = { page, size ->
                onFetch(page)
                reads += page
                if (page == stopAt) error("interrupted")
                if (movingDuringRead) moved = true
                JsonArray(
                    ((page - 1) * size until minOf(total, page * size)).map { index ->
                        buildJsonObject {
                            put(
                                "filename",
                                if (index == total - 1 && duplicate) {
                                    "src/0.kt"
                                } else if (index == total - 1) {
                                    "tests/ReviewTest.kt"
                                } else {
                                    "src/$index.kt"
                                }
                            )
                            put("status", "modified")
                            put("changes", index)
                            put("patch", "@@ -11,2 +13,2 @@\n-private old body\n+private new body")
                        }
                    }
                )
            },
            load = saved::get,
            save = { key, value -> saved[key] = value },
            checkAuthority = { check(!denied) }
        )
    }

    @Test fun largeInventoryReturnsMetadataAndCountsDistinctPathsIndependentlyOfSourceReview() = runBlocking {
        val fixture = Fixture(2233)
        val result = fixture.collect()
        assertEquals((1..45).toList(), fixture.reads)
        assertEquals(2233, GitHubReviewInventory.verifiedTotal(args, result, repository))
        assertEquals(8, (result["files"] as JsonArray).size)
        assertFalse(result.toString().contains("private new body"))
        assertEquals(JsonPrimitive(false), (result["review_inventory"] as JsonObject)["source_review_verified"])
        assertNull(GitHubReviewInventory.verifiedTotal(JsonObject(args + ("expected_head_sha" to JsonPrimitive(base))), result, repository))
        assertNull(GitHubReviewInventory.verifiedTotal(args, result, "other/repo"))
    }

    @Test fun resumeReacquiresMissingOrAlteredPagesAndChecksCurrentAuthority() = runBlocking {
        val fixture = Fixture(135)
        fixture.stopAt = 3
        assertThrows(IllegalStateException::class.java) { runBlocking { fixture.collect() } }
        assertEquals(2, fixture.saved.size)
        fixture.stopAt = null
        fixture.reads.clear()
        fixture.collect()
        assertEquals(listOf(3), fixture.reads)
        val key = fixture.saved.keys.first()
        fixture.saved[key] = JsonObject(fixture.saved.getValue(key) + ("digest" to JsonPrimitive("altered")))
        fixture.reads.clear()
        fixture.collect()
        assertEquals(listOf(1), fixture.reads)
        fixture.saved.remove(key)
        fixture.reads.clear()
        fixture.collect()
        assertEquals(listOf(1), fixture.reads)
        fixture.denied = true
        assertThrows(IllegalStateException::class.java) { runBlocking { fixture.collect() } }
        Unit
    }

    @Test fun readDeadlineAtPageSeventeenRetainsProgressAcrossTwoResumes() = runBlocking {
        val fixture = Fixture(2271)
        for (cursor in listOf(4, 8, 12, 16)) {
            val partial = fixture.collect(4)
            assertEquals(cursor, GitHubReviewInventory.progressPage(partial, 7, base, head, 2271))
            assertNull(GitHubReviewInventory.progressPage(partial, 7, base, "c".repeat(40), 2271))
            assertNull(GitHubReviewInventory.verifiedTotal(args, partial, repository))
        }
        fixture.stopAt = 17
        assertThrows(IllegalStateException::class.java) { runBlocking { fixture.collect(4) } }
        val restored = Fixture(2271)
        restored.saved.putAll(fixture.saved)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        restored.onFetch = { page ->
            if (page == 17) {
                entered.complete(Unit)
                release.await()
            }
        }
        suspend fun resume() = GitHubReviewInventory.withCollectionLock(repository) { restored.collect(4) }
        val first = async { resume() }
        entered.await()
        val second = async { resume() }
        release.complete(Unit)
        assertEquals(20, GitHubReviewInventory.progressPage(first.await(), 7, base, head, 2271))
        assertEquals(24, GitHubReviewInventory.progressPage(second.await(), 7, base, head, 2271))
        var result = resume()
        while (result["file_inventory_complete"] == JsonPrimitive(false)) result = resume()
        assertEquals(2271, GitHubReviewInventory.verifiedTotal(args, result, repository))
        assertEquals((17..46).toList(), restored.reads)
    }

    @Test fun duplicatePagesFailAndDoNotPoisonResume() = runBlocking {
        val fixture = Fixture(51)
        fixture.duplicate = true
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", assertThrows(GitHubReadValidation::class.java) { runBlocking { fixture.collect() } }.code)
        fixture.duplicate = false
        fixture.reads.clear()
        assertEquals(51, GitHubReviewInventory.verifiedTotal(args, fixture.collect(), repository))
        assertEquals(listOf(2), fixture.reads)
    }

    @Test fun movingHeadCannotPublishPageAndOversizedInventoryCannotClaimCoverage() {
        val fixture = Fixture(51)
        fixture.movingDuringRead = true
        assertEquals("EVIDENCE_REVISION_MISMATCH", assertThrows(GitHubReadValidation::class.java) { runBlocking { fixture.collect() } }.code)
        assertEquals(0, fixture.saved.size)
        val oversized = Fixture(3001)
        assertThrows(GitHubReadValidation::class.java) { runBlocking { oversized.collect() } }
        assertEquals(emptyList<Int>(), oversized.reads)
    }
}
