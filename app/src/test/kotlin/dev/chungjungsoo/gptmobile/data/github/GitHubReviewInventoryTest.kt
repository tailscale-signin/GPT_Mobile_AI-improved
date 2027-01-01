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
import org.junit.Assert.assertTrue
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
        var cachedPageReads = 0
        var metadataReads = 0
        var stopAt: Int? = null
        var duplicate = false
        var moved = false
        var movingDuringRead = false
        var denied = false
        var onFetch: suspend (Int) -> Unit = {}
        suspend fun collect(maxNewPages: Int = Int.MAX_VALUE, pageSize: Int = 50) = GitHubReviewInventory.collect(
            repository, 7, base, head,
            maxNewPages = maxNewPages,
            preferredPageSize = pageSize,
            metadata = {
                metadataReads++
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
            load = { key -> saved[key]?.also { if ("files" in it) cachedPageReads++ } },
            save = { key, value -> saved[key] = value },
            checkAuthority = { check(!denied) }
        )
    }

    @Test fun historicalInventoryRecoveryRequiresTwoIndependentlyDispatchedAndLinkedReplays() = runBlocking {
        val fixture = Fixture(301)
        val complete = fixture.collect()
        val cached = fixture.collect()
        val arguments = JsonObject(args + ("action" to JsonPrimitive("context")))
        fun attempt(run: String, terminal: Boolean, result: JsonObject = complete, previous: String = "failure-$run") = buildJsonObject {
            put("schema", "github.evidence.v1")
            put("tool", "github_pr__selected")
            put("repository", repository)
            put("repository_role", "WRITE_DESTINATION")
            put("source_run_id", run)
            put("binding", "d".repeat(64))
            put("receipt_id", if (terminal) "terminal-$run" else "failure-$run")
            put("observed_at_ms", if (terminal) 2 else 1)
            put("arguments", arguments)
            put("authorization_revision_sha256", "e".repeat(64))
            put("tool_schema_sha256", "f".repeat(64))
            put("provider_route_sha256", "7".repeat(64))
            put("api_version", "2026-03-10")
            put(
                "runtime_identity",
                buildJsonObject {
                    put("app_source_sha", "9".repeat(40))
                    put("identity_source", "RUNNING_PROCESS_BUILD_CONFIG")
                }
            )
            put("success", terminal)
            put("trusted", true)
            put("verification_eligible", true)
            put("remote_mutation", false)
            put("dispatched", true)
            put("shared_result", false)
            put("evidence_origin", "LIVE")
            if (terminal) {
                put("previous_attempt_ids", JsonArray(listOf(JsonPrimitive(previous))))
                put("result", result)
            } else {
                put("error_code", "READ_DEADLINE")
            }
        }
        val one = listOf(attempt("one", false), attempt("one", true))
        val two = listOf(attempt("two", false), attempt("two", true, Fixture(301).collect()))
        fun replays(receipts: List<JsonObject>, schema: String = "f".repeat(64), appSource: String = "9".repeat(40), apiVersion: String = "2026-03-10", authority: String? = "e".repeat(64), route: String? = "7".repeat(64), memoryAuthority: String? = "6".repeat(64), now: Long = 3) =
            GitHubReviewRecoveryMemory.replayed(
                receipts.mapNotNull { GitHubReviewRecoveryMemory.observation(it, "6".repeat(64)) },
                mapOf("github_pr__selected" to schema),
                apiVersion,
                appSource,
                authority,
                route,
                memoryAuthority,
                now
            )
        assertTrue(replays(one).isEmpty())
        val corroborated = replays(one + two).values.single()
        assertEquals(JsonPrimitive(2), corroborated["independent_runs"])
        assertEquals(JsonPrimitive(head), corroborated["head_sha"])
        assertEquals(JsonPrimitive("github.inventory-recovery-proof.v3"), (corroborated["compatibility"] as JsonObject)["proof_schema"])
        assertTrue(replays(one + two + two.last()).isEmpty())
        assertTrue(replays(one + two.first() + attempt("two", true, cached)).isEmpty())
        assertTrue(replays(one + two.first() + attempt("two", true, previous = "failure-one")).isEmpty())
        assertTrue(replays(one + two.first() + JsonObject(two.last() + ("shared_result" to JsonPrimitive(true)))).isEmpty())
        assertTrue(replays(one + two.first() + JsonObject(two.last() + ("authorization_revision_sha256" to JsonPrimitive("a".repeat(64))))).isEmpty())
        // Corroboration cannot be pooled across schema, runtime, API, permission, or request-shape changes.
        for ((key, value) in listOf(
            "tool_schema_sha256" to JsonPrimitive("8".repeat(64)),
            "provider_route_sha256" to JsonPrimitive("8".repeat(64)),
            "api_version" to JsonPrimitive("2027-01-01"),
            "runtime_identity" to buildJsonObject {
                put("app_source_sha", "8".repeat(40))
                put("identity_source", "RUNNING_PROCESS_BUILD_CONFIG")
            },
            "arguments" to JsonObject(arguments + ("include_patches" to JsonPrimitive(false)))
        )) {
            assertTrue(replays(one + two.map { JsonObject(it + (key to value)) }).isEmpty())
        }
        for (key in listOf("tool_schema_sha256", "api_version", "runtime_identity", "provider_route_sha256", "observed_at_ms")) {
            assertNull(GitHubReviewRecoveryMemory.observation(JsonObject(one.first() - key), "6".repeat(64)))
        }
        assertTrue(replays(one + two, schema = "8".repeat(64)).isEmpty())
        assertTrue(replays(one + two, appSource = "8".repeat(40)).isEmpty())
        assertTrue(replays(one + two, apiVersion = "2027-01-01").isEmpty())
        assertTrue(replays(one + two, authority = "8".repeat(64)).isEmpty())
        assertTrue(replays(one + two, authority = null).isEmpty())
        assertTrue(replays(one + two, route = "8".repeat(64)).isEmpty())
        assertTrue(replays(one + two, route = null).isEmpty())
        assertTrue(replays(one + two, memoryAuthority = "8".repeat(64)).isEmpty())
        assertTrue(replays(one + two, memoryAuthority = null).isEmpty())
        val lastFresh = replays(one + two, now = GitHubReviewRecoveryMemory.MAXIMUM_AGE_MILLIS).values.single()
        assertEquals(JsonPrimitive(GitHubReviewRecoveryMemory.MAXIMUM_AGE_MILLIS + 1), lastFresh["expires_at_ms"])
        assertTrue(replays(one + two, now = GitHubReviewRecoveryMemory.MAXIMUM_AGE_MILLIS + 1).isEmpty())
        assertTrue(replays(one + two, now = GitHubReviewRecoveryMemory.MAXIMUM_AGE_MILLIS + 2).isEmpty())
        assertTrue(replays(one + two, now = 1).isEmpty())
        assertTrue(replays(one + two, appSource = "unknown").isEmpty())
        val advanced = two.dropLast(1) + JsonObject(two.last() + ("arguments" to JsonObject(arguments + ("inventory_after_page" to JsonPrimitive(1)))))
        assertEquals(1, replays(one + advanced).size)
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

    @Test fun fourPageBatchesDoNotReadPreviouslyCommittedPrefixRows() = runBlocking {
        val fixture = Fixture(2307)
        var result = fixture.collect(4)
        while (result["file_inventory_complete"] == JsonPrimitive(false)) result = fixture.collect(4)
        assertEquals((1..47).toList(), fixture.reads)
        assertEquals(0, fixture.cachedPageReads)
        val reference = Fixture(2307).collect()
        assertEquals(reference["files"], result["files"])
        assertEquals((reference["review_inventory"] as JsonObject)["inventory_sha256"], (result["review_inventory"] as JsonObject)["inventory_sha256"])
    }

    @Test fun completedCheckpointCanBeRedeliveredWithoutRefetchAndDamagedStateRecovers() = runBlocking {
        val fixture = Fixture(455)
        while (fixture.collect(4)["file_inventory_complete"] != JsonPrimitive(true)) Unit
        val downloaded = fixture.reads.size
        val complete = fixture.collect(4)
        assertEquals(downloaded, fixture.reads.size)
        assertEquals(JsonPrimitive(0), (complete.getValue("review_inventory") as JsonObject)["pages_fetched_this_attempt"])
        val entry = fixture.saved.entries.single { "body" in it.value }
        fixture.saved[entry.key] = JsonObject(entry.value + ("digest" to JsonPrimitive("broken")))
        val rebuilt = fixture.collect(4)
        assertEquals(complete.getValue("files"), rebuilt.getValue("files"))
        assertEquals((complete.getValue("review_inventory") as JsonObject)["inventory_sha256"], (rebuilt.getValue("review_inventory") as JsonObject)["inventory_sha256"])
    }

    @Test fun hundredFilePagesFinishTheDiagnosticInventoryWithFewerRemoteRequests() = runBlocking {
        val fixture = Fixture(2479)
        var result = fixture.collect(4, 100)
        assertEquals(JsonPrimitive(400), result["verified_paths"])
        assertEquals(4, GitHubReviewInventory.progressPage(result, 7, base, head, 2479))
        while (result["file_inventory_complete"] == JsonPrimitive(false)) result = fixture.collect(4, 100)
        assertEquals((1..25).toList(), fixture.reads)
        assertEquals(2479, GitHubReviewInventory.verifiedTotal(args, result, repository))
        assertEquals(JsonPrimitive(100), (result["review_inventory"] as JsonObject)["page_size"])
        val legacy = Fixture(2479)
        while (legacy.collect(4)["file_inventory_complete"] == JsonPrimitive(false)) Unit
        assertTrue(fixture.reads.size + fixture.metadataReads < legacy.reads.size + legacy.metadataReads)
    }

    @Test fun upgradedCollectorResumesLegacyPageSixteenWithoutRereadingItsPrefix() = runBlocking {
        val fixture = Fixture(2479)
        repeat(4) { fixture.collect(4) }
        assertEquals((1..16).toList(), fixture.reads)
        fixture.reads.clear()
        val resumed = fixture.collect(4, 100)
        assertEquals((17..20).toList(), fixture.reads)
        assertEquals(JsonPrimitive(50), resumed["inventory_page_size"])
        assertEquals(20, GitHubReviewInventory.progressPage(resumed, 7, base, head, 2479))
        assertNull(GitHubReviewInventory.progressPage(JsonObject(resumed + ("inventory_page_size" to JsonPrimitive(100))), 7, base, head, 2479))
        assertNull(GitHubReviewInventory.progressPage(JsonObject(resumed + ("inventory_page_size" to JsonPrimitive("50"))), 7, base, head, 2479))
    }

    @Test fun duplicateAcrossRestoredCheckpointCannotQualify() = runBlocking {
        val fixture = Fixture(251)
        fixture.collect(4)
        fixture.duplicate = true
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", assertThrows(GitHubReadValidation::class.java) { runBlocking { fixture.collect(4) } }.code)
        fixture.duplicate = false
        assertEquals(251, GitHubReviewInventory.verifiedTotal(args, fixture.collect(4), repository))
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
        val movement = assertThrows(GitHubReadValidation::class.java) { runBlocking { fixture.collect() } }
        assertEquals("EVIDENCE_REVISION_MISMATCH", movement.code)
        assertEquals(JsonPrimitive(false), movement.details["retry_same_inventory"])
        assertEquals(JsonPrimitive("c".repeat(40)), movement.details["observed_head_sha"])
        assertEquals(JsonPrimitive(base), movement.details["observed_base_sha"])
        assertEquals(JsonPrimitive("REFRESH_PR_METADATA"), movement.details["next_action"])
        assertEquals(0, fixture.saved.size)
        val oversized = Fixture(4143)
        val failure = assertThrows(GitHubReadValidation::class.java) { runBlocking { oversized.collect() } }
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", failure.code)
        assertEquals(JsonPrimitive("PR_FILE_COUNT_OUTSIDE_REST_COVERAGE"), failure.details["reason"])
        assertEquals(JsonPrimitive(4143), failure.details["observed_files_total"])
        assertEquals(JsonPrimitive(GitHubPullFileInventory.REST_LIMIT), failure.details["rest_file_limit"])
        assertEquals(JsonPrimitive(base), failure.details["base_sha"])
        assertEquals(JsonPrimitive(head), failure.details["head_sha"])
        assertEquals(JsonPrimitive(false), failure.details["file_inventory_complete"])
        assertEquals(JsonPrimitive(false), failure.details["retry_same_inventory"])
        assertEquals(JsonPrimitive("PINNED_COMPARISON_OR_TARGETED_SOURCE"), failure.details["next_action"])
        assertEquals(emptyList<Int>(), oversized.reads)
        assertTrue(oversized.saved.isEmpty())
    }
}
