package dev.chungjungsoo.gptmobile.data.github

import java.util.Base64
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneRepositoryPriorityPreparationTest {
    private val head = "a".repeat(40)
    private val nextHead = "d".repeat(40)
    private val treeSha = "b".repeat(40)
    private val nextTree = "e".repeat(40)
    private val context = GitHubConversationContext("connection", "owner", "repo", "main", head, "profile", prepareIndex = true)
    private val state = GitHubRepositoryStateStore()
    private var entries = (1..30).map { entry("app/src/main/File%02d.kt".format(it), "%040x".format(it)) }
    private val downloads = mutableListOf<String>()

    private fun entry(path: String, sha: String) = buildJsonObject {
        put("path", path)
        put("sha", sha)
        put("type", "blob")
        put("mode", "100644")
        put("size", 40)
    }

    private suspend fun request(path: String): JsonElement = when {
        "/commits/" in path -> buildJsonObject {
            val revision = path.substringAfterLast('/')
            put("sha", revision)
            put("commit", buildJsonObject { put("tree", buildJsonObject { put("sha", if (revision == nextHead) nextTree else treeSha) }) })
        }
        "/git/trees/" in path -> buildJsonObject {
            put("sha", path.substringAfterLast('/').substringBefore('?'))
            put("truncated", false)
            put("tree", JsonArray(entries))
        }
        "/git/blobs/" in path -> buildJsonObject {
            val sha = path.substringAfterLast('/')
            downloads += sha
            put("sha", sha)
            put("encoding", "base64")
            put("content", Base64.getEncoder().encodeToString("package example\nfun retained() = 1\n".encodeToByteArray()))
        }
        else -> error("Unexpected source request $path")
    }

    private fun session(offline: Boolean = false, task: String = "task") = GitHubRepositorySession(
        "account",
        "connection",
        "conversation",
        task,
        state,
        if (offline) ({ error("Cached preparation invoked network") }) else ::request,
        { _, _ -> error("Source preparation must not mutate GitHub") }
    )

    private fun args(action: String, revision: String = head) = buildJsonObject {
        put("action", action)
        put("ref", "main")
        put("commit_sha", revision)
    }

    @Test fun cachedPhaseDrainsUnparsedBlobsPastMissingPathsWithoutAdvancingNetworkFrontier() = runBlocking {
        session().repositoryMap("owner", "repo", args("status"))
        for (n in 10..20) {
            val sha = "%040x".format(n)
            state.write(
                "account:owner/repo",
                "blob:$sha",
                buildJsonObject {
                    put("sha", sha)
                    put("content", "package cached\nfun retained() = 1\n")
                    put("content_hash", GitHubRepositoryStateStore.digest("package cached\nfun retained() = 1\n"))
                }
            )
        }
        val first = withContext(PhoneRepositoryWarmupBudget(cachedOnly = true) { true }) {
            session(offline = true, task = "new-worker").repositoryMap("owner", "repo", args("index"))
        }
        assertEquals(JsonPrimitive(8), first["parsed_cached_this_batch"])
        assertEquals(JsonPrimitive(0), first["fetched_this_batch"])
        assertEquals(JsonPrimitive(9), first["missing_cached_this_batch"])
        assertEquals(JsonPrimitive(false), first["cached_preparation_complete"])
        assertEquals(JsonPrimitive(8), first["indexed_blobs"])
        assertFalse(first.toString().contains("fun retained"))
        val last = withContext(PhoneRepositoryWarmupBudget(cachedOnly = true) { true }) {
            session(offline = true, task = "restarted-worker").repositoryMap("owner", "repo", args("index"))
        }
        assertEquals(JsonPrimitive(3), last["parsed_cached_this_batch"])
        assertEquals(JsonPrimitive(true), last["cached_preparation_complete"])
        assertEquals(JsonPrimitive(true), last["network_pending"])
        assertEquals(JsonPrimitive(11), last["indexed_blobs"])
        assertTrue(downloads.isEmpty())
        val online = withContext(PhoneRepositoryWarmupBudget { true }) { session().repositoryMap("owner", "repo", args("index")) }
        assertEquals("%040x".format(1), downloads.first())
        assertEquals(JsonPrimitive(8), online["fetched_this_batch"])
        assertEquals(JsonPrimitive(19), online["indexed_blobs"])
    }

    @Test fun headAdvanceReusesUnchangedShardsAndDownloadsOnlyNewBlobIdentities() = runBlocking {
        entries = entries.take(4)
        session().repositoryMap("owner", "repo", args("index"))
        val key = "phone-graph:${PhoneRepositoryGraph.PARSER_VERSION}:kt:${"%040x".format(1)}"
        val retained = state.read("account:owner/repo", key)
        downloads.clear()
        val changed = "f".repeat(40)
        entries = entries.take(3) + entry("app/src/main/Changed.kt", changed)
        val next = withContext(PhoneRepositoryWarmupBudget { true }) { session(task = "next-head").repositoryMap("owner", "repo", args("index", nextHead)) }
        assertEquals(listOf(changed), downloads)
        assertEquals(JsonPrimitive(3), next["reused_this_batch"])
        assertEquals(JsonPrimitive(1), next["fetched_this_batch"])
        assertEquals(JsonPrimitive(4), next["indexed_blobs"])
        assertEquals(JsonPrimitive(true), next.getValue("graph").jsonObject["coverage_complete"])
        assertEquals(retained, state.read("account:owner/repo", key))
    }

    @Test fun focusedPathsTakeTheFirstBatchAndChangedPriorityInvalidatesOldCursors() = runBlocking {
        val old = withContext(PhoneRepositoryWarmupBudget { true }) { session().repositoryMap("owner", "repo", args("index")) }
        val focus = "app/src/main/File30.kt"
        assertTrue(RepositorySourcePriority.prioritize(state, "account", context, listOf(focus)))
        val stale = JsonObject(args("index") + ("index_cursor" to old.getValue("index_cursor")))
        val rejected = runCatching { session().repositoryMap("owner", "repo", stale) }.exceptionOrNull() as GatewayGraphResultException
        assertEquals("PHONE_GRAPH_CURSOR_STALE", rejected.code)
        downloads.clear()
        val next = withContext(PhoneRepositoryWarmupBudget { true }) { session().repositoryMap("owner", "repo", args("index")) }
        assertEquals("%040x".format(30), downloads.first())
        assertEquals(JsonPrimitive(1), next["focused_paths"])
        val tier = (next["priority_tiers"] as JsonArray).first().jsonObject
        assertEquals(JsonPrimitive(1), tier["eligible_files"])
        assertEquals(JsonPrimitive(1), tier["indexed_files"])
    }

    @Test fun cachedParsingYieldsAndNeverPublishesAfterAuthorityChanges() = runBlocking {
        entries = entries.take(1)
        session().repositoryMap("owner", "repo", args("status"))
        state.write("account:owner/repo", "blob:${"%040x".format(1)}", buildJsonObject { put("content", "fun cached() = 1") })
        val failure = runCatching {
            withContext(PhoneRepositoryWarmupBudget(cachedOnly = true) { false }) { session(offline = true).repositoryMap("owner", "repo", args("index")) }
        }.exceptionOrNull()
        assertTrue(failure is PhoneRepositoryWarmupDeferred)
        assertTrue(downloads.isEmpty())
        assertFalse(state.contains("account:owner/repo", "phone-graph:${PhoneRepositoryGraph.PARSER_VERSION}:kt:${"%040x".format(1)}"))
    }

    @Test fun focusedHydrationRestoresEvictedTextWhileReusingItsExistingGraphShard() = runBlocking {
        entries = entries.take(1)
        val path = "app/src/main/File01.kt"
        RepositorySourcePriority.prioritize(state, "account", context, listOf(path))
        session().repositoryMap("owner", "repo", args("index"))
        val sha = "%040x".format(1)
        val key = "phone-graph:${PhoneRepositoryGraph.PARSER_VERSION}:kt:$sha"
        val shard = state.read("account:owner/repo", key)
        state.remove("account:owner/repo", "blob:$sha")
        downloads.clear()
        assertTrue(RepositorySourcePriority.prioritize(state, "account", context, listOf(path), restart = true))
        val cached = withContext(PhoneRepositoryWarmupBudget(cachedOnly = true) { true }) { session(offline = true).repositoryMap("owner", "repo", args("index")) }
        assertEquals(JsonPrimitive(true), cached.getValue("graph").jsonObject["coverage_complete"])
        assertEquals(JsonPrimitive(1), cached["focused_source_missing"])
        assertEquals(JsonPrimitive(true), cached["network_pending"])
        val hydrated = withContext(PhoneRepositoryWarmupBudget { true }) { session().repositoryMap("owner", "repo", args("index")) }
        assertEquals(listOf(sha), downloads)
        assertEquals(JsonPrimitive(0), hydrated["focused_source_missing"])
        assertEquals(shard, state.read("account:owner/repo", key))
    }
}
