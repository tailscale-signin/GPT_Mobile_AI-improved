package dev.chungjungsoo.gptmobile.data.github

import java.nio.file.Files
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubPersistentEvidenceTest {
    @Test fun oversizedCommitAndMapFallBackToBoundedPinnedMetadataAndWorkflowReads() = runTest {
        val requests = mutableListOf<String>()
        fun directory(path: String, id: Int) = JsonObject(item(path, sha(id), 0) + mapOf("type" to JsonPrimitive("tree"), "mode" to JsonPrimitive("040000")))
        fun pinned(id: Int, vararg entries: JsonObject) = JsonObject(tree(entries.toList()) + ("sha" to JsonPrimitive(sha(id))))
        val client = session(GitHubRepositoryStateStore(), request = { path ->
            requests += path
            when (path.removePrefix("/repos/o/r/")) {
                "commits/work", "git/trees/${sha(2)}?recursive=1" -> throw GitHubResponseTooLarge()
                "commits?sha=work&per_page=1" -> JsonArray(listOf(commit(sha(1), sha(2))))
                "git/trees/${sha(2)}" -> pinned(2, item("README.md", sha(3), 20), directory(".github", 4), directory("other", 7))
                "git/trees/${sha(4)}" -> pinned(4, directory("workflows", 5))
                // The fresh path search visits three directories. Leave a fourth queued.
                "git/trees/${sha(7)}" -> pinned(7, directory("nested", 8))
                "git/trees/${sha(5)}" -> pinned(5, item("build.yml", sha(6), 60))
                "git/blobs/${sha(6)}" -> blob(sha(6), "name: Build\non: push\njobs: {}\n")
                else -> error("Unrelated read $path")
            }
        })
        val resolved = client.execute("resolve_context", "o", "r", args()).jsonObject
        assertEquals(JsonPrimitive(sha(1)), resolved["commit_sha"])
        val index = client.execute("index_status", "o", "r", args()).jsonObject
        assertEquals(JsonPrimitive(false), index["complete"])
        assertEquals(JsonPrimitive("README.md"), index.getValue("sample_source").jsonObject["path"])
        val search = client.execute("search_repository", "o", "r", args("query" to JsonPrimitive("README"), "mode" to JsonPrimitive("paths"))).jsonObject
        assertTrue(search.toString().contains("README.md"))
        assertEquals(JsonPrimitive(false), search["complete"])
        assertEquals(1, requests.count { it.endsWith("/git/trees/${sha(7)}") })
        assertFalse(requests.any { it.endsWith("/git/trees/${sha(8)}") })
        val workflows = client.execute("workflow_catalog", "o", "r", args()).jsonObject
        assertEquals(JsonPrimitive("PINNED_WORKFLOW_DIRECTORY"), workflows["coverage_basis"])
        assertEquals(JsonPrimitive(1), workflows["captured_definition_count"])
        assertEquals(JsonPrimitive(".github/workflows/build.yml"), workflows.getValue("workflows").jsonArray.single().jsonObject["path"])
        assertEquals(1, requests.count { it.endsWith("?recursive=1") })
        assertEquals(JsonPrimitive(false), client.execute("index_status", "o", "r", args()).jsonObject["tree_complete"])
    }

    @Test fun largeCommitMetadataCannotSwitchAnImmutableRevision() = runTest {
        val client = session(GitHubRepositoryStateStore(), request = { path ->
            if ('?' !in path) throw GitHubResponseTooLarge()
            JsonArray(listOf(commit(sha(9), sha(5))))
        })
        val failure = runCatching { client.resolve("o", "r", args("commit_sha" to JsonPrimitive(sha(1)))) }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
    }

    private val fetchCounterLock = Any()

    @Test fun workflowDefinitionSelectionHonorsFilenameAndNumericWorkflowId() = runTest {
        for (selector in listOf("build.yml", ".github/workflows/build.yml", "10")) {
            val client = session(GitHubRepositoryStateStore(), request = { path ->
                when {
                    "/commits/" in path -> commit(head, headTree)
                    "/git/trees/" in path -> tree(listOf(item(".github/workflows/build.yml", sha(1), 40), item(".github/workflows/release.yml", sha(2), 40)))
                    "/actions/workflows/10" in path -> buildJsonObject { put("path", ".github/workflows/build.yml") }
                    path.endsWith("/git/blobs/${sha(1)}") -> blob(sha(1), "name: Build\non: [push]\njobs: {}")
                    else -> error("Unselected workflow must not be read: $path")
                }
            })
            val result = client.execute("workflow_catalog", "owner", "repo", args("workflow_id" to JsonPrimitive(selector))).jsonObject
            assertEquals(JsonPrimitive(".github/workflows/build.yml"), result.getValue("workflows").jsonArray.single().jsonObject["path"])
            assertEquals(JsonPrimitive(1), result["total_count"])
            assertEquals(JsonPrimitive("workflow_files_at_commit"), result["inventory_scope"])
        }
    }

    @Test fun previousTurnSourceReopensWithoutRebindingTheCurrentRevision() = runTest {
        val store = GitHubRepositoryStateStore()
        var latest = head
        val fetch: suspend (String) -> JsonElement = { path ->
            when {
                "/commits/" in path -> commit(latest, if (latest == head) headTree else sha(90))
                "/git/trees/" in path -> tree(listOf(item("A.kt", sha(1), 20)))
                else -> blob(sha(1), "retained source")
            }
        }
        val first = session(store, task = "first-turn", request = fetch)
        val original = first.execute("read_ranges", "owner", "repo", args("path" to JsonPrimitive("A.kt"))).jsonObject
        val id = original.getValue("evidence_id")
        latest = sha(91)
        val next = session(store, task = "next-turn", request = fetch)
        next.execute("resolve_context", "owner", "repo", args())
        val inventory = next.execute("recovery_context", "owner", "repo", args()).jsonObject
        assertEquals(id, inventory.getValue("evidence").jsonArray.single().jsonObject["evidence_id"])
        val reopened = next.execute("read_ranges", "owner", "repo", args("evidence_id" to id)).jsonObject
        assertEquals(head, reopened.getValue("commit_sha").jsonPrimitive.content)
        assertEquals("retained source", reopened.getValue("items").jsonArray.single().jsonObject.getValue("content").jsonPrimitive.content)
        assertEquals(latest, next.snapshot()!!.commitSha)
        assertEquals("work", session(store, task = "following", request = fetch).context()!!.ref)
        val descriptor = store.read("account:connection:conversation", "source-evidence:${id.jsonPrimitive.content}")!!
        assertFalse(descriptor.toString().contains("retained source"))
        assertTrue(runCatching { next.execute("read_ranges", "owner", "repo", args("evidence_id" to id, "commit_sha" to JsonPrimitive(latest))) }.isFailure)
    }

    @Test fun crossTurnSourceHandlesRemainIsolatedByAccountConnectionConversationAndRepository() = runTest {
        val store = GitHubRepositoryStateStore()
        val fetch: suspend (String) -> JsonElement = { path ->
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(listOf(item("A.kt", sha(1), 20)))
                else -> blob(sha(1), "private source")
            }
        }
        val source = session(store, request = fetch).execute("read_ranges", "owner", "repo", args("path" to JsonPrimitive("A.kt"))).jsonObject
        val request = args("evidence_id" to source.getValue("evidence_id"))
        for (identity in listOf(Triple("other-account", "connection", "conversation"), Triple("account", "other-connection", "conversation"), Triple("account", "connection", "other-conversation"))) {
            val isolated = GitHubRepositorySession(identity.first, identity.second, identity.third, "next", store, { error("A foreign handle must not make a remote request") }, { _, _ -> error("No writes") })
            val failure = runCatching { isolated.execute("read_ranges", "owner", "repo", request) }.exceptionOrNull()
            assertTrue(failure?.message.orEmpty().contains("EVIDENCE_UNAVAILABLE"))
        }
        assertTrue(runCatching { session(store, task = "next", request = fetch).execute("read_ranges", "owner", "different-repo", request) }.exceptionOrNull()?.message.orEmpty().contains("another repository"))
    }

    @Test fun newTurnCanBootstrapAndReopenSourceWithoutASeparateContextCall() = runTest {
        val store = GitHubRepositoryStateStore()
        val fetch: suspend (String) -> JsonElement = { path ->
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(listOf(item("A.kt", sha(1), 20)))
                else -> blob(sha(1), "source")
            }
        }
        val first = session(store, request = fetch).execute("read_ranges", "owner", "repo", args("path" to JsonPrimitive("A.kt"))).jsonObject
        val inventory = session(store, task = "inventory", request = fetch).execute("recovery_context", "owner", "repo", args()).jsonObject
        assertEquals(first.getValue("evidence_id"), inventory.getValue("evidence").jsonArray.single().jsonObject.getValue("evidence_id"))
        val next = session(store, task = "next", request = fetch)
        val reopened = next.execute("read_ranges", "owner", "repo", args("evidence_id" to first.getValue("evidence_id"))).jsonObject
        assertEquals("source", reopened.getValue("items").jsonArray.single().jsonObject.getValue("content").jsonPrimitive.content)
        assertEquals(head, next.snapshot()!!.commitSha)
    }

    @Test fun sourceAliasesSurviveAStoreRestartAndANewTurn() = runTest {
        val directory = Files.createTempDirectory("github-cross-turn-evidence").toFile()
        val fetch: suspend (String) -> JsonElement = { path ->
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(listOf(item("A.kt", sha(1), 20)))
                else -> blob(sha(1), "durable source")
            }
        }
        try {
            val first = session(GitHubRepositoryStateStore(directory), request = fetch).execute("read_ranges", "owner", "repo", args("path" to JsonPrimitive("A.kt"))).jsonObject
            val next = session(GitHubRepositoryStateStore(directory), task = "next-turn", request = { path ->
                assertTrue("Retained tree and source should be reused: $path", "/commits/" in path)
                commit(head, headTree)
            })
            val reopened = next.execute("read_ranges", "owner", "repo", args("evidence_id" to first.getValue("evidence_id"))).jsonObject
            assertEquals("durable source", reopened.getValue("items").jsonArray.single().jsonObject.getValue("content").jsonPrimitive.content)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun multiFileReadsJoinDistinctBlobsWithBoundedConcurrencyAndStableOrder() = runTest {
        val both = CompletableDeferred<Unit>()
        var active = 0
        var maximum = 0
        var reads = 0
        val client = session(GitHubRepositoryStateStore(), request = { path ->
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(listOf(item("A.kt", sha(1), 30), item("B.kt", sha(2), 30)))
                else -> {
                    reads++
                    active++
                    maximum = maxOf(maximum, active)
                    if (active == 2) both.complete(Unit)
                    both.await()
                    active--
                    blob(path.substringAfterLast('/'), "fun value() = 1\nsecond line")
                }
            }
        })
        val ranges = JsonArray(
            listOf("A.kt", "B.kt", "A.kt").map { path ->
                buildJsonObject {
                    put("path", path)
                    put("start_line", 1)
                    put("end_line", 2)
                }
            }
        )
        val result = client.execute("read_ranges", "owner", "repo", args("ranges" to ranges)).jsonObject
        assertEquals(2, reads)
        assertEquals(2, maximum)
        assertEquals(listOf("A.kt", "B.kt", "A.kt"), result["items"]!!.jsonArray.map { it.jsonObject["path"]!!.jsonPrimitive.content })
        assertEquals(head, result["context_graph"]!!.jsonObject["commit_sha"]!!.jsonPrimitive.content)
    }

    @Test fun recoveryInventoriesRetainedPathsAndBlobIdentitiesWithoutRemoteReads() = runTest {
        var requests = 0
        val client = session(GitHubRepositoryStateStore(), request = { path ->
            requests++
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(listOf(item("A.kt", sha(1), 20)))
                else -> blob(sha(1), "one\ntwo\nthree\nfour\nfive\nsix")
            }
        })
        val read = client.execute(
            "read_ranges",
            "owner",
            "repo",
            args(
                "ranges" to JsonArray(
                    listOf(
                        buildJsonObject {
                            put("path", "A.kt")
                            put("start_line", 1)
                            put("end_line", 5)
                        }
                    )
                )
            )
        )
        val before = requests
        val recovery = client.execute("recovery_context", "owner", "repo", args()).jsonObject
        assertEquals(before, requests)
        val evidence = recovery["evidence"]!!.jsonArray.single().jsonObject
        assertEquals(read.jsonObject["evidence_id"], evidence["evidence_id"])
        assertEquals("A.kt", evidence["files"]!!.jsonArray.single().jsonObject["path"]!!.jsonPrimitive.content)
        assertEquals(sha(1), evidence["files"]!!.jsonArray.single().jsonObject["sha"]!!.jsonPrimitive.content)
        assertFalse(recovery.toString().contains("one\ntwo"))
    }

    @Test fun enrichedSearchPinsFiltersAndStableMatchIdentityAcrossPages() = runTest {
        val entries = (1..6).map { item("src/File$it.kt", sha(it), 60) } + item("src/Ignored.java", sha(20), 60)
        val client = session(GitHubRepositoryStateStore(), request = { path ->
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(entries)
                else -> blob(path.substringAfterLast('/'), "// docs\nfun target() = 1\nval TARGET = 2")
            }
        })
        val request = args("query" to JsonPrimitive("target"), "path_suffix" to JsonPrimitive(".kt"), "case_sensitive" to JsonPrimitive(true), "min_lines" to JsonPrimitive(3), "max_lines" to JsonPrimitive(3), "batch_size" to JsonPrimitive(2))
        var page = client.execute("search_repository", "owner", "repo", request).jsonObject
        val ids = mutableSetOf<String>()
        repeat(3) { index ->
            page.getValue("items").jsonArray.forEach { file ->
                val matches = file.jsonObject.getValue("matches").jsonArray
                assertEquals(1, matches.size)
                val match = matches.single().jsonObject
                assertTrue(ids.add(match.getValue("result_id").jsonPrimitive.content))
                assertEquals(2, match.getValue("line").jsonPrimitive.intOrNull)
                assertTrue(match.getValue("context").toString().contains("target"))
            }
            if (index < 2) {
                val continuation = page.getValue("continuation").jsonObject
                assertEquals(".kt", continuation.getValue("path_suffix").jsonPrimitive.content)
                val restarted = client.execute("search_repository", "owner", "repo", JsonObject(continuation + ("case_sensitive" to JsonPrimitive(false)))).jsonObject
                assertEquals(JsonPrimitive("SEARCH_PARAMETERS_CHANGED"), restarted.getValue("recovery").jsonObject["code"])
                assertEquals(JsonPrimitive(0), restarted["interval_start"])
                page = client.execute("search_repository", "owner", "repo", continuation).jsonObject
            }
        }
        assertEquals(6, ids.size)
        assertTrue(page.getValue("complete").jsonPrimitive.booleanOrNull == true)
        val cached = client.execute("search_repository", "owner", "repo", request).jsonObject
        assertTrue(cached.getValue("cache_hit").jsonPrimitive.booleanOrNull == true)
        assertTrue(cached.getValue("items").jsonArray.first().jsonObject.getValue("matches").jsonArray.single().jsonObject.getValue("result_id").jsonPrimitive.content in ids)
    }

    @Test fun expandedFuzzySearchRespectsThePageBudgetAndReportsActualSimilarity() = runTest {
        val entries = (1..8).map { item("src/File$it.kt", sha(it), 60_000) }
        val source = (1..220).joinToString("\n") { if (it == 110) "fun renderResponse() = 1" else "// " + "x".repeat(180) }
        val client = session(GitHubRepositoryStateStore(), request = { path ->
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(entries)
                else -> blob(path.substringAfterLast('/'), source)
            }
        })
        val result = client.execute(
            "search_repository",
            "owner",
            "repo",
            args("query" to JsonPrimitive("renderReponse"), "mode" to JsonPrimitive("definitions"), "fuzzy_match" to JsonPrimitive(true), "fuzzy_threshold" to JsonPrimitive(0.7), "context_lines" to JsonPrimitive(100), "batch_size" to JsonPrimitive(100), "max_new_blobs" to JsonPrimitive(100))
        ).jsonObject
        assertEquals(8, result.getValue("items").jsonArray.size)
        assertTrue(result.getValue("context_truncated").jsonPrimitive.booleanOrNull == true)
        assertTrue(result.getValue("context_excerpt_bytes_used").jsonPrimitive.intOrNull!! <= 48 * 1024)
        result.getValue("items").jsonArray.forEach { item ->
            val match = item.jsonObject.getValue("matches").jsonArray.single().jsonObject
            assertTrue(match.getValue("confidence").jsonPrimitive.content.toDouble() in 0.7..<1.0)
            assertEquals("100", result.getValue("filters").jsonObject.getValue("context_lines").jsonPrimitive.content)
        }
    }

    @Test fun workflowDefinitionsPageAndReuseImmutableMetadataWithoutDispatch() = runTest {
        var blobReads = 0
        val entries = (1..5).map { item(".github/workflows/build$it.yml", sha(it), 80) }
        val client = session(GitHubRepositoryStateStore(), request = { path ->
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(entries)
                else -> {
                    synchronized(fetchCounterLock) { blobReads++ }
                    blob(path.substringAfterLast('/'), "name: Build\non: [push, workflow_dispatch]\njobs:\n  test:\n    runs-on: ubuntu-latest")
                }
            }
        })
        val first = client.execute("workflow_catalog", "owner", "repo", args()).jsonObject
        assertEquals(4, first.getValue("workflows").jsonArray.size)
        val last = client.execute("workflow_catalog", "owner", "repo", first.getValue("continuation").jsonObject).jsonObject
        assertEquals(head, last.getValue("commit_sha").jsonPrimitive.content)
        assertFalse(last.getValue("has_more").jsonPrimitive.booleanOrNull == true)
        assertEquals(1, last.getValue("workflows").jsonArray.size)
        val cached = client.execute("workflow_catalog", "owner", "repo", args()).jsonObject
        assertTrue(cached.getValue("workflows").jsonArray.all { it.jsonObject.getValue("cache_hit").jsonPrimitive.booleanOrNull == true })
        assertEquals(5, blobReads)
    }

    @Test fun workflowDefinitionOmissionKeepsIndependentRowsAndCanBeRecovered() = runTest {
        var blobReads = 0
        var missing = true
        val entries = (1..3).map { item(".github/workflows/build$it.yml", sha(it), 80) }
        val client = session(GitHubRepositoryStateStore(), request = { path ->
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(entries)
                else -> {
                    blobReads++
                    if (path.substringAfterLast('/') == sha(2) && missing) throw java.io.IOException("connection interrupted")
                    blob(path.substringAfterLast('/'), "name: Build\non: [push]\njobs:\n  test:\n    runs-on: ubuntu-latest")
                }
            }
        })
        val partial = client.execute("workflow_catalog", "owner", "repo", args()).jsonObject
        assertEquals(JsonPrimitive(2), partial["captured_definition_count"])
        assertEquals(JsonPrimitive(1), partial["unavailable_definition_count"])
        assertEquals(JsonPrimitive(false), partial["page_complete"])
        val omitted = partial.getValue("workflows").jsonArray[1].jsonObject
        assertEquals(JsonPrimitive("GITHUB_TRANSIENT_NETWORK"), omitted.getValue("definition").jsonObject["error_code"])
        missing = false
        val recovered = client.execute("workflow_catalog", "owner", "repo", omitted.getValue("recovery").jsonObject).jsonObject
        assertEquals(JsonPrimitive(true), recovered["page_complete"])
        assertEquals(1, recovered.getValue("workflows").jsonArray.size)
        assertEquals(4, blobReads)
    }

    @Test fun malformedAndOversizedWorkflowBlobsKeepValidNeighborsAndAreNotCachedAsSuccess() = runTest {
        for (kind in listOf("oversized", "binary", "base64")) {
            var invalidReads = 0
            val store = GitHubRepositoryStateStore()
            val client = session(store, request = { path ->
                when {
                    "/commits/" in path -> commit(head, headTree)
                    "/git/trees/" in path -> tree((1..3).map { item(".github/workflows/build$it.yml", sha(it), if (it == 2 && kind == "oversized") 2 * 1024 * 1024 + 1 else 80) })
                    path.endsWith("/git/blobs/${sha(2)}") -> {
                        invalidReads++
                        if (kind == "binary") {
                            blob(sha(2), "binary\u0000content")
                        } else {
                            buildJsonObject {
                                put("sha", sha(2))
                                put("encoding", "base64")
                                put("content", "a")
                            }
                        }
                    }
                    else -> blob(path.substringAfterLast('/'), "name: Build\non: [push]\njobs: {}")
                }
            })
            repeat(2) {
                val page = client.execute("workflow_catalog", "owner", "repo", args()).jsonObject
                assertEquals(JsonPrimitive(2), page["captured_definition_count"])
                assertEquals(JsonPrimitive(1), page["unavailable_definition_count"])
                assertEquals(JsonPrimitive(false), page["page_complete"])
                val rows = page.getValue("workflows").jsonArray
                assertEquals(JsonPrimitive(true), rows.first().jsonObject.getValue("definition").jsonObject["metadata_available"])
                assertEquals(JsonPrimitive(true), rows.last().jsonObject.getValue("definition").jsonObject["metadata_available"])
                val invalid = rows[1].jsonObject
                assertEquals(JsonPrimitive(false), invalid["cache_hit"])
                assertEquals(JsonPrimitive(if (kind == "oversized") "GITHUB_BLOB_CONTENT_LIMIT" else "GITHUB_BLOB_CONTENT_INVALID"), invalid.getValue("definition").jsonObject["error_code"])
            }
            assertEquals(if (kind == "oversized") 0 else 2, invalidReads)
        }
    }

    @Test fun filteredSearchCachesPagesAndRestartsChangedContinuationIdentity() = runTest {
        var fetched = 0
        val entries = (0 until 7).map { item("src/File$it.kt", sha(it + 1), 30) } + item("src/Other.py", sha(99), 30)
        val client = session(GitHubRepositoryStateStore(), request = { path ->
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(entries + entries.first())
                else -> {
                    synchronized(fetchCounterLock) { fetched++ }
                    blob(path.substringAfterLast('/'), "fun target() = 1")
                }
            }
        })
        val request = args("query" to JsonPrimitive("target"), "file_extension" to JsonPrimitive(".kt"), "path_prefix" to JsonPrimitive("src/"), "batch_size" to JsonPrimitive(3))
        val first = client.execute("search_repository", "owner", "repo", request).jsonObject
        assertEquals(7, first.getValue("total_candidate_files").jsonPrimitive.intOrNull)
        assertEquals(3, fetched)
        val cached = client.execute("search_repository", "owner", "repo", request).jsonObject
        assertTrue(cached.getValue("cache_hit").jsonPrimitive.booleanOrNull == true)
        assertEquals(3, fetched)
        val continuation = first.getValue("continuation").jsonObject
        val changed = JsonObject(continuation + ("query" to JsonPrimitive("different")))
        val restarted = client.execute("search_repository", "owner", "repo", changed).jsonObject
        assertEquals(JsonPrimitive("SEARCH_PARAMETERS_CHANGED"), restarted.getValue("recovery").jsonObject["code"])
        assertEquals(JsonPrimitive(0), restarted["interval_start"])
        var page = first
        val found = mutableSetOf<String>()
        while (true) {
            page.getValue("items").jsonArray.forEach { found += it.jsonObject.getValue("path").jsonPrimitive.content }
            if (page.getValue("has_more").jsonPrimitive.booleanOrNull != true) break
            page = client.execute("search_repository", "owner", "repo", page.getValue("continuation").jsonObject).jsonObject
        }
        assertEquals(7, found.size)
        assertEquals(7, fetched)
        assertTrue(page.getValue("complete").jsonPrimitive.booleanOrNull == true)
        assertTrue(page.getValue("matches_complete").jsonPrimitive.booleanOrNull == true)
    }

    @Test fun matchPreviewLimitNeverClaimsAllOccurrencesWereReturned() = runTest {
        val client = session(GitHubRepositoryStateStore(), request = { path ->
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(listOf(item("src/A.kt", sha(1), 100)))
                else -> blob(sha(1), List(20) { "target" }.joinToString("\n"))
            }
        })
        val page = client.execute("search_repository", "owner", "repo", args("query" to JsonPrimitive("target"))).jsonObject
        assertTrue(page.getValue("complete").jsonPrimitive.booleanOrNull == true)
        assertFalse(page.getValue("matches_complete").jsonPrimitive.booleanOrNull == true)
        assertEquals(10, page.getValue("items").jsonArray.single().jsonObject.getValue("matches").jsonArray.size)
    }

    @Test fun pathSearchFindsFilesBeyondTheContentScanWindowWithoutFetchingBlobs() = runTest {
        val entries = (0 until 2100).map { item("src/File${it.toString().padStart(4, '0')}.kt", sha(it + 1), 30) } +
            item("z/scripts/target.py", sha(3000), 30)
        val client = session(GitHubRepositoryStateStore(), request = { path ->
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(entries)
                else -> error("Path search must use tree metadata without fetching blobs")
            }
        })
        var request = args("query" to JsonPrimitive(".py"), "mode" to JsonPrimitive("paths"), "batch_size" to JsonPrimitive(1000))
        val found = mutableListOf<String>()
        var cursor = 0
        var pages = 0
        while (true) {
            val result = client.execute("search_repository", "owner", "repo", request).jsonObject
            assertEquals(cursor, result.getValue("interval_start").jsonPrimitive.intOrNull)
            val next = result.getValue("interval_end").jsonPrimitive.intOrNull!!
            assertTrue(next > cursor && next - cursor <= 1000)
            assertEquals(0, result.getValue("new_blobs").jsonPrimitive.intOrNull)
            found += result.getValue("items").jsonArray.map { it.jsonObject.getValue("path").jsonPrimitive.content }
            cursor = next
            pages++
            if (result.getValue("has_more").jsonPrimitive.booleanOrNull != true) {
                assertTrue(result.getValue("complete").jsonPrimitive.booleanOrNull == true)
                assertTrue(result.getValue("matches_complete").jsonPrimitive.booleanOrNull == true)
                break
            }
            assertFalse(result.getValue("complete").jsonPrimitive.booleanOrNull == true)
            request = result.getValue("continuation").jsonObject
        }
        assertEquals(entries.size, cursor)
        assertEquals(3, pages)
        assertEquals(listOf("z/scripts/target.py"), found)
    }

    @Test fun wildcardPathListingUsesExactContinuationWithoutDuplicatingEntries() = runTest {
        val entries = (0 until 125).map { item("src/File${it.toString().padStart(2, '0')}.kt", sha(it + 1), 30) }
        val client = session(GitHubRepositoryStateStore(), request = { path ->
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(entries)
                else -> error("No blob fetch expected")
            }
        })
        val first = client.execute("search_repository", "owner", "repo", args("query" to JsonPrimitive("*"), "mode" to JsonPrimitive("paths"))).jsonObject
        assertEquals(100, first.getValue("items").jsonArray.size)
        val second = client.execute("search_repository", "owner", "repo", first.getValue("continuation").jsonObject).jsonObject
        val paths = (first.getValue("items").jsonArray + second.getValue("items").jsonArray).map { it.jsonObject.getValue("path").jsonPrimitive.content }
        assertEquals(125, paths.distinct().size)
        assertFalse(second.getValue("has_more").jsonPrimitive.booleanOrNull == true)
    }

    @Test fun slowSearchReturnsResumableCursorAndNeverSkipsTimedOutFile() = runTest {
        var slow = true
        var fetched = 0
        val store = GitHubRepositoryStateStore()
        val client = session(store, request = { path ->
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(listOf(item("src/Target.kt", sha(1), 30)))
                else -> {
                    synchronized(fetchCounterLock) { fetched++ }
                    if (slow) kotlinx.coroutines.delay(20_000)
                    blob(sha(1), "fun findMe() = 1")
                }
            }
        })
        val first = client.execute("search_repository", "owner", "repo", args("query" to JsonPrimitive("findMe"))).jsonObject
        assertEquals(0, first.getValue("scanned_files").jsonPrimitive.intOrNull)
        assertTrue(first.getValue("read_deadline_reached").jsonPrimitive.booleanOrNull == true)
        assertEquals(0, first.getValue("continuation").jsonObject.getValue("index_cursor").jsonPrimitive.intOrNull)
        assertFalse(first.getValue("complete").jsonPrimitive.booleanOrNull == true)
        slow = false
        val resumed = client.execute("search_repository", "owner", "repo", first.getValue("continuation").jsonObject).jsonObject
        assertEquals("src/Target.kt", resumed.getValue("items").jsonArray.single().jsonObject.getValue("path").jsonPrimitive.content)
        assertEquals(2, fetched)
    }

    @Test fun missingWorkflowPathSuggestsActualPinnedFilesWithoutReadingInventedPath() = runTest {
        val client = session(GitHubRepositoryStateStore(), request = { path ->
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(listOf(item(".github/workflows/build.yml", sha(1), 30)))
                else -> error("No nonexistent blob may be fetched")
            }
        })
        val failure = runCatching { client.execute("read_ranges", "owner", "repo", args("path" to JsonPrimitive(".github/workflows/main.yml"))) }.exceptionOrNull()
        assertTrue(failure is GitHubReadValidation)
        val validation = failure as GitHubReadValidation
        assertEquals("GITHUB_PATH_NOT_FOUND", validation.code)
        assertEquals(JsonPrimitive(false), validation.details["read_dispatched"])
        val candidate = validation.details.getValue("candidates").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(".github/workflows/build.yml"), candidate["path"])
        assertEquals(JsonPrimitive(sha(1)), candidate["sha"])
        val correction = validation.details.getValue("corrective_actions").jsonArray.first().jsonObject
        assertEquals(JsonPrimitive("github_search"), correction["tool"])
        assertEquals(JsonPrimitive("paths"), correction.getValue("arguments").jsonObject["mode"])
        assertEquals(JsonPrimitive(head), correction.getValue("arguments").jsonObject["commit_sha"])
    }

    @Test fun changesWithoutBaseReturnsAnActionableErrorBeforeAnyNetworkWork() = runTest {
        val client = session(GitHubRepositoryStateStore(), request = { error("Invalid request must not resolve the repository") })
        val failure = runCatching { client.execute("changed_since", "owner", "repo", buildJsonObject {}) }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure?.message.orEmpty().contains("CHANGES_BASE_REQUIRED"))
        assertTrue(failure?.message.orEmpty().contains("base_sha"))
        assertTrue(failure?.message.orEmpty().contains("github_pr"))
    }

    @Test fun oversizedRecursiveComparisonResumesAtThePinnedDirectoryWithoutInventingADeletion() = runTest {
        var recursiveReads = 0
        val client = session(GitHubRepositoryStateStore(), request = { path ->
            when {
                path.endsWith("/commits/work") -> commit(head, headTree)
                path.endsWith("/git/commits/$old") -> gitCommit(old, oldTree)
                path.endsWith("/git/trees/$oldTree?recursive=1") -> tree(listOf(item("module5/A.kt", sha(30), 1)))
                path.endsWith("/git/trees/$headTree?recursive=1") -> {
                    recursiveReads++
                    throw GitHubResponseTooLarge()
                }
                path.endsWith("/git/trees/$headTree") -> JsonObject(
                    tree(
                        (1..5).map { index ->
                            buildJsonObject {
                                put("path", "module$index")
                                put("sha", sha(index))
                                put("type", "tree")
                                put("mode", "040000")
                            }
                        }
                    ) + ("sha" to JsonPrimitive(headTree))
                )
                else -> {
                    val directory = path.substringAfterLast('/')
                    require(directory in (1..5).map(::sha))
                    JsonObject(tree(listOf(item("A.kt", sha(40), 1))) + ("sha" to JsonPrimitive(directory)))
                }
            }
        })
        val request = args("base" to JsonPrimitive(old))
        val partial = client.execute("changed_since", "owner", "repo", request).jsonObject
        assertEquals(JsonPrimitive(false), partial["tree_complete"])
        assertEquals(JsonPrimitive(false), partial["file_inventory_complete"])
        assertFalse(partial.getValue("files").jsonArray.any { it.jsonObject["filename"] == JsonPrimitive("module5/A.kt") })
        val finished = client.execute("changed_since", "owner", "repo", request).jsonObject
        assertEquals(JsonPrimitive(true), finished["tree_complete"])
        assertEquals(JsonPrimitive(5), finished["files_total"])
        assertEquals(JsonPrimitive("modified"), finished.getValue("files").jsonArray.last().jsonObject["status"])
        assertEquals(1, recursiveReads)
    }

    @Test fun changesPatchesUsePinnedCommitsAndPreserveMissingBinaryFiles() = runTest {
        var compares = 0
        val client = session(GitHubRepositoryStateStore(), request = { path ->
            when {
                path.endsWith("/commits/work") -> commit(head, headTree)
                path.endsWith("/git/commits/$old") -> gitCommit(old, oldTree)
                path.contains("/git/trees/$oldTree") -> tree(listOf(item("A.kt", sha(1), 30), item("image.png", sha(2), 30)))
                path.contains("/git/trees/$headTree") -> tree(listOf(item("A.kt", sha(3), 30), item("image.png", sha(4), 30)))
                path.contains("/compare/$old...$head?") -> {
                    compares++
                    buildJsonObject {
                        put(
                            "files",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("filename", "A.kt")
                                        put("patch", "@@ -1 +1 @@\n-old\n+new")
                                    }
                                )
                            )
                        )
                    }
                }
                else -> error("Unexpected path $path")
            }
        })
        val result = client.execute("changed_since", "owner", "repo", args("base" to JsonPrimitive(old), "include_patches" to JsonPrimitive(true))).jsonObject
        val files = result.getValue("files").jsonArray.map { it.jsonObject }
        assertEquals(1, compares)
        assertEquals(JsonPrimitive(true), files[0]["patch_available"])
        assertEquals(JsonPrimitive("COMPLETE"), files[0]["patch_state"])
        assertEquals(JsonPrimitive(false), files[0]["patch_truncated"])
        assertFalse("patch_unavailable_reason" in files[0])
        assertEquals(JsonPrimitive(false), files[1]["patch_available"])
        assertEquals(JsonPrimitive("UNAVAILABLE"), files[1]["patch_state"])
        assertEquals(JsonPrimitive(false), files[1]["patch_truncated"])
        assertTrue("patch_unavailable_reason" in files[1])
        assertEquals(JsonPrimitive(old), result["base_sha"])
        assertEquals(JsonPrimitive(head), result["head_sha"])
    }

    private val head = "a".repeat(40)
    private val old = "b".repeat(40)
    private val headTree = "c".repeat(40)
    private val oldTree = "d".repeat(40)
    private fun sha(index: Int) = index.toString(16).padStart(40, '0')
    private fun args(vararg fields: Pair<String, JsonElement>) = buildJsonObject {
        put("ref", "work")
        fields.forEach { (key, value) -> put(key, value) }
    }
    private fun item(path: String, sha: String, size: Int) = buildJsonObject {
        put("path", path)
        put("sha", sha)
        put("type", "blob")
        put("mode", "100644")
        put("size", size)
    }
    private fun gitCommit(sha: String, tree: String) = buildJsonObject {
        put("sha", sha)
        put("tree", buildJsonObject { put("sha", tree) })
    }
    private fun commit(sha: String, tree: String) = buildJsonObject {
        put("sha", sha)
        put("commit", buildJsonObject { put("tree", buildJsonObject { put("sha", tree) }) })
    }
    private fun tree(entries: List<JsonObject>, truncated: Boolean = false) = buildJsonObject {
        put("tree", JsonArray(entries))
        put("truncated", truncated)
    }
    private fun blob(sha: String, text: String) = buildJsonObject {
        put("sha", sha)
        put("encoding", "base64")
        put("content", Base64.getEncoder().encodeToString(text.encodeToByteArray()))
    }
    private fun session(store: GitHubRepositoryStateStore, task: String = "task", account: String = "account", request: suspend (String) -> JsonElement, write: suspend (String, JsonObject) -> JsonElement = { _, _ -> error("No write expected") }) = GitHubRepositorySession(account, "connection", "conversation", task, store, request, write)

    @Test fun largeBlobAndLongLineUseBoundedExpandableEvidenceAcrossRestart() = runTest {
        val directory = Files.createTempDirectory("github-large-evidence").toFile()
        val text = "val payload = \"" + "alpha🧪".repeat(50000) + "\"\nfun finalMarker() = 7\n"
        var requests = 0
        val fetch: suspend (String) -> JsonElement = { path ->
            requests++
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(listOf(item("src/Large.kt", sha(1), text.encodeToByteArray().size)))
                "/git/blobs/" in path -> blob(sha(1), text)
                else -> error(path)
            }
        }
        try {
            val first = session(GitHubRepositoryStateStore(directory), request = fetch)
            val page = first.execute("read_ranges", "owner", "repo", args("path" to JsonPrimitive("src/Large.kt"), "end_line" to JsonPrimitive(1))).jsonObject
            val firstItem = page["items"]!!.jsonArray.single().jsonObject
            assertTrue(firstItem["truncated"]!!.jsonPrimitive.booleanOrNull == true)
            assertFalse(firstItem["complete_file"]!!.jsonPrimitive.booleanOrNull == true)
            assertTrue(firstItem["content"]!!.jsonPrimitive.content.encodeToByteArray().size <= 32768)
            assertEquals(3, requests)
            val restored = session(GitHubRepositoryStateStore(directory), request = { error("Immutable content must survive restart: $it") })
            val expanded = restored.execute("read_ranges", "owner", "repo", args("evidence_id" to page.getValue("evidence_id"), "ranges" to JsonArray(listOf(firstItem.getValue("continuation"))))).jsonObject
            val next = expanded["items"]!!.jsonArray.single().jsonObject
            assertEquals(firstItem["content"]!!.jsonPrimitive.content.length, next["start_offset"]!!.jsonPrimitive.intOrNull)
            assertEquals(text.substring(firstItem["content"]!!.jsonPrimitive.content.length).take(next["content"]!!.jsonPrimitive.content.length), next["content"]!!.jsonPrimitive.content)
            val found = restored.execute("search_repository", "owner", "repo", args("query" to JsonPrimitive("finalMarker"), "mode" to JsonPrimitive("definitions"))).jsonObject
            assertEquals("src/Large.kt", found["items"]!!.jsonArray.single().jsonObject["path"]!!.jsonPrimitive.content)
            assertEquals(head, restored.snapshot()!!.commitSha)
            assertTrue(restored.snapshot()!!.evidenceHandles.isNotEmpty())
            assertTrue(runCatching { session(GitHubRepositoryStateStore(directory), account = "other-account", request = fetch).execute("read_ranges", "owner", "repo", args("evidence_id" to page.getValue("evidence_id"))) }.isFailure)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun taskPinsRevisionButExplicitContextChangeAndNewTaskBootstrapAreSupported() = runTest {
        val store = GitHubRepositoryStateStore()
        val fetch: suspend (String) -> JsonElement = { path ->
            when {
                path.endsWith("/commits/other") || path.endsWith("/commits/$old") -> commit(old, oldTree)
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(emptyList())
                else -> error(path)
            }
        }
        val client = session(store, request = fetch)
        client.execute("resolve_context", "owner", "repo", args())
        client.execute("search_repository", "owner", "repo", args("ref" to JsonPrimitive("other"), "query" to JsonPrimitive("x")))
        assertEquals(head, client.snapshot()!!.commitSha)
        client.execute("resolve_context", "owner", "repo", args("ref" to JsonPrimitive("other")))
        assertEquals(old, client.snapshot()!!.commitSha)
        assertTrue(runCatching { client.execute("read_ranges", "owner", "repo", args("commit_sha" to JsonPrimitive(head), "ranges" to JsonArray(emptyList()))) }.isFailure)
    }

    @Test fun immutableAlternateReadDoesNotRebindTaskAndConversationSelectionSeedsNextTask() = runTest {
        val store = GitHubRepositoryStateStore()
        val fetch: suspend (String) -> JsonElement = { path ->
            when {
                path.endsWith("/commits/other") || path.endsWith("/commits/$old") -> commit(old, oldTree)
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(listOf(item("A.kt", sha(1), 8)))
                "/git/blobs/" in path -> blob(sha(1), "val x=1\n")
                else -> error(path)
            }
        }
        val first = session(store, request = fetch)
        first.execute("resolve_context", "owner", "repo", args("ref" to JsonPrimitive("other")))
        first.execute("read_ranges", "owner", "repo", args("commit_sha" to JsonPrimitive(head), "path" to JsonPrimitive("A.kt")))
        assertEquals(old, first.snapshot()!!.commitSha)
        val next = session(store, task = "next-task", request = fetch)
        assertEquals("other", next.context()!!.ref)
        val fresh = next.execute("resolve_context", "owner", "repo", buildJsonObject {}).jsonObject
        assertEquals(old, fresh["commit_sha"]!!.jsonPrimitive.content)
        assertNotEquals(first.snapshot()!!.taskId, next.snapshot()!!.taskId)
    }

    @Test fun anotherSessionSelectingANewRevisionIsNotOverwrittenByAnOlderEvidenceRead() = runTest {
        val store = GitHubRepositoryStateStore()
        val fetch: suspend (String) -> JsonElement = { path ->
            when {
                path.endsWith("/commits/other") -> commit(old, oldTree)
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(listOf(item("A.kt", sha(1), 8)))
                "/git/blobs/" in path -> blob(sha(1), "val x=1\n")
                else -> error(path)
            }
        }
        val earlier = session(store, request = fetch)
        earlier.execute("resolve_context", "owner", "repo", args())
        val later = session(store, request = fetch)
        later.execute("resolve_context", "owner", "repo", args("ref" to JsonPrimitive("other")))
        val read = earlier.execute("read_ranges", "owner", "repo", args("commit_sha" to JsonPrimitive(head), "path" to JsonPrimitive("A.kt"))).jsonObject
        assertEquals(head, read["commit_sha"]!!.jsonPrimitive.content)
        assertEquals(old, earlier.snapshot()!!.commitSha)
        assertEquals(old, later.snapshot()!!.commitSha)
        assertTrue(later.snapshot()!!.evidenceHandles.contains(read["evidence_id"]!!.jsonPrimitive.content))
        assertEquals("other", session(store, task = "following-task", request = fetch).context()!!.ref)
    }

    @Test fun concurrentEvidenceReadsRetainEveryHandleWithoutRebindingTheSnapshot() = runTest {
        val store = GitHubRepositoryStateStore()
        val body = (1..8).joinToString("\n") { "line $it" }
        val fetch: suspend (String) -> JsonElement = { path ->
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(listOf(item("A.kt", sha(1), body.length)))
                "/git/blobs/" in path -> blob(sha(1), body)
                else -> error(path)
            }
        }
        val client = session(store, request = fetch)
        client.execute("resolve_context", "owner", "repo", args())
        val handles = (1..8).map { line ->
            async {
                session(store, request = fetch).execute("read_ranges", "owner", "repo", args("path" to JsonPrimitive("A.kt"), "start_line" to JsonPrimitive(line), "end_line" to JsonPrimitive(line))).jsonObject["evidence_id"]!!.jsonPrimitive.content
            }
        }.awaitAll()
        assertEquals(8, handles.distinct().size)
        assertEquals(handles.toSet(), client.snapshot()!!.evidenceHandles.toSet())
        assertEquals(head, client.snapshot()!!.commitSha)
    }

    @Test fun revisionChangeWhilePatchBodiesLoadCannotPublishAnOldStageOverTheNewSelection() = runTest {
        verifyStageSelectionRace(explicitBranch = false)
    }

    @Test fun explicitStageKeepsItsPinnedTargetWhenSelectionChangesWhileBodiesLoad() = runTest {
        verifyStageSelectionRace(explicitBranch = true)
    }

    private suspend fun verifyStageSelectionRace(explicitBranch: Boolean) = coroutineScope {
        val store = GitHubRepositoryStateStore()
        val readingBlob = CompletableDeferred<Unit>()
        val releaseBlob = CompletableDeferred<Unit>()
        val fetch: suspend (String) -> JsonElement = { path ->
            when {
                path.endsWith("/commits/other") -> commit(old, oldTree)
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(listOf(item("A.kt", sha(1), 8)))
                else -> {
                    readingBlob.complete(Unit)
                    releaseBlob.await()
                    blob(sha(1), "val x=1\n")
                }
            }
        }
        val client = session(store, request = fetch)
        client.execute("resolve_context", "owner", "repo", args())
        val staged = async {
            runCatching {
                client.execute(
                    "stage_patch",
                    "owner",
                    "repo",
                    JsonObject(
                        args(
                            "edits" to JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("path", "A.kt")
                                        put("expected_blob_sha", sha(1))
                                        put("old_text", "x=1")
                                        put("new_text", "x=2")
                                    }
                                )
                            )
                        ) + if (explicitBranch) mapOf("branch" to JsonPrimitive("work"), "expected_head_sha" to JsonPrimitive(head)) else emptyMap()
                    )
                )
            }
        }
        readingBlob.await()
        session(store, request = fetch).execute("resolve_context", "owner", "repo", args("ref" to JsonPrimitive("other")))
        releaseBlob.complete(Unit)
        val outcome = staged.await()
        if (explicitBranch) {
            val receipt = outcome.getOrThrow().jsonObject
            assertEquals(JsonPrimitive("work"), receipt["branch"])
            assertEquals(JsonPrimitive(head), receipt["expected_head_sha"])
            val recovery = client.execute("recovery_context", "owner", "repo", args("branch" to JsonPrimitive("work"))).jsonObject
            assertTrue(recovery.toString().contains(receipt.getValue("stage_id").jsonPrimitive.content))
        } else {
            assertTrue(outcome.exceptionOrNull()?.message.orEmpty().contains("Task revision changed"))
            assertEquals(null, store.read("account:connection:conversation:task", "staged-patches"))
        }
        assertEquals(old, client.snapshot()!!.commitSha)
        assertEquals("other", client.snapshot()!!.ref)
        assertEquals(null, client.snapshot()!!.stagedPatchId)
    }

    @Test fun searchContinuationIsBoundedIncludesScopeAndReusesUnchangedBlobs() = runTest {
        var blobs = 0
        val entries = (1..30).map { item("src/F${it.toString().padStart(2, '0')}.kt", sha(it), 24) }
        val fetch: suspend (String) -> JsonElement = { path ->
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(entries)
                "/git/blobs/" in path -> {
                    synchronized(fetchCounterLock) { blobs++ }
                    blob(path.substringAfterLast('/'), "val ordinary = 1\n")
                }
                else -> error(path)
            }
        }
        val client = session(GitHubRepositoryStateStore(), request = fetch)
        val first = client.execute("search_repository", "owner", "repo", args("query" to JsonPrimitive("missing"), "path_prefix" to JsonPrimitive("src/"))).jsonObject
        assertEquals(GitHubSearchArguments.DEFAULT_NEW_BLOBS, blobs)
        assertTrue(first["has_more"]!!.jsonPrimitive.booleanOrNull == true)
        assertFalse(first["complete"]!!.jsonPrimitive.booleanOrNull == true)
        val continuation = first["continuation"]!!.jsonObject
        assertEquals(JsonPrimitive(GitHubSearchArguments.DEFAULT_NEW_BLOBS), continuation["max_new_blobs"])
        assertEquals("src/", continuation["path_prefix"]!!.jsonPrimitive.content)
        var page = client.execute("search_repository", "owner", "repo", continuation).jsonObject
        while (page["has_more"]?.jsonPrimitive?.booleanOrNull == true) {
            page = client.execute("search_repository", "owner", "repo", page.getValue("continuation").jsonObject).jsonObject
        }
        assertEquals(30, blobs)
        client.execute("search_repository", "owner", "repo", args("query" to JsonPrimitive("missing")))
        assertEquals(30, blobs)
        assertEquals(30, client.execute("index_status", "owner", "repo", args()).jsonObject["indexed_blobs"]!!.jsonPrimitive.intOrNull)
    }

    @Test fun binaryCandidatesConsumeTheFetchBudgetInsteadOfBypassingIt() = runTest {
        var blobs = 0
        val client = session(GitHubRepositoryStateStore(), request = { path ->
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree((1..100).map { item("binary$it", sha(it), 1) })
                else -> {
                    synchronized(fetchCounterLock) { blobs++ }
                    blob(path.substringAfterLast('/'), "\u0000")
                }
            }
        })
        val result = client.execute("search_repository", "owner", "repo", args("query" to JsonPrimitive("absent"))).jsonObject
        assertEquals(GitHubSearchArguments.DEFAULT_NEW_BLOBS, blobs)
        assertEquals(GitHubSearchArguments.DEFAULT_NEW_BLOBS, result["skipped_files"]!!.jsonPrimitive.intOrNull)
        assertTrue(result["has_more"]!!.jsonPrimitive.booleanOrNull == true)
    }

    @Test fun compoundPatchReadsPinnedBlobAndRejectsAmbiguousOrMixedEdits() = runTest {
        var writes = 0
        var blobReads = 0
        val client = session(GitHubRepositoryStateStore(), request = { path ->
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(listOf(item("A.kt", sha(1), 100)))
                else -> {
                    synchronized(fetchCounterLock) { blobReads++ }
                    blob(sha(1), "fun answer() = 41\n// duplicate duplicate\n")
                }
            }
        }, write = { _, _ ->
            writes++
            buildJsonObject {}
        })
        fun patch(search: String) = args("target_file" to JsonPrimitive("A.kt"), "search_snippet" to JsonPrimitive(search), "replacement_snippet" to JsonPrimitive("42"))
        val staged = client.execute("stage_patch", "owner", "repo", patch("41")).jsonObject
        assertEquals(1, blobReads)
        assertEquals(0, writes)
        assertEquals(head, staged["expected_head_sha"]!!.jsonPrimitive.content)
        assertEquals(false, staged["committed"]!!.jsonPrimitive.booleanOrNull)
        assertTrue(staged["preview"].toString().contains("42"))
        assertTrue(runCatching { client.execute("stage_patch", "owner", "repo", patch("duplicate")) }.isFailure)
        assertTrue(runCatching { client.execute("stage_patch", "owner", "repo", JsonObject(patch("41") + ("edits" to JsonArray(emptyList())))) }.isFailure)
        val otherBranchStage = client.execute("stage_patch", "owner", "repo", JsonObject(patch("41") + mapOf("branch" to JsonPrimitive("other"), "expected_head_sha" to JsonPrimitive(head)))).jsonObject
        assertEquals(JsonPrimitive("other"), otherBranchStage["branch"])
        assertEquals(head, otherBranchStage["expected_head_sha"]!!.jsonPrimitive.content)
        assertEquals("work", client.snapshot()!!.ref)
        assertTrue(runCatching { client.execute("stage_patch", "owner", "repo", JsonObject(patch("41") + mapOf("branch" to JsonPrimitive("other"), "expected_head_sha" to JsonPrimitive(old)))) }.isFailure)
        val absent = runCatching { client.execute("stage_patch", "owner", "repo", JsonObject(patch("41") + ("target_file" to JsonPrimitive("work/A.kt")))) }.exceptionOrNull()
        assertTrue(absent is IllegalArgumentException)
        assertTrue(absent?.message.orEmpty().contains("repository-relative"))
        assertEquals(1, blobReads)
        assertEquals(0, writes)
    }

    @Test fun immutableStageVersionsRestoreWithoutChangingRemoteState() = runTest {
        var writes = 0
        val store = GitHubRepositoryStateStore()
        val fetch: suspend (String) -> JsonElement = { path ->
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(listOf(item("A.kt", sha(1), 30)))
                else -> blob(sha(1), "fun answer() = 41\n")
            }
        }
        val client = session(store, request = fetch, write = { _, _ ->
            writes++
            buildJsonObject { put("sha", old) }
        })
        fun patch(value: String) = args("target_file" to JsonPrimitive("A.kt"), "search_snippet" to JsonPrimitive("41"), "replacement_snippet" to JsonPrimitive(value))
        val first = client.execute("stage_patch", "owner", "repo", patch("42")).jsonObject
        val second = client.execute("stage_patch", "owner", "repo", patch("43")).jsonObject
        assertNotEquals(first["stage_id"], second["stage_id"])
        assertEquals(first["stage_id"], second["parent_stage_id"])
        val restored = client.execute("stage_patch", "owner", "repo", args("restore_stage_id" to first.getValue("stage_id"))).jsonObject
        assertEquals(first["stage_id"], restored["stage_id"])
        assertEquals(first["stage_id"]!!.jsonPrimitive.content, client.snapshot()!!.stagedPatchId)
        assertEquals(false, restored["remote_state_changed"]!!.jsonPrimitive.booleanOrNull)
        assertEquals(0, writes)
        client.execute("task_context", "owner", "repo", args("ref" to JsonPrimitive("other")))
        val selected = client.snapshot()
        val reopened = client.execute("stage_patch", "owner", "repo", args("restore_stage_id" to first.getValue("stage_id"))).jsonObject
        assertEquals(first["stage_id"], reopened["stage_id"])
        assertEquals(JsonPrimitive("work"), reopened["branch"])
        assertEquals(JsonPrimitive(false), reopened["remote_state_changed"])
        assertEquals(selected, client.snapshot())
        assertTrue(runCatching { client.execute("stage_patch", "owner", "repo", args("restore_stage_id" to first.getValue("stage_id"), "branch" to JsonPrimitive("other"))) }.isFailure)
        assertTrue(runCatching { client.execute("stage_patch", "owner", "repo", args("restore_stage_id" to first.getValue("stage_id"), "commit_sha" to JsonPrimitive(old))) }.isFailure)
        assertEquals(0, writes)
    }

    @Test fun stagedExactPatchPersistsOriginalBlobAndCommitsOnceAcrossRestart() = runTest {
        val dir = Files.createTempDirectory("github-stage").toFile()
        var writes = 0
        val fetch: suspend (String) -> JsonElement = { path ->
            when {
                "/commits/" in path -> commit(head, headTree)
                "/git/trees/" in path -> tree(listOf(item("A.kt", sha(1), 30)))
                else -> blob(sha(1), "fun answer() = 41\n")
            }
        }
        val write: suspend (String, JsonObject) -> JsonElement = { _, data ->
            writes++
            assertEquals(head, data["expected_head_sha"]!!.jsonPrimitive.content)
            val file = data["files"]!!.jsonArray.single().jsonObject
            assertEquals(sha(1), file["expected_blob_sha"]!!.jsonPrimitive.content)
            assertEquals("fun answer() = 42\n", file["content"]!!.jsonPrimitive.content)
            buildJsonObject { put("sha", old) }
        }
        try {
            val client = session(GitHubRepositoryStateStore(dir), request = fetch, write = write)
            val edits = JsonArray(
                listOf(
                    buildJsonObject {
                        put("path", "A.kt")
                        put("expected_blob_sha", sha(1))
                        put("old_text", "41")
                        put("new_text", "42")
                    }
                )
            )
            val staged = client.execute("stage_patch", "owner", "repo", args("edits" to edits)).jsonObject
            assertFalse(staged["committed"]!!.jsonPrimitive.booleanOrNull == true)
            assertTrue(staged.toString().contains("42"))
            val restored = session(GitHubRepositoryStateStore(dir), request = fetch, write = write)
            val commitArgs = args("stage_id" to staged.getValue("stage_id"), "expected_head_sha" to staged.getValue("expected_head_sha"), "branch" to JsonPrimitive("work"), "message" to JsonPrimitive("Fix answer"))
            assertTrue(runCatching { restored.execute("commit_staged_patch", "owner", "repo", JsonObject(commitArgs + ("expected_head_sha" to JsonPrimitive(sha(8))))) }.isFailure)
            assertEquals(0, writes)
            val receipt = restored.execute("commit_staged_patch", "owner", "repo", commitArgs)
            val restaged = restored.execute("stage_patch", "owner", "repo", args("edits" to edits)).jsonObject
            assertEquals(staged["stage_id"], restaged["stage_id"])
            assertTrue(restaged["committed"]!!.jsonPrimitive.booleanOrNull == true)
            assertEquals(receipt, restaged["commit_receipt"])
            assertEquals(receipt, session(GitHubRepositoryStateStore(dir), request = fetch, write = write).execute("commit_staged_patch", "owner", "repo", commitArgs))
            assertEquals(1, writes)
            assertTrue(runCatching { session(GitHubRepositoryStateStore(dir), task = "another", request = fetch, write = write).execute("commit_staged_patch", "owner", "repo", commitArgs) }.isFailure)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun exactPatchesRejectAmbiguousAnchorsWrongBlobAndTraversal() {
        val original = mapOf("A.kt" to (sha(1) to "x x"))
        fun edit(blob: String = sha(1), path: String = "A.kt", occurrence: Int? = null) = JsonArray(
            listOf(
                buildJsonObject {
                    put("path", path)
                    put("expected_blob_sha", blob)
                    put("old_text", "x")
                    put("new_text", "y")
                    occurrence?.let { put("occurrence", it) }
                }
            )
        )
        assertTrue(runCatching { GitHubPatchStager.apply(original, edit()) }.isFailure)
        assertTrue(runCatching { GitHubPatchStager.apply(original, edit(sha(2), occurrence = 1)) }.isFailure)
        assertTrue(runCatching { GitHubPatchStager.apply(original, edit(path = "../A.kt", occurrence = 1)) }.isFailure)
        assertEquals("x y", GitHubPatchStager.apply(original, edit(occurrence = 2)).single().jsonObject["content"]!!.jsonPrimitive.content)
    }

    @Test fun exactPatchAnchorsCountOverlappingOccurrencesBeforeSelectingAnEdit() {
        val original = mapOf("A.kt" to (sha(1) to "aaa"))
        fun edit(occurrence: Int? = null) = JsonArray(
            listOf(
                buildJsonObject {
                    put("path", "A.kt")
                    put("expected_blob_sha", sha(1))
                    put("old_text", "aa")
                    put("new_text", "y")
                    occurrence?.let { put("occurrence", it) }
                }
            )
        )
        assertTrue(runCatching { GitHubPatchStager.apply(original, edit()) }.exceptionOrNull()?.message.orEmpty().contains("Ambiguous"))
        assertEquals("ya", GitHubPatchStager.apply(original, edit(1)).single().jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals("ay", GitHubPatchStager.apply(original, edit(2)).single().jsonObject["content"]!!.jsonPrimitive.content)
    }

    @Test fun treeComparisonPagesEveryOneOf350ChangedFiles() = runTest {
        val client = session(GitHubRepositoryStateStore(), request = { path ->
            when {
                path.endsWith("/git/commits/$old") -> gitCommit(old, oldTree)
                "/commits/" in path -> commit(head, headTree)
                oldTree in path -> tree((1..350).map { item("src/$it.kt", sha(it), 1) })
                headTree in path -> tree((1..350).map { item("src/$it.kt", sha(it + 1000), 1) })
                else -> error(path)
            }
        })
        val names = mutableSetOf<String>()
        var request = args("base" to JsonPrimitive(old))
        repeat(4) { page ->
            val result = client.execute("changed_since", "owner", "repo", request).jsonObject
            assertEquals(350, result["files_total"]!!.jsonPrimitive.intOrNull)
            assertTrue(result["tree_complete"]!!.jsonPrimitive.booleanOrNull == true)
            result["files"]!!.jsonArray.forEach { names += it.jsonObject["filename"]!!.jsonPrimitive.content }
            if (page < 3) request = result["continuation"]!!.jsonObject else assertFalse(result["has_more"]!!.jsonPrimitive.booleanOrNull == true)
        }
        assertEquals(350, names.size)
    }

    @Test fun localIndexMakesBoundsAndOneCharacterSymbolsExplicit() {
        val index = GitHubLocalIndex.build("val x = 1\n".repeat(10000))
        assertTrue(index["definitions"]!!.jsonArray.any { it.jsonObject["name"]!!.jsonPrimitive.content == "x" })
        assertTrue(index["definitions"]!!.jsonArray.size <= 2000)
        assertTrue(index["references"]!!.jsonArray.size <= 6000)
        assertFalse(index["definitions_complete"]!!.jsonPrimitive.booleanOrNull == true)
        assertFalse(index["references_complete"]!!.jsonPrimitive.booleanOrNull == true)
        assertFalse(index["compiler_resolution"]!!.jsonPrimitive.booleanOrNull == true)
        assertNotNull(index["line_count"])
    }
}
