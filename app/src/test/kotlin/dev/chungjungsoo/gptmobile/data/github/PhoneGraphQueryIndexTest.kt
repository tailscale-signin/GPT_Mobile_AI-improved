package dev.chungjungsoo.gptmobile.data.github

import java.nio.file.Files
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneGraphQueryIndexTest {
    private val context = GitHubTaskSnapshot("account", "connection", "conversation", "task", "owner", "repo", "main", "a".repeat(40), "b".repeat(40))
    private val scope = "authorized-account-repository"
    private val status = buildJsonObject { put("complete", true) }

    private class Fixture(val tree: JsonObject, val cached: Map<String, JsonObject>, val topology: PhoneMapTopology, val base: JsonObject, val snapshot: String)

    private fun fixture(): Fixture {
        val sources = linkedMapOf(
            "src/Worker.kt" to "package sample\nfun dispatch() { work() }\nfun work() {}\nfun workflow() { work() }",
            "src/Other.kt" to "package sample\nfun another() { work() }",
            ".private/Worker.kt" to "package hidden\nfun work() {}"
        )
        val cached = sources.entries.mapIndexed { index, (path, source) ->
            path to buildJsonObject {
                put("sha", (index + 1).toString().repeat(40))
                put("content", source)
            }
        }.toMap()
        val tree = buildJsonObject {
            put("sha", context.treeSha)
            put("truncated", false)
            put(
                "tree",
                JsonArray(
                    cached.map { (path, blob) ->
                        buildJsonObject {
                            put("path", path)
                            put("type", "blob")
                            put("sha", blob.getValue("sha"))
                        }
                    }
                )
            )
        }
        var topology: PhoneMapTopology? = null
        var snapshot = ""
        val base = PhoneRepositoryGraph.execute(context, tree, cached, status, args("architecture"), snapshotOutput = { snapshot = it }) { topology = it }
        return Fixture(tree, cached, requireNotNull(topology), base, snapshot)
    }

    private fun args(action: String, query: String = "", symbol: String = "", cursor: String? = null, extra: JsonObject = JsonObject(emptyMap())) = buildJsonObject {
        put("action", action)
        if (query.isNotEmpty()) put("query", query)
        if (symbol.isNotEmpty()) put("symbol", symbol)
        put("page_size", 2)
        put("budget_bytes", 32000)
        cursor?.let { put("result_cursor", it) }
        extra.forEach { (key, value) -> put(key, value) }
    }

    private suspend fun save(store: GitHubRepositoryStateStore, fixture: Fixture): String {
        val key = PhoneGraphQueryIndex.key(context, fixture.tree, setOf("phone-graph:source-a"), args("architecture"))
        assertTrue(PhoneGraphQueryIndex.save(store, scope, key, fixture.topology, fixture.base, fixture.snapshot))
        return key
    }

    @Test fun literalSearchAndIndependentNodeEdgeCursorsMatchCanonicalMap() = runBlocking {
        val fixture = fixture()
        val store = GitHubRepositoryStateStore()
        val key = save(store, fixture)
        var cursor: String? = null
        var pages = 0
        do {
            val arguments = args("query", "work", cursor = cursor)
            val expected = PhoneRepositoryGraph.execute(context, fixture.tree, fixture.cached, status, arguments)
            val actual = requireNotNull(PhoneGraphQueryIndex.query(store, scope, key, arguments))
            assertEquals(expected, JsonObject(actual - "query_index"))
            cursor = actual["next_cursor"]?.jsonPrimitive?.content
            assertTrue(++pages < 20)
        } while (cursor != null)
        assertTrue(pages > 1)
    }

    @Test fun exactSymbolsFilesAndDirectoriesKeepCallerCalleeSemantics() = runBlocking {
        val fixture = fixture()
        val store = GitHubRepositoryStateStore()
        val key = save(store, fixture)
        for (action in listOf("node", "callers", "callees")) {
            for (symbol in listOf("work", "src/Worker.kt", "src", "missing")) {
                val arguments = args(action, symbol = symbol)
                val expected = PhoneRepositoryGraph.execute(context, fixture.tree, fixture.cached, status, arguments)
                val actual = requireNotNull(PhoneGraphQueryIndex.query(store, scope, key, arguments))
                assertEquals("$action $symbol", expected, JsonObject(actual - "query_index"))
            }
        }
    }

    @Test fun hiddenFilesFieldProjectionAndCaseInsensitiveSearchKeepCanonicalRanking() = runBlocking {
        val fixture = fixture()
        val store = GitHubRepositoryStateStore()
        val key = save(store, fixture)
        for (indexedOnly in listOf(true, false)) {
            for (includeHidden in listOf(true, false)) {
                val arguments = args(
                    "query",
                    "WORK",
                    extra = buildJsonObject {
                        put("indexed_only", indexedOnly)
                        put("include_dotfiles", includeHidden)
                        put("fields", JsonArray(listOf("path", "name").map(::JsonPrimitive)))
                    }
                )
                val expected = PhoneRepositoryGraph.execute(context, fixture.tree, fixture.cached, status, arguments)
                val actual = requireNotNull(PhoneGraphQueryIndex.query(store, scope, key, arguments))
                assertEquals(expected, JsonObject(actual - "query_index"))
            }
        }
    }

    @Test fun typoTermExpansionAndShortQueriesUseCanonicalFallback() = runBlocking {
        val fixture = fixture()
        val store = GitHubRepositoryStateStore()
        val key = save(store, fixture)
        for (query in listOf("wo", "disptach", "Where is microphone capture?", "", "absent-from-every-path")) {
            assertNull(PhoneGraphQueryIndex.query(store, scope, key, args("query", query)))
        }
        assertNull(PhoneGraphQueryIndex.query(store, scope, key, args("impact", symbol = "work")))
    }

    @Test fun corruptOrMissingPostingPageCannotBecomeAnEmptySuccess() = runBlocking {
        val fixture = fixture()
        for (corrupt in listOf(false, true)) {
            val store = GitHubRepositoryStateStore()
            val key = save(store, fixture)
            val manifest = requireNotNull(store.read(scope, key))
            for (digest in manifest.getValue("posting_pages").jsonArray) {
                val page = "$key:page:${digest.jsonPrimitive.content}"
                if (corrupt) store.write(scope, page, buildJsonObject { put("wrong", true) }) else store.remove(scope, page)
            }
            assertNull(PhoneGraphQueryIndex.query(store, scope, key, args("query", "work")))
        }
    }

    /** On the recorded phone the read time ended before the last page, twelve reads in a row, and nothing was reused. */
    @Test fun aSaveThatRanOutOfTimeContinuesWhereItStopped() = runBlocking {
        val fixture = fixture()
        val store = GitHubRepositoryStateStore()
        val key = save(store, fixture)
        val manifest = requireNotNull(store.read(scope, key))
        val pages = manifest.getValue("posting_pages").jsonArray.map { "$key:page:${it.jsonPrimitive.content}" }.distinct()
        val written = pages.first()
        val missing = pages.last()
        val original = requireNotNull(store.read(scope, written))
        val marker = buildJsonObject { put("written", "before the interruption") }
        store.write(scope, written, marker)
        store.remove(scope, missing)
        store.remove(scope, key)
        assertFalse(PhoneGraphQueryIndex.lookup(store, scope, key, args("query", "work")).published)
        save(store, fixture)
        assertEquals("A page that is already there is not written twice.", marker, store.read(scope, written))
        assertNotNull(store.read(scope, missing))
        assertEquals(manifest, store.read(scope, key))
        // With a published index a save is a repair, so no page is trusted.
        save(store, fixture)
        assertEquals(original, store.read(scope, written))
    }

    @Test fun onlyAMissingOrUnusableIndexIsWorthWritingAgain() = runBlocking {
        val fixture = fixture()
        val store = GitHubRepositoryStateStore()
        val key = save(store, fixture)
        for (arguments in listOf(args("query", "work"), args("query", "absent-from-every-path"), args("architecture"), args("metrics"))) {
            assertTrue(PhoneGraphQueryIndex.lookup(store, scope, key, arguments).published)
        }
        requireNotNull(store.read(scope, key)).getValue("posting_pages").jsonArray.forEach { store.remove(scope, "$key:page:${it.jsonPrimitive.content}") }
        assertFalse(PhoneGraphQueryIndex.lookup(store, scope, key, args("query", "work")).published)
        assertFalse(PhoneGraphQueryIndex.lookup(store, scope, "$key-other", args("architecture")).published)
    }

    @Test fun persistentIndexSurvivesRestartAndCurrentCoverageChangesItsKey() = runBlocking {
        val directory = Files.createTempDirectory("phone-query-index").toFile()
        try {
            val fixture = fixture()
            val key = save(GitHubRepositoryStateStore(directory), fixture)
            val restarted = GitHubRepositoryStateStore(directory)
            assertNotNull(PhoneGraphQueryIndex.query(restarted, scope, key, args("query", "work")))
            val changed = PhoneGraphQueryIndex.key(context, fixture.tree, setOf("phone-graph:source-a", "phone-graph:source-b"), args("architecture"))
            assertNotEquals(key, PhoneGraphQueryIndex.key(context, fixture.tree, setOf("phone-graph:source-a", "blob:newly-cached-source"), args("architecture")))
            assertNotEquals(key, PhoneGraphQueryIndex.key(context, fixture.tree, setOf("phone-graph:source-a"), args("architecture"), preparedThrough = 1))
            assertNotEquals(key, changed)
            assertNull(PhoneGraphQueryIndex.query(restarted, scope, changed, args("query", "work")))
            assertNotEquals(key, PhoneGraphQueryIndex.key(context.copy(connectionUid = "revoked-or-different"), fixture.tree, setOf("phone-graph:source-a"), args("architecture")))
            assertNull(PhoneGraphQueryIndex.query(restarted, "different-account", key, args("query", "work")))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun changedPreparationOrderCannotReuseEarlierGenerationMetadata() = runBlocking {
        val store = GitHubRepositoryStateStore()
        val fixture = fixture()
        val sourceKeys = setOf("phone-graph:source-a")
        val previous = PhoneGraphQueryIndex.key(context, fixture.tree, sourceKeys, args("architecture"), preparedThrough = 1, orderIdentity = "5:repository:old-focus")
        val current = PhoneGraphQueryIndex.key(context, fixture.tree, sourceKeys, args("architecture"), preparedThrough = 1, orderIdentity = "6:repository:new-focus")
        assertTrue(PhoneGraphQueryIndex.save(store, scope, previous, fixture.topology, fixture.base, fixture.snapshot))
        assertNotNull(PhoneGraphQueryIndex.query(store, scope, previous, args("query", "work")))
        assertNotEquals(previous, current)
        assertNull(PhoneGraphQueryIndex.query(store, scope, current, args("query", "work")))
        val updatedGraph = JsonObject(fixture.base.getValue("graph").jsonObject + ("index_order_version" to JsonPrimitive(6)))
        val updatedBase = JsonObject(fixture.base + ("graph" to updatedGraph))
        assertTrue(PhoneGraphQueryIndex.save(store, scope, current, fixture.topology, updatedBase, fixture.snapshot))
        val result = requireNotNull(PhoneGraphQueryIndex.query(store, scope, current, args("query", "work")))
        assertEquals(JsonPrimitive(6), result.getValue("graph").jsonObject["index_order_version"])
    }

    @Test fun changedQueryOrSourceSnapshotRejectsPreviouslyIssuedCursor() = runBlocking {
        val fixture = fixture()
        val store = GitHubRepositoryStateStore()
        val key = save(store, fixture)
        val first = requireNotNull(PhoneGraphQueryIndex.query(store, scope, key, args("query", "work")))
        val cursor = first.getValue("next_cursor").jsonPrimitive.content
        assertTrue(runCatching { PhoneGraphQueryIndex.query(store, scope, key, args("query", "Worker", cursor = cursor)) }.isFailure)
        val manifest = requireNotNull(store.read(scope, key))
        store.write(scope, key, JsonObject(manifest + ("snapshot" to JsonPrimitive("f".repeat(24)))))
        assertTrue(runCatching { PhoneGraphQueryIndex.query(store, scope, key, args("query", "work", cursor = cursor)) }.isFailure)
    }

    @Test fun narrowTenThousandNodeQueryDecodesOneBoundedNodePage() = runBlocking {
        val store = GitHubRepositoryStateStore()
        val nodes = (0 until 10_000).map { index ->
            val name = if (index == 5012) "specificWorkTarget" else "ordinaryFunction$index"
            buildJsonObject {
                put("id", "symbol-$index")
                put("path", "src/File$index.kt")
                put("name", name)
                put("qualified", "sample.$name")
                put("kind", "function")
                put("indexed", true)
            }
        }
        val topology = PhoneMapTopology(nodes, emptyList(), false, 0)
        val base = buildJsonObject {
            put("status", "INDEXED")
            put(
                "graph",
                buildJsonObject {
                    put("nodes", nodes.size)
                    put("edges", 0)
                }
            )
        }
        val key = "phone-graph:lookup-v1:large-fixture"
        assertTrue(PhoneGraphQueryIndex.save(store, scope, key, topology, base, "a".repeat(24)))
        val result = requireNotNull(PhoneGraphQueryIndex.query(store, scope, key, args("query", "specificWorkTarget")))
        assertEquals(1, result.getValue("total_matches").jsonPrimitive.int)
        val work = result.getValue("query_index").jsonObject
        assertTrue(work.getValue("node_rows_decoded").jsonPrimitive.int <= 128)
        assertEquals(0, work.getValue("edge_rows_decoded").jsonPrimitive.int)
        assertTrue(work.getValue("pages_read").jsonPrimitive.int <= 12)
        assertFalse(result.containsKey("next_cursor"))
    }
}
