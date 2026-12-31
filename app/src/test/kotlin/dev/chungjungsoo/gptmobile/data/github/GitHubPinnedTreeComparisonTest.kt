package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AcceptedIntelligenceEffortScope
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubPaginationBoundary
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubPinnedTreeComparisonTest {
    private val base = "73e24d7aa4f9358f2b6db43f1078c391c955ed39"
    private val head = "4263626f7770f9d18bad8aa26762f1bd4316f3aa"
    private val left = "a".repeat(40)
    private val right = "b".repeat(40)
    private val root = "/repos/owner/repo"
    private val args = buildJsonObject {
        put("base", base)
        put("commit_sha", head)
        put("include_patches", true)
    }
    private fun id(index: Int) = index.toString(16).padStart(40, '0')
    private fun entry(path: String, sha: String, mode: String = "100644") = buildJsonObject {
        put("path", path)
        put("sha", sha)
        put("mode", mode)
        put(
            "type",
            if (mode == "040000") {
                "tree"
            } else if (mode == "160000") {
                "commit"
            } else {
                "blob"
            }
        )
    }
    private fun tree(sha: String, rows: List<JsonObject>, truncated: Boolean = false) = buildJsonObject {
        put("sha", sha)
        put("tree", JsonArray(rows))
        put("truncated", truncated)
    }
    private fun commit(sha: String, tree: String) = buildJsonObject {
        put("sha", sha)
        put("tree", buildJsonObject { put("sha", tree) })
    }

    private fun session(enabled: Boolean = true, store: GitHubRepositoryStateStore = GitHubRepositoryStateStore(), task: String = "task", fetch: suspend (String) -> JsonElement): GitHubRepositorySession = GitHubRepositorySession(
        "account",
        "connection",
        "conversation",
        task,
        store,
        request = { path ->
            when (path) {
                "$root/git/commits/$base" -> commit(base, left)
                "$root/git/commits/$head" -> commit(head, right)
                "$root/commits/$head" -> if (enabled) error("Patch-bearing commit endpoint requested") else JsonObject(commit(head, right) + ("commit" to commit(head, right)))
                else -> fetch(path)
            }
        },
        commit = { _, _ -> error("A comparison must never write") },
        adaptiveReview = enabled
    )

    @Test fun shaInRefReusesTheSameCompletedTreeWithoutASecondRecursiveOrPatchRead() = runTest {
        val requests = mutableListOf<String>()
        val client = session { path ->
            requests += path
            when (path) {
                "$root/git/trees/$left?recursive=1" -> throw GitHubResponseTooLarge()
                "$root/git/trees/$left" -> tree(left, emptyList())
                "$root/git/trees/$right" -> tree(right, (1..3).map { entry("File$it.kt", id(it)) })
                else -> error("Unexpected target or patch request: $path")
            }
        }
        val first = client.execute("changed_since", "owner", "repo", args).jsonObject
        val alias = JsonObject(args - "commit_sha" + ("ref" to JsonPrimitive(head.uppercase())))
        val second = client.execute("changed_since", "owner", "repo", alias).jsonObject
        assertEquals(JsonPrimitive("PINNED_TREE_PAIR"), second["comparison_method"])
        assertEquals(JsonPrimitive(3), second["files_total"])
        assertEquals(first, second)
        assertEquals(3, requests.size)
        val conflict = JsonObject(args + ("ref" to JsonPrimitive(id(5))))
        val failure = runCatching { client.execute("changed_since", "owner", "repo", conflict) }.exceptionOrNull()
        assertEquals("EVIDENCE_REVISION_MISMATCH", (failure as? GitHubReadValidation)?.code)
        assertEquals(3, requests.size)
    }

    @Test fun aSmallComparisonWithoutPatchesStillNamesItsChangedLines() = runTest {
        var comparisons = 0
        fun client(compare: () -> JsonElement) = session { path ->
            when (path) {
                "$root/git/trees/$left?recursive=1" -> tree(left, listOf(entry("A.kt", id(1)), entry("B.kt", id(2))))
                "$root/git/trees/$right?recursive=1" -> tree(right, listOf(entry("A.kt", id(3)), entry("B.kt", id(4))))
                "$root/compare/$base...$head?per_page=1&page=1" -> {
                    comparisons++
                    compare()
                }
                else -> error(path)
            }
        }
        val request = JsonObject(args + ("include_patches" to JsonPrimitive(false)))
        val located = client {
            kotlinx.serialization.json.Json.parseToJsonElement("""{"files":[{"filename":"A.kt","sha":"${id(3)}","patch":"@@ -40,2 +41,3 @@ fun a() {\n private line"},{"filename":"B.kt","sha":"${id(9)}","patch":"@@ -1 +1 @@"}]}""")
        }.execute("changed_since", "owner", "repo", request).jsonObject
        val files = located.getValue("files").jsonArray.map { it.jsonObject }
        assertEquals(JsonPrimitive("@@ -40,2 +41,3 @@"), files[0]["hunk_headers"])
        assertFalse("A different blob has other lines", "hunk_headers" in files[1])
        assertFalse(located.toString().contains("private line"))
        assertFalse("patch_state" in files[0])

        assertFalse("locations_unavailable_reason" in located)

        // The ranges are optional. Without them the file list is still complete, and the reason is recorded.
        for ((failure, reason) in listOf(GitHubResponseTooLarge() to "GITHUB_RESPONSE_TOO_LARGE", java.io.IOException("offline") to "LOCATION_REQUEST_FAILED")) {
            val plain = client { throw failure }.execute("changed_since", "owner", "repo", request).jsonObject
            assertEquals(JsonPrimitive(2), plain["files_total"])
            assertFalse("patches_unavailable_reason" in plain)
            assertEquals(JsonPrimitive(reason), plain["locations_unavailable_reason"])
            assertTrue(plain.getValue("files").jsonArray.none { "hunk_headers" in it.jsonObject })
        }
        assertEquals(3, comparisons)
    }

    // The review of 5143bb5d..654d0de2 read 48 header lines per file: its 42 files hold 8 MB, its diff 139 KB.
    @Test fun largeFilesWithSmallChangesStillNameTheirChangedLines() = runTest {
        fun sized(sha: String) = JsonObject(entry("Large.kt", sha) + ("size" to JsonPrimitive(GITHUB_INSPECTION_BYTES)))
        val client = session { path ->
            when (path) {
                "$root/git/trees/$left?recursive=1" -> tree(left, listOf(sized(id(1))))
                "$root/git/trees/$right?recursive=1" -> tree(right, listOf(sized(id(2))))
                "$root/compare/$base...$head?per_page=1&page=1" ->
                    kotlinx.serialization.json.Json.parseToJsonElement("""{"files":[{"filename":"Large.kt","sha":"${id(2)}","patch":"@@ -4900,2 +4901,3 @@"}]}""")
                else -> error(path)
            }
        }
        val located = client.execute("changed_since", "owner", "repo", JsonObject(args + ("include_patches" to JsonPrimitive(false)))).jsonObject
        assertEquals(JsonPrimitive("@@ -4900,2 +4901,3 @@"), located.getValue("files").jsonArray.single().jsonObject["hunk_headers"])
        // Full patches keep the size check, because their text is part of the result.
        val patches = client.execute("changed_since", "owner", "repo", args).jsonObject
        assertEquals(JsonPrimitive("PATCH_SIZE_ESTIMATE"), patches["patches_unavailable_reason"])
    }

    @Test fun oversizedPatchKeepsThePinnedInventoryAndDoesNotRetryOnAnotherPage() = runTest {
        var attempts = 0
        val client = session { path ->
            when (path) {
                "$root/git/trees/$left?recursive=1" -> tree(left, emptyList())
                "$root/git/trees/$right?recursive=1" -> tree(right, listOf(entry("A.kt", id(1)), entry("B.kt", id(2))))
                "$root/compare/$base...$head?per_page=1&page=1" -> {
                    attempts++
                    throw GitHubResponseTooLarge()
                }
                else -> error(path)
            }
        }
        val first = client.execute("changed_since", "owner", "repo", JsonObject(args + ("per_page" to JsonPrimitive(1)))).jsonObject
        val second = client.execute("changed_since", "owner", "repo", first.getValue("continuation").jsonObject).jsonObject
        assertEquals(1, attempts)
        assertEquals(JsonPrimitive(base), second["base_sha"])
        assertEquals(JsonPrimitive(head), second["head_sha"])
        assertEquals(JsonPrimitive(2), second["files_total"])
        assertEquals(JsonPrimitive("GITHUB_RESPONSE_TOO_LARGE"), second["patches_unavailable_reason"])
        assertEquals(JsonPrimitive(true), second["tree_complete"])
        assertEquals(JsonPrimitive("UNAVAILABLE"), second.getValue("files").jsonArray.single().jsonObject["patch_state"])
    }

    @Test fun adjacentTasksSkipOnlyTheFailedBulkPatchAndStillPinBothRevisions() = runTest {
        val store = GitHubRepositoryStateStore()
        var attempts = 0
        suspend fun run(task: String, memory: GitHubRepositoryStateStore): JsonObject {
            val session = session(store = memory, task = task) { path ->
                when (path) {
                    "$root/git/trees/$left?recursive=1" -> tree(left, emptyList())
                    "$root/git/trees/$right?recursive=1" -> tree(right, listOf(entry("A.kt", id(1))))
                    "$root/compare/$base...$head?per_page=1&page=1" -> {
                        attempts++
                        throw GitHubResponseTooLarge()
                    }
                    else -> error(path)
                }
            }
            return session.execute("changed_since", "owner", "repo", args).jsonObject
        }
        assertEquals(JsonPrimitive("GITHUB_RESPONSE_TOO_LARGE"), run("first", store)["patches_unavailable_reason"])
        val second = run("second", store)
        assertEquals(1, attempts)
        assertEquals(JsonPrimitive("PRIOR_PATCH_SIZE_REJECTION"), second["patches_unavailable_reason"])
        assertEquals(JsonPrimitive(1), second["files_total"])
        assertEquals(JsonPrimitive(base), second["base_sha"])
        assertEquals(JsonPrimitive(head), second["head_sha"])
        assertEquals(JsonPrimitive("UNAVAILABLE"), second.getValue("files").jsonArray.single().jsonObject["patch_state"])
        run("separate", GitHubRepositoryStateStore())
        assertEquals(2, attempts)
    }

    @Test fun bulkRejectionIsTemporaryAndScopedToAnExactPairAndPrincipal() {
        var nanos = 1L
        val policy = GitHubComparisonRefusals { nanos }
        fun key(account: String = "a", connection: String = "c", conversation: String = "chat", repo: String = "Owner/Repo", from: String = base, to: String = head) =
            policy.identity(account, connection, conversation, repo, from, to)
        policy.rejected(key())
        assertTrue(policy.recentlyRejected(key(repo = "owner/repo")))
        for (other in listOf(key(account = ""), key(account = "b"), key(connection = "d"), key(conversation = "different"), key(repo = "other/repo"), key(from = left), key(to = right))) {
            assertFalse(policy.recentlyRejected(other))
        }
        nanos += GitHubComparisonRefusals.TTL_NANOS
        assertFalse(policy.recentlyRejected(key()))
        policy.rejected(key())
        nanos = 0
        assertFalse(policy.recentlyRejected(key()))
    }

    @Test fun patchPreflightDifferentiatesTheFileCeilingFromEstimatedBytes() = runTest {
        for ((count, bytes, reason) in listOf(Triple(301, 1L, "COMPARE_FILE_LIMIT"), Triple(2, 2097152L, "PATCH_SIZE_ESTIMATE"), Triple(1, Long.MAX_VALUE, "PATCH_SIZE_ESTIMATE"))) {
            val session = session { path ->
                when (path) {
                    "$root/git/trees/$left?recursive=1" -> tree(left, emptyList())
                    "$root/git/trees/$right?recursive=1" -> tree(right, (1..count).map { JsonObject(entry("$it.kt", id(it)) + ("size" to JsonPrimitive(bytes))) })
                    else -> error("Unbounded compare requested despite known risk, $path")
                }
            }
            val result = session.execute("changed_since", "owner", "repo", args).jsonObject
            assertEquals(JsonPrimitive(reason), result["patches_unavailable_reason"])
            assertEquals(JsonPrimitive(count), result["files_total"])
            assertEquals(JsonPrimitive(true), result["tree_complete"])
        }
        val sample = mapOf("one" to buildJsonObject { put("size", GITHUB_INSPECTION_BYTES - 1) })
        assertEquals(null, GitHubComparisonPreflight.bulkPatchRisk(listOf("one"), sample, emptyMap()))
        assertEquals(null, GitHubComparisonPreflight.bulkPatchRisk((1..300).map { it.toString() }, emptyMap(), emptyMap()))
    }

    @Test fun pairedWalkSkipsUnchangedSubtreesAndResumesBeforeAnyLargeRequest() = runTest {
        for (effort in IntelligenceEffort.entries.take(6)) {
            withContext(AcceptedIntelligenceEffortScope(effort)) {
                resumePairedWalk()
            }
        }
    }

    private suspend fun resumePairedWalk() {
        val requests = mutableListOf<String>()
        val client = session { path ->
            requests += path
            when (path) {
                "$root/git/trees/$left?recursive=1" -> throw GitHubResponseTooLarge()
                "$root/git/trees/$left", "$root/git/trees/$right" -> {
                    val old = path.endsWith(left)
                    val folders = (1..5).map { entry("folder$it", id(it + if (old) 0 else 10), "040000") }
                    tree(if (old) left else right, folders + entry("skip", id(90), "040000"))
                }
                else -> {
                    val sha = path.substringAfterLast('/')
                    require(sha in (1..5).flatMap { listOf(id(it), id(it + 10)) })
                    tree(sha, listOf(entry("script", id(80), if (sha in (1..5).map(::id)) "100644" else "100755")))
                }
            }
        }
        val tool = "github_context_inspect__connection"
        val pagination = GitHubPaginationBoundary()
        suspend fun observe(request: JsonObject): JsonObject {
            val native = requireNotNull(GitHubOperationTool.nativeArguments(tool, request))
            val token = pagination.preparePage("github_context", native)
            val body = client.execute(native.getValue("action").jsonPrimitive.content, "owner", "repo", native).jsonObject
            val page = pagination.assessPage("github_context", native, body, token.observation)
            assertEquals(null, page.errorCode)
            return page.data
        }
        val initial = buildJsonObject {
            put("action", "changes")
            put("base_sha", base)
            put("ref", head)
            put("include_patches", true)
        }
        val first = observe(initial)
        assertEquals(JsonPrimitive("IN_PROGRESS"), first.getValue("tree_walk").jsonObject["status"])
        assertEquals(JsonPrimitive(false), first["file_inventory_complete"])
        assertEquals(JsonPrimitive(3), first["files_observed"])
        assertTrue(first.getValue("files").jsonArray.isEmpty())
        assertEquals(listOf("folder1/script", "folder2/script", "folder3/script"), first.getValue("files_confirmed").jsonArray.map { it.jsonObject.getValue("filename").jsonPrimitive.content })
        assertTrue("resume" in first)
        assertFalse("files_total" in first)
        assertFalse("has_more" in first)
        assertFalse("continuation" in first)
        val pair = GitHubAdaptiveReview.PairScope("owner/repo", "task", "connection", base, head)
        fun receipt(request: JsonObject, body: JsonObject) = buildJsonObject {
            put("repository", pair.repository)
            put("binding", "task")
            put("tool", tool)
            put("trusted", true)
            put("dispatched", true)
            put("success", true)
            put("arguments", request)
            put("result", body)
        }
        val started = receipt(initial, first)
        val advance = requireNotNull(GitHubAdaptiveReview.advance(pair, listOf(started)))
        assertEquals(tool, advance.tool)
        assertEquals(JsonPrimitive(head), advance.arguments["commit_sha"])
        assertEquals(JsonPrimitive(false), advance.arguments["include_patches"])
        assertEquals(JsonPrimitive(true), advance.arguments["verify_live"])
        val next = observe(advance.arguments)
        assertEquals(JsonPrimitive(true), next.getValue("pagination_progress").jsonObject["complete"])
        assertEquals(null, GitHubAdaptiveReview.advance(pair, listOf(started, receipt(advance.arguments, next))))
        assertEquals(JsonPrimitive("COMPLETE"), next.getValue("tree_walk").jsonObject["status"])
        assertEquals(JsonPrimitive(5), next["files_total"])
        assertFalse("files_confirmed" in next || "resume" in next)
        assertTrue(next.getValue("files").jsonArray.all { it.jsonObject["previous_mode"] == JsonPrimitive("100644") && it.jsonObject["mode"] == JsonPrimitive("100755") })
        assertEquals(13, requests.size)
        assertEquals(requests.distinct(), requests)
    }

    @Test fun interruptedComparisonRetainsFinishedPairsAndRetriesOnlyTheUnfinishedDirectory() = runTest {
        val requests = mutableListOf<String>()
        val timeout = java.net.SocketTimeoutException("interrupted directory")
        val client = session { path ->
            requests += path
            when (path) {
                "$root/git/trees/$left?recursive=1" -> throw GitHubResponseTooLarge()
                "$root/git/trees/$left" -> tree(left, listOf(entry("src", id(1), "040000"), entry("gone", id(8))))
                "$root/git/trees/$right" -> tree(right, listOf(entry("src", id(2), "040000"), entry("new", id(9))))
                "$root/git/trees/${id(1)}" -> tree(id(1), listOf(entry("file", id(3))))
                "$root/git/trees/${id(2)}" -> {
                    if (requests.count { it == path } == 1) throw timeout
                    tree(id(2), listOf(entry("file", id(4))))
                }
                else -> error(path)
            }
        }
        assertEquals(timeout, runCatching { client.execute("changed_since", "owner", "repo", args) }.exceptionOrNull())
        val resumed = client.execute("changed_since", "owner", "repo", args).jsonObject
        assertEquals(JsonPrimitive(true), resumed["tree_complete"])
        assertEquals(JsonPrimitive(3), resumed["files_total"])
        assertEquals(listOf("gone", "new", "src/file").map(::JsonPrimitive), resumed.getValue("files").jsonArray.map { it.jsonObject["filename"] })
        assertEquals(1, requests.count { it.endsWith("?recursive=1") })
        assertEquals(1, requests.count { it.endsWith(left) })
        assertEquals(1, requests.count { it.endsWith(right) })
        assertEquals(2, requests.count { it.endsWith(id(1)) })
        assertEquals(2, requests.count { it.endsWith(id(2)) })
    }

    @Test fun interruptedWalkSavesOnlyUnderContinuingAuthorityAndPreservesTheReadLimit() = runTest {
        for (failure in listOf(GitHubReadRequestBudgetExceeded(), GitHubRetryAllowanceExhausted("deleted"), kotlinx.coroutines.CancellationException())) {
            var saved: JsonObject? = null
            val checkpoint = GitHubPinnedTreeComparison.Checkpoints("task", { null }, { _, body -> saved = body }, {})
            val error = runCatching {
                GitHubPinnedTreeComparison.collect(checkpoint, root, base, head, left, right, { false }) { sha ->
                    when (sha) {
                        left -> tree(left, emptyList())
                        right -> tree(right, listOf(entry("new", id(1)), entry("folder", id(2), "040000")))
                        else -> throw failure
                    }
                }
            }.exceptionOrNull()
            assertEquals(failure, error)
            if (failure is GitHubReadRequestBudgetExceeded) {
                val body = requireNotNull(saved).getValue("body").jsonObject
                assertEquals(JsonPrimitive(1), body["compared"])
                assertEquals(JsonPrimitive("new"), body.getValue("files").jsonArray.single().jsonObject["filename"])
                assertEquals(JsonPrimitive("folder"), body.getValue("pending").jsonArray.single().jsonObject["path"])
            } else {
                assertEquals(null, saved)
            }
        }
    }

    @Test fun truncatedMalformedAndOversizedDirectoriesCannotProveAbsence() = runTest {
        for (kind in listOf("truncated", "oversized", "traversal", "duplicate", "unknown-mode", "wrong-hash")) {
            val client = session { path ->
                when (path) {
                    "$root/git/trees/$left?recursive=1" -> throw GitHubResponseTooLarge()
                    "$root/git/trees/$left" -> tree(left, listOf(entry("A", id(10))))
                    "$root/git/trees/$right" -> when (kind) {
                        "oversized" -> throw GitHubResponseTooLarge()
                        "truncated" -> tree(right, emptyList(), truncated = true)
                        "traversal" -> tree(right, listOf(entry("../file", id(1))))
                        "duplicate" -> tree(right, listOf(entry("B", id(2)), entry("B", id(3))))
                        "unknown-mode" -> tree(right, listOf(entry("B", id(4), "123456")))
                        else -> tree(right, listOf(entry("B", "bad")))
                    }
                    else -> error(path)
                }
            }
            val result = client.execute("changed_since", "owner", "repo", args).jsonObject
            assertEquals(JsonPrimitive("BLOCKED"), result.getValue("tree_walk").jsonObject["status"])
            assertEquals(JsonPrimitive(false), result["tree_complete"])
            assertTrue(result.getValue("files").jsonArray.isEmpty())
        }
    }

    @Test fun aDifferentTreeIdentityCannotSupplyTheRequestedPair() = runTest {
        val client = session { path ->
            if (path.contains("?recursive=")) throw GitHubResponseTooLarge()
            tree(id(99), emptyList())
        }
        val failure = runCatching { client.execute("changed_since", "owner", "repo", args) }.exceptionOrNull()
        assertEquals("EVIDENCE_REVISION_MISMATCH", (failure as? GitHubReadValidation)?.code)
    }

    @Test fun directoryReplacedByASubmoduleRetainsBothSidesAndVerifiesPagination() = runTest {
        val client = session { path ->
            when (path) {
                "$root/git/trees/$left?recursive=1" -> throw GitHubResponseTooLarge()
                "$root/git/trees/$left" -> tree(left, listOf(entry("src", id(11), "040000")))
                "$root/git/trees/$right" -> tree(right, listOf(entry("src", id(12), "160000")))
                "$root/git/trees/${id(11)}" -> tree(id(11), listOf(entry("file", id(13), "120000")))
                else -> error(path)
            }
        }
        val request = JsonObject(args + ("per_page" to JsonPrimitive(1)))
        val first = client.execute("changed_since", "owner", "repo", request).jsonObject
        assertEquals(JsonPrimitive(2), first["files_total"])
        val added = first.getValue("files").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("commit"), added["type"])
        assertEquals(JsonPrimitive("added"), added["status"])
        val next = client.execute("changed_since", "owner", "repo", first.getValue("continuation").jsonObject).jsonObject
        val removed = next.getValue("files").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("removed"), removed["status"])
        assertEquals(JsonPrimitive("120000"), removed["previous_mode"])
        assertEquals(JsonPrimitive("src/file"), removed["filename"])
        assertEquals(JsonPrimitive(id(13)), removed["previous_sha"])
        assertEquals(JsonPrimitive(false), next["has_more"])
    }

    @Test fun aDifferentMergeBaseCannotProvidePatchEvidence() = runTest {
        val client = session { path ->
            when (path) {
                "$root/git/trees/$left?recursive=1" -> tree(left, listOf(entry("A", id(3))))
                "$root/git/trees/$right?recursive=1" -> tree(right, listOf(entry("A", id(4))))
                "$root/compare/$base...$head?per_page=1&page=1" -> buildJsonObject {
                    put("merge_base_commit", buildJsonObject { put("sha", id(55)) })
                    put(
                        "files",
                        JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("filename", "A")
                                    put("patch", "wrong baseline")
                                }
                            )
                        )
                    )
                }
                else -> error(path)
            }
        }
        val result = client.execute("changed_since", "owner", "repo", args).jsonObject
        assertEquals(JsonPrimitive("DIFFERENT_MERGE_BASE"), result["patches_unavailable_reason"])
        assertEquals(JsonPrimitive("UNAVAILABLE"), result.getValue("files").jsonArray.single().jsonObject["patch_state"])
        assertFalse(result.toString().contains("wrong baseline"))
    }

    @Test fun featureOffPropagatesTheOriginalPatchLimit() = runTest {
        val client = session(enabled = false) { path ->
            when {
                left in path -> tree(left, emptyList())
                right in path -> tree(right, listOf(entry("A", id(10))))
                "/compare/" in path -> throw GitHubResponseTooLarge()
                else -> error(path)
            }
        }
        assertTrue(runCatching { client.execute("changed_since", "owner", "repo", args) }.exceptionOrNull() is GitHubResponseTooLarge)
    }
}
