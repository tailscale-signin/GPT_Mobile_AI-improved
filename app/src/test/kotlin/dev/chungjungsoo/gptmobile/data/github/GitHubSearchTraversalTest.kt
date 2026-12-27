package dev.chungjungsoo.gptmobile.data.github

import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSearchTraversalTest {
    private val head = "a".repeat(40)
    private val tree = "b".repeat(40)

    @Test fun queryChangeAndPersistedRestartRetainExactFileFailureButNotAnotherQueryCoverage() = runBlocking {
        val directory = Files.createTempDirectory("search-file-failures").toFile()
        try {
            val slow = AtomicInteger()
            var simulateSlowBlob = true
            val source = "fun needle() = 1\nfun alternate() = 2"
            fun session(store: GitHubRepositoryStateStore) = GitHubRepositorySession(
                "account",
                "connection",
                "chat",
                "task",
                store,
                { path ->
                    when {
                        "/commits/" in path -> buildJsonObject {
                            put("sha", head)
                            put("commit", buildJsonObject { put("tree", buildJsonObject { put("sha", tree) }) })
                        }
                        "/git/trees/" in path -> buildJsonObject {
                            put("truncated", false)
                            put(
                                "tree",
                                JsonArray(
                                    (1..3).map { index ->
                                        buildJsonObject {
                                            put("path", "src/File$index.kt")
                                            put("sha", "%040x".format(index))
                                            put("type", "blob")
                                            put("size", source.toByteArray().size)
                                        }
                                    }
                                )
                            )
                        }
                        "/git/blobs/" in path -> {
                            if (simulateSlowBlob && path.endsWith("/git/blobs/${"%040x".format(2)}")) {
                                slow.incrementAndGet()
                                kotlinx.coroutines.awaitCancellation()
                            }
                            buildJsonObject {
                                put("encoding", "base64")
                                put("content", Base64.getEncoder().encodeToString(source.toByteArray()))
                            }
                        }
                        else -> error("Unexpected request $path")
                    }
                },
                { _, _ -> error("Search must never mutate") },
                searchBlobTimeoutMs = 500
            )
            val first = session(GitHubRepositoryStateStore(directory)).execute("search_repository", "owner", "repo", args("literal", 2)).jsonObject
            assertEquals(JsonPrimitive(1), first["interval_end"])
            assertEquals(JsonPrimitive(1), first["no_progress_attempts"])
            assertEquals(JsonPrimitive(0), first["total_deferred_files"])
            val originalContinuation = first.getValue("continuation").jsonObject
            assertEquals(JsonPrimitive(1), originalContinuation["index_cursor"])

            // Recreate both the session and persistent store; changing the query restarts only its traversal.
            val restoredStore = GitHubRepositoryStateStore(directory)
            val restored = session(restoredStore)
            val changed = restored.execute("search_repository", "owner", "repo", JsonObject(originalContinuation + ("query" to JsonPrimitive("alternate")))).jsonObject
            assertNotEquals(first["search_id"], changed["search_id"])
            assertEquals(JsonPrimitive("SEARCH_PARAMETERS_CHANGED"), changed.getValue("recovery").jsonObject["code"])
            assertEquals(JsonPrimitive(0), changed["interval_start"])
            assertEquals(JsonPrimitive(2), changed["interval_end"])
            assertEquals(JsonPrimitive(2), changed["no_progress_attempts"])
            assertEquals(JsonPrimitive("src/File2.kt"), changed.getValue("deferred_files").jsonArray.single().jsonObject["path"])
            assertEquals(JsonPrimitive("%040x".format(2)), changed.getValue("deferred_files").jsonArray.single().jsonObject["sha"])
            assertEquals(JsonPrimitive(false), changed["complete"])
            assertEquals(2, slow.get())
            val retained = restoredStore.read("account:connection:chat:task", GitHubSearchFileFailures.STORE_KEY)
            assertEquals(listOf(2), GitHubSearchFileFailures.entries(retained).values.toList())
            assertFalse(retained.toString().contains("needle"))
            assertFalse(retained.toString().contains("alternate"))

            // Resolving the exact file can complete the original query, whose coverage never inherited the deferral.
            simulateSlowBlob = false
            val originalLast = restored.execute("search_repository", "owner", "repo", originalContinuation).jsonObject
            assertEquals(first["search_id"], originalLast["search_id"])
            assertEquals(JsonPrimitive(1), originalLast["interval_start"])
            assertEquals(JsonPrimitive(true), originalLast["complete"])
            assertEquals(JsonPrimitive(true), originalLast["matches_complete"])
            assertEquals(JsonPrimitive(0), originalLast["total_deferred_files"])
            assertTrue(GitHubSearchFileFailures.entries(restoredStore.read("account:connection:chat:task", GitHubSearchFileFailures.STORE_KEY)).isEmpty())

            // The changed query still has its own unread file, even after the original query succeeds.
            val changedLast = restored.execute("search_repository", "owner", "repo", changed.getValue("continuation").jsonObject).jsonObject
            assertEquals(changed["search_id"], changedLast["search_id"])
            assertEquals(JsonPrimitive(2), changedLast["interval_start"])
            assertEquals(JsonPrimitive(true), changedLast["traversal_complete"])
            assertEquals(JsonPrimitive(false), changedLast["complete"])
            assertEquals(JsonPrimitive(false), changedLast["matches_complete"])
            assertEquals(JsonPrimitive(1), changedLast["total_deferred_files"])
            assertEquals(JsonPrimitive(1), changedLast["total_skipped_files"])
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun repeatedBlobDeadlineDefersOneExactFileAndResumesLaterFilesWithoutClaimingCoverage() = runBlocking {
        val store = GitHubRepositoryStateStore()
        val slow = AtomicInteger()
        val fast = AtomicInteger()
        var simulateSlowBlob = false
        fun content() = buildJsonObject {
            put("encoding", "base64")
            put("content", Base64.getEncoder().encodeToString("fun needle() = 1".toByteArray()))
        }
        fun session() = GitHubRepositorySession(
            "account",
            "connection",
            "chat",
            "task",
            store,
            { path ->
                when {
                    "/commits/" in path -> buildJsonObject {
                        put("sha", head)
                        put("commit", buildJsonObject { put("tree", buildJsonObject { put("sha", tree) }) })
                    }
                    "/git/trees/" in path -> buildJsonObject {
                        put("truncated", false)
                        put(
                            "tree",
                            JsonArray(
                                (1..2).map { index ->
                                    buildJsonObject {
                                        put("path", "src/File$index.kt")
                                        put("sha", "%040x".format(index))
                                        put("type", "blob")
                                        put("size", 16)
                                    }
                                }
                            )
                        )
                    }
                    path.endsWith("/git/blobs/${"%040x".format(1)}") -> {
                        if (simulateSlowBlob) {
                            slow.incrementAndGet()
                            kotlinx.coroutines.awaitCancellation()
                        } else {
                            content()
                        }
                    }
                    "/git/blobs/" in path -> {
                        fast.incrementAndGet()
                        content()
                    }
                    else -> error("Unexpected request $path")
                }
            },
            { _, _ -> error("Search must never mutate") },
            searchBlobTimeoutMs = 500
        )
        val warm = session()
        val warmFirst = warm.execute("search_repository", "owner", "repo", args("literal", 1)).jsonObject
        val warmLast = warm.execute("search_repository", "owner", "repo", warmFirst.getValue("continuation").jsonObject).jsonObject
        assertEquals(JsonPrimitive(true), warmLast["complete"])
        simulateSlowBlob = true
        val first = kotlinx.coroutines.withContext(GitHubDispatchAccounting(forceLiveReads = true, record = {})) {
            session().execute("search_repository", "owner", "repo", args("literal", 1)).jsonObject
        }
        assertEquals(JsonPrimitive(0), first["interval_end"])
        assertEquals(JsonPrimitive(1), first["no_progress_attempts"])
        assertEquals(JsonPrimitive(0), first["total_deferred_files"])
        // A new session retains the retry boundary and the pinned query identity.
        val restored = session()
        val second = kotlinx.coroutines.withContext(GitHubDispatchAccounting(forceLiveReads = true, record = {})) {
            restored.execute("search_repository", "owner", "repo", first.getValue("continuation").jsonObject).jsonObject
        }
        assertEquals(first["search_id"], second["search_id"])
        assertEquals(JsonPrimitive(1), second["interval_end"])
        assertEquals(JsonPrimitive(2), second["no_progress_attempts"])
        val deferred = second.getValue("deferred_files").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("src/File1.kt"), deferred["path"])
        assertEquals(JsonPrimitive("%040x".format(1)), deferred["sha"])
        assertEquals(JsonPrimitive("REPEATED_READ_DEADLINE"), deferred["reason"])
        val last = restored.execute("search_repository", "owner", "repo", second.getValue("continuation").jsonObject).jsonObject
        assertEquals("An earlier fully covered page cannot erase this chain's deferred prefix", JsonPrimitive(false), last["cache_hit"])
        assertEquals(JsonPrimitive("src/File2.kt"), last.getValue("items").jsonArray.single().jsonObject["path"])
        assertEquals(JsonPrimitive(true), last["traversal_complete"])
        assertEquals(JsonPrimitive(false), last["has_more"])
        assertEquals(JsonPrimitive(false), last["complete"])
        assertEquals(JsonPrimitive(false), last["matches_complete"])
        assertEquals(JsonPrimitive(1), last["total_skipped_files"])
        assertEquals(JsonPrimitive(1), last["total_deferred_files"])
        assertEquals(2, slow.get())
        assertEquals(1, fast.get())
    }

    private class Fixture(val session: GitHubRepositorySession, val blobs: AtomicInteger, val store: GitHubRepositoryStateStore)

    private fun fixture(count: Int, source: String = "fun needle() = 1", truncated: Boolean = false, contents: (Int) -> String = { source }): Fixture {
        val blobs = AtomicInteger()
        val store = GitHubRepositoryStateStore()
        val session = GitHubRepositorySession("account", "connection", "chat", "task", store, { path ->
            when {
                "/commits/" in path -> buildJsonObject {
                    put("sha", head)
                    put("commit", buildJsonObject { put("tree", buildJsonObject { put("sha", tree) }) })
                }
                "/git/trees/" in path -> buildJsonObject {
                    put("truncated", truncated)
                    put(
                        "tree",
                        JsonArray(
                            (1..count).map { index ->
                                buildJsonObject {
                                    put("path", "src/File%03d.kt".format(index))
                                    put("sha", "%040x".format(index))
                                    put("type", "blob")
                                    put("mode", "100644")
                                    put("size", contents(index).toByteArray().size)
                                }
                            }
                        )
                    )
                }
                "/git/blobs/" in path -> {
                    blobs.incrementAndGet()
                    buildJsonObject {
                        put("encoding", "base64")
                        put("content", Base64.getEncoder().encodeToString(contents(path.substringAfterLast('/').toInt(16)).toByteArray()))
                    }
                }
                else -> error("Unexpected request $path")
            }
        }, { _, _ -> error("Search must never mutate") })
        return Fixture(session, blobs, store)
    }

    private fun args(mode: String, maxBlobs: Int = 2) = buildJsonObject {
        put("ref", head)
        put("commit_sha", head)
        put("query", if (mode == "paths") "*" else "needle")
        put("mode", mode)
        put("max_new_blobs", maxBlobs)
    }

    @Test fun narrowPathMissProvidesPinnedOutsideScopeHintsWithoutBroadeningOrDownloadingSource() = runBlocking {
        val fixture = fixture(10)
        val narrow = JsonObject(
            args("paths") + mapOf(
                "query" to JsonPrimitive("File001.kt"),
                "path_prefix" to JsonPrimitive("app/src/main/java")
            )
        )
        val first = fixture.session.execute("search_repository", "owner", "repo", narrow).jsonObject
        assertEquals(JsonPrimitive(0), first["returned"])
        assertEquals(JsonPrimitive(true), first["complete"])
        assertTrue(first.getValue("items").jsonArray.isEmpty())
        assertEquals(listOf(JsonPrimitive("src/File001.kt")), first.getValue("outside_scope_path_hints").jsonArray.toList())
        assertTrue(first.getValue("path_scope_note").jsonPrimitive.content.contains("does not establish absence"))
        val cached = fixture.session.execute("search_repository", "owner", "repo", narrow).jsonObject
        assertEquals(first["outside_scope_path_hints"], cached["outside_scope_path_hints"])
        assertEquals(JsonPrimitive(true), cached["cache_hit"])
        val filtered = fixture.session.execute("search_repository", "owner", "repo", JsonObject(narrow + ("file_extension" to JsonPrimitive("java")))).jsonObject
        assertFalse("outside_scope_path_hints" in filtered)
        assertEquals(0, fixture.blobs.get())

        val incomplete = fixture(10, truncated = true)
        repeat(2) {
            val partial = incomplete.session.execute("search_repository", "owner", "repo", narrow).jsonObject
            assertEquals(JsonPrimitive(false), partial["complete"])
            assertEquals(JsonPrimitive(false), partial["cache_hit"])
        }
        assertEquals(0, incomplete.blobs.get())
    }

    @Test fun pathPagesTraverseOnceWithoutDownloadingBlobs() = runBlocking {
        val fixture = fixture(105)
        val first = fixture.session.execute("search_repository", "owner", "repo", args("paths")).jsonObject
        assertEquals(100, first.getValue("returned").jsonPrimitive.int)
        val continuation = first.getValue("continuation").jsonObject
        val last = fixture.session.execute("search_repository", "owner", "repo", continuation).jsonObject
        assertEquals(5, last.getValue("returned").jsonPrimitive.int)
        assertEquals(JsonPrimitive(true), last["matches_complete"])
        val paths = (first.getValue("items").jsonArray + last.getValue("items").jsonArray).map { it.jsonObject["path"] }
        assertEquals(105, paths.distinct().size)
        assertEquals(0, fixture.blobs.get())
        val changed = JsonObject(continuation + ("query" to JsonPrimitive("different")))
        val restarted = fixture.session.execute("search_repository", "owner", "repo", changed).jsonObject
        assertEquals(JsonPrimitive("SEARCH_PARAMETERS_CHANGED"), restarted.getValue("recovery").jsonObject["code"])
        assertEquals(JsonPrimitive(0), restarted["interval_start"])
        assertEquals(JsonPrimitive(0), restarted["returned"])
        val retained = fixture.session.execute("search_repository", "owner", "repo", args("paths")).jsonObject
        assertEquals(first["items"], retained["items"])
        assertEquals(JsonPrimitive(true), retained["cache_hit"])
    }

    @Test fun contentPagesPreserveFetchBudgetCoverageAndCache() = runBlocking {
        val fixture = fixture(5)
        var next = args("literal")
        var total = 0
        var pages = 0
        while (true) {
            val page = fixture.session.execute("search_repository", "owner", "repo", next).jsonObject
            assertTrue(page.getValue("new_blobs").jsonPrimitive.int <= 2)
            total += page.getValue("returned").jsonPrimitive.int
            pages++
            assertTrue(pages <= 3)
            if (page["has_more"] == JsonPrimitive(false)) {
                assertEquals(JsonPrimitive(true), page["matches_complete"])
                break
            }
            next = page.getValue("continuation").jsonObject
        }
        assertEquals(5, total)
        assertEquals(5, fixture.blobs.get())
        val cached = fixture.session.execute("search_repository", "owner", "repo", args("literal")).jsonObject
        assertEquals(JsonPrimitive(true), cached["cache_hit"])
        assertEquals(JsonPrimitive(0), cached["new_blobs"])
        assertEquals(5, fixture.blobs.get())
    }

    @Test fun warmedLiteralFiltersExcludeEvictedNonmatchesWithoutDownloadingThemAgain() = runBlocking {
        val fixture = fixture(12)
        var continuation = args("literal", 12)
        do {
            val response = fixture.session.execute("search_repository", "owner", "repo", continuation).jsonObject
            continuation = response["continuation"] as? JsonObject ?: break
        } while (true)
        assertEquals(12, fixture.blobs.get())
        for (index in 1..12) fixture.store.remove("account:owner/repo", "blob:${"%040x".format(index)}")
        val absent = fixture.session.execute("search_repository", "owner", "repo", JsonObject(args("literal", 1) + ("query" to JsonPrimitive("entirelyAbsentToken12345")))).jsonObject
        assertEquals(JsonPrimitive(true), absent["matches_complete"])
        assertEquals(JsonPrimitive(12), absent["index_excluded_files"])
        assertEquals(JsonPrimitive(0), absent["source_files_scanned"])
        assertEquals(JsonPrimitive(0), absent["new_blobs"])
        assertEquals(12, fixture.blobs.get())
    }

    @Test fun partialCandidateIndexStillReadsUnindexedFilesAndVerifiesPositiveSource() = runBlocking {
        val fixture = fixture(5, contents = { if (it == 1) "fun other() = 1" else "fun needle() = 1" })
        val excluded = GitHubLiteralCandidateIndex.build("%040x".format(1), "fun other() = 1", null)
        val possible = GitHubLiteralCandidateIndex.build("%040x".format(2), "fun needle() = 1", null)
        fixture.store.write("account:owner/repo", GitHubLiteralCandidateIndex.key("%040x".format(1)), excluded)
        fixture.store.write("account:owner/repo", GitHubLiteralCandidateIndex.key("%040x".format(2)), possible)
        val page = fixture.session.execute("search_repository", "owner", "repo", args("literal", 1)).jsonObject
        assertEquals(JsonPrimitive(1), page["new_blobs"])
        assertEquals(JsonPrimitive(1), page["index_excluded_files"])
        assertEquals(JsonPrimitive(1), page["source_files_scanned"])
        assertEquals(JsonPrimitive(false), page["complete"])
        assertEquals(JsonPrimitive("src/File002.kt"), page.getValue("items").jsonArray.single().jsonObject["path"])
        assertEquals(JsonPrimitive(2), page.getValue("continuation").jsonObject["index_cursor"])
        val next = fixture.session.execute("search_repository", "owner", "repo", JsonObject(page.getValue("continuation").jsonObject + ("max_new_blobs" to JsonPrimitive(3)))).jsonObject
        assertEquals(page["search_id"], next["search_id"])
        assertEquals(JsonPrimitive(true), next["complete"])
        assertEquals(4, fixture.blobs.get())
    }

    @Test fun caseFoldedCandidatesCannotBecomeHitsWithoutExactSourceVerification() = runBlocking {
        val fixture = fixture(1)
        val sha = "%040x".format(1)
        fixture.store.write("account:owner/repo", GitHubLiteralCandidateIndex.key(sha), GitHubLiteralCandidateIndex.build(sha, "fun needle() = 1", null))
        val result = fixture.session.execute("search_repository", "owner", "repo", JsonObject(args("literal") + mapOf("query" to JsonPrimitive("NEEDLE"), "case_sensitive" to JsonPrimitive(true)))).jsonObject
        assertEquals(JsonPrimitive(1), result["source_files_scanned"])
        assertEquals(JsonPrimitive(0), result["returned"])
        assertEquals(JsonPrimitive(true), result["matches_complete"])
        assertEquals(1, fixture.blobs.get())
    }

    @Test fun truncatedMatchesAndTreesNeverClaimExhaustiveSearch() = runBlocking {
        val fixture = fixture(1, "needle\n".repeat(20))
        val page = fixture.session.execute("search_repository", "owner", "repo", args("literal")).jsonObject
        assertEquals(10, page.getValue("items").jsonArray.single().jsonObject.getValue("matches").jsonArray.size)
        assertEquals(JsonPrimitive(false), page["matches_complete"])
        assertEquals(JsonPrimitive(true), page["complete"])
        val partial = fixture(1, truncated = true).session.execute("search_repository", "owner", "repo", args("paths")).jsonObject
        assertEquals(JsonPrimitive(false), partial["complete"])
        assertEquals(JsonPrimitive(false), partial["matches_complete"])
        assertFalse(partial.containsKey("continuation"))
        assertEquals(JsonPrimitive("tree_incomplete"), partial["stop_reason"])
        assertEquals(JsonPrimitive(true), partial["known_candidates_exhausted"])
        assertEquals(JsonPrimitive(false), partial["traversal_complete"])
        assertEquals(JsonPrimitive("PINNED_PATH"), partial["match_verification"])
    }

    @Test fun freshPathSearchExpandsPinnedDirectoriesWithoutReplayingAnEarlierPartialMiss() = runBlocking {
        val directories = AtomicInteger()
        fun row(path: String, sha: String, type: String) = buildJsonObject {
            put("path", path)
            put("sha", sha)
            put("type", type)
            put("mode", if (type == "tree") "040000" else "100644")
        }
        val children = (1..4).map { row("dir$it", "%040x".format(it), "tree") }
        val session = GitHubRepositorySession("account", "connection", "chat", "task", GitHubRepositoryStateStore(), { path ->
            when {
                "/commits/" in path -> buildJsonObject {
                    put("sha", head)
                    put("commit", buildJsonObject { put("tree", buildJsonObject { put("sha", tree) }) })
                }
                "/git/trees/" in path -> buildJsonObject {
                    val requested = path.substringAfterLast('/').substringBefore('?')
                    val recursive = "?recursive=1" in path
                    if (!recursive) directories.incrementAndGet()
                    put("sha", requested)
                    put("truncated", recursive)
                    put(
                        "tree",
                        JsonArray(
                            when {
                                recursive -> listOf(children.first())
                                requested == tree -> children
                                requested == "%040x".format(4) -> listOf(row("Target.kt", "c".repeat(40), "blob"))
                                else -> listOf(row("Other.kt", "d".repeat(40), "blob"))
                            }
                        )
                    )
                }
                else -> error("Path search may not fetch a blob: $path")
            }
        }, { _, _ -> error("Search must never mutate") })
        val search = JsonObject(args("paths") + ("query" to JsonPrimitive("Target")))
        val first = session.execute("search_repository", "owner", "repo", search).jsonObject
        assertEquals(JsonPrimitive(false), first["complete"])
        assertEquals(JsonPrimitive(0), first["returned"])
        assertEquals(JsonPrimitive("tree_incomplete"), first["stop_reason"])
        assertEquals(3, directories.get())
        val second = session.execute("search_repository", "owner", "repo", search).jsonObject
        assertNotEquals(first["search_id"], second["search_id"])
        assertEquals(JsonPrimitive(true), second["complete"])
        assertEquals(JsonPrimitive("dir4/Target.kt"), second.getValue("items").jsonArray.single().jsonObject["path"])
        assertEquals(JsonPrimitive(0), second["new_blobs"])
        assertEquals(5, directories.get())
    }

    @Test fun unavailableSearchIdentityAndUnobservedBoundaryKeepTheirActualFailureBranch() = runBlocking {
        val fixture = fixture(105)
        suspend fun reject(arguments: JsonObject): GitHubReadValidation {
            try {
                fixture.session.execute("search_repository", "owner", "repo", arguments)
                error("An unissued continuation must be rejected")
            } catch (failure: GitHubReadValidation) {
                return failure
            }
        }
        val missing = reject(JsonObject(args("paths") + mapOf("search_id" to JsonPrimitive("unissued"), "index_cursor" to JsonPrimitive(1))))
        assertEquals("GITHUB_SEARCH_CURSOR_UNAVAILABLE", missing.code)
        assertEquals(JsonPrimitive("RETAINED_SEARCH_MISSING"), missing.details["search_cursor_state"])
        val first = fixture.session.execute("search_repository", "owner", "repo", args("paths")).jsonObject
        val continuation = first.getValue("continuation").jsonObject
        val boundary = reject(JsonObject(continuation + ("index_cursor" to JsonPrimitive(1))))
        assertEquals("GITHUB_SEARCH_CURSOR_UNAVAILABLE", boundary.code)
        assertEquals(JsonPrimitive("PAGE_BOUNDARY_UNOBSERVED"), boundary.details["search_cursor_state"])
        assertEquals(0, fixture.blobs.get())
    }
}
