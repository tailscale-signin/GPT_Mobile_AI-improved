package dev.chungjungsoo.gptmobile.data.github

import java.util.Base64
import java.util.Collections
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSearchOrderTest {
    private val head = "a".repeat(40)
    private val tree = "b".repeat(40)
    private val target = "app/src/main/kotlin/Zulu.kt"
    private val paths = (1..450).map { "docs/evidence/%03d.txt".format(it) } + (1..30).map { "app/src/main/kotlin/File%02d.kt".format(it) } + target + "app/src/test/kotlin/ZuluTest.kt"

    private fun sha(path: String) = "%040x".format(paths.indexOf(path) + 1)
    private fun row(path: String) = buildJsonObject { put("path", path) }

    private fun session(store: GitHubRepositoryStateStore, reads: MutableList<String>, hints: () -> JsonElement) = GitHubRepositorySession(
        "account",
        "connection",
        "chat",
        "task",
        store,
        { path ->
            reads += path
            when {
                path.startsWith("/search/code") -> hints()
                "/commits/" in path -> buildJsonObject {
                    put("sha", head)
                    put("commit", buildJsonObject { put("tree", buildJsonObject { put("sha", tree) }) })
                }
                "/git/trees/" in path -> buildJsonObject {
                    put("truncated", false)
                    put(
                        "tree",
                        JsonArray(
                            paths.map { name ->
                                buildJsonObject {
                                    put("path", name)
                                    put("sha", sha(name))
                                    put("type", "blob")
                                    put("size", 20)
                                }
                            }
                        )
                    )
                }
                "/git/blobs/" in path -> buildJsonObject {
                    put("encoding", "base64")
                    put("content", Base64.getEncoder().encodeToString((if (path.endsWith(sha(target))) "val code = NEEDLE_CODE" else "val other = 1").toByteArray()))
                }
                else -> error("Unexpected request $path")
            }
        },
        { _, _ -> error("Search must never mutate") }
    )

    private val query = buildJsonObject {
        put("commit_sha", head)
        put("mode", "literal")
        put("query", "NEEDLE_CODE")
        put("max_new_blobs", 4)
    }

    @Test fun aHintedFileIsReadOnTheFirstPageAndStillVerifiedInThePinnedSource() = runBlocking {
        // Files are read in parallel, so a plain list could lose entries.
        val reads = Collections.synchronizedList(mutableListOf<String>())
        val client = session(GitHubRepositoryStateStore(), reads) { Json.parseToJsonElement("""{"items":[{"path":"$target"},{"path":"deleted/Gone.kt"}]}""") }
        val first = client.execute("search_repository", "owner", "repo", query).jsonObject
        assertEquals(JsonPrimitive(target), first.getValue("items").jsonArray.single().jsonObject["path"])
        assertEquals(JsonPrimitive(paths.size), first["total_candidate_files"])
        assertEquals("A hint never counts as coverage", JsonPrimitive(false), first["complete"])
        assertTrue(reads.single { it.startsWith("/search/code") }.contains("%22NEEDLE_CODE%22+repo%3Aowner%2Frepo"))

        // Every later page keeps the saved order and asks for no new hint, so no file is skipped or read twice.
        val seen = mutableListOf<Int>()
        var page = first
        repeat(200) {
            seen += (page.getValue("interval_start") as JsonPrimitive).content.toInt()
            if (page["has_more"] != JsonPrimitive(true)) return@repeat
            page = client.execute("search_repository", "owner", "repo", page.getValue("continuation").jsonObject).jsonObject
        }
        assertEquals(JsonPrimitive(true), page["complete"])
        assertEquals(1, reads.count { it.startsWith("/search/code") })
        assertEquals(paths.size, reads.count { "/git/blobs/" in it })
        assertEquals(seen.distinct().sorted(), seen.distinct())
    }

    @Test fun withoutAHintTheAppsOwnSourceIsReadBeforeDocuments() = runBlocking {
        val reads = Collections.synchronizedList(mutableListOf<String>())
        val first = session(GitHubRepositoryStateStore(), reads) { throw java.io.IOException("Code search allowance used up") }
            .execute("search_repository", "owner", "repo", JsonObject(query + ("max_new_blobs" to JsonPrimitive(31)))).jsonObject
        assertEquals(JsonPrimitive(target), first.getValue("items").jsonArray.single().jsonObject["path"])
        val source = paths.filter { it.startsWith("app/src/main/") }.map(::sha).toSet()
        assertEquals(source, reads.filter { "/git/blobs/" in it }.map { it.substringAfterLast('/').take(40) }.toSet())
    }

    @Test fun orderPutsHintsThenSourceThenTestsAndDocumentsThenGeneratedFiles() {
        val rows = listOf("docs/a.md", "vendor/lib.kt", "app/src/test/kotlin/ATest.kt", "app/src/main/kotlin/B.kt", "app/src/main/kotlin/A.kt", "zeta/Hinted.txt").map(::row)
        assertEquals(
            listOf("zeta/Hinted.txt", "app/src/main/kotlin/A.kt", "app/src/main/kotlin/B.kt", "app/src/test/kotlin/ATest.kt", "docs/a.md", "vendor/lib.kt").map(::JsonPrimitive),
            GitHubSearchOrder.sort(rows, "literal", setOf("zeta/Hinted.txt")).map { it["path"] }
        )
        assertEquals(rows.map { it.getValue("path").toString() }.sorted(), GitHubSearchOrder.sort(rows, "paths", emptySet()).map { it.getValue("path").toString() })
    }

    @Test fun onlyLargeLiteralSearchesAskForHints() {
        fun hint(mode: String = "literal", text: String = "needle", fuzzy: Boolean = false, files: Int = 15_165) = GitHubSearchOrder.hintPath("owner", "repo", mode, text, fuzzy, files)
        assertEquals("/search/code?q=%22needle%22+repo%3Aowner%2Frepo+fork%3Atrue&per_page=100", hint())
        for (skipped in listOf(hint(mode = "paths"), hint(mode = "patterns"), hint(fuzzy = true), hint(files = 399), hint(text = "ab"), hint(text = "{}();"))) assertNull(skipped)
        // A quote cannot end the phrase and add a qualifier for another repository.
        assertFalse(requireNotNull(hint(text = "a\" repo:other/private \"b")).contains("%22+repo%3Aother"))
        assertEquals(emptyList<String>(), GitHubSearchOrder.hintedPaths(JsonPrimitive("unexpected")))
    }

    @Test fun aSearchReadsSourceNamedAfterTheQueryBeforeReadmeAndBuildFiles() {
        val rows = listOf("README.md", "build.gradle.kts", "app/src/main/kotlin/Account.kt", "app/src/main/kotlin/chat/Room.kt", "app/src/main/kotlin/ChatFailure.kt").map(::row)
        assertEquals(
            listOf("app/src/main/kotlin/ChatFailure.kt", "app/src/main/kotlin/chat/Room.kt", "app/src/main/kotlin/Account.kt"),
            GitHubSearchOrder.sort(rows, "literal", emptySet(), "CHAT_FAILED").take(3).map { (it.getValue("path") as JsonPrimitive).content }
        )
    }
}
