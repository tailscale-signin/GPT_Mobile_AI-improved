package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubRankingIndexTest {
    private val sha = "a".repeat(40)
    private fun files() = (0 until 400).map { GitHubContextFile("module$it/Feature.kt", sha, symbols = "unrelated$it") } +
        GitHubContextFile("core/CursorStore.kt", sha, symbols = "resumePagination", documentation = "Resume repository traversal from a saved cursor")

    @Test fun postingsMatchBm25AndScoreOnlyRelevantDocuments() {
        val files = files()
        val index = GitHubRankingIndex()
        index.reconcile(files)
        val queries = listOf("resume pagination cursor", "unrelated12", "inspect core/CursorStore.kt", "nothingmatching")
        for (query in queries) {
            val expected = GitHubHybridRanking.score(query, files)
            val actual = index.score(query)
            for (file in files) assertEquals(expected.getValue(file.path), actual[file.path] ?: 0.0, 0.00000001)
        }
        index.score("resume pagination cursor")
        assertEquals(1, index.scoredFiles)
        assertEquals(files.size, index.changedFiles)
        index.reconcile(files)
        assertEquals(0, index.changedFiles)
    }

    @Test fun changedBlobRemovesOldTermsAndDeletionAdjustsCorpusStatistics() {
        val initial = files()
        val index = GitHubRankingIndex()
        index.reconcile(initial)
        val next = initial.dropLast(1).drop(1) + initial.last().copy(blobSha = "b".repeat(40), symbols = "leaseOwnership", documentation = "Native retirement")
        index.reconcile(next)
        assertEquals(2, index.changedFiles)
        assertTrue(index.score("pagination").isEmpty())
        val expected = GitHubHybridRanking.score("lease ownership unrelated2", next)
        val actual = index.score("lease ownership unrelated2")
        for (file in next) assertEquals(expected.getValue(file.path), actual[file.path] ?: 0.0, 0.00000001)
        assertEquals(next.size, index.size)
    }

    @Test fun storedPostingAndCorpusRoundTripDetectsCorruption() {
        val index = GitHubRankingIndex()
        index.reconcile(files())
        val snapshot = index.snapshot()
        val restored = GitHubRankingIndex.restore(snapshot)
        assertNotNull(restored)
        assertEquals(index.score("cursor"), restored!!.score("cursor"))
        assertEquals(null, GitHubRankingIndex.restore(JsonObject(snapshot + ("document_count" to JsonPrimitive(900)))))
        assertEquals(null, GitHubRankingIndex.restore(JsonObject(snapshot + ("postings" to buildJsonObject {}))))
    }

    @Test fun stalePerBlobFieldsCannotHideChangedMetadata() {
        val source = files().last()
        val stale = GitHubRankingField.metadata(source.symbols, source.documentation)
        val changed = source.copy(symbols = "leaseOwnership", documentation = "native lifetime", rankingFields = stale)
        val index = GitHubRankingIndex()
        index.reconcile(listOf(changed))
        assertTrue(index.score("pagination").isEmpty())
        assertTrue(index.score("lease ownership").getValue(source.path) > 0)
    }

    @Test fun warmQueriesReuseIndexAndRestartRestoresItWithoutRebuildingFields() = runTest {
        val store = GitHubRepositoryStateStore()
        suspend fun query(scope: String, generation: String = "1", files: List<GitHubContextFile> = files()) =
            GitHubPersistedRanking.score(store, scope, sha, generation, "cursor", files, emptySet(), emptySet(), emptySet())
        try {
            val cold = query("account-a:repository")
            assertEquals(JsonPrimitive(files().size), cold.second["changed_documents"])
            val warm = query("account-a:repository")
            assertEquals(JsonPrimitive(true), warm.second["memory_reused"])
            assertEquals(JsonPrimitive(0), warm.second["changed_documents"])
            assertEquals(cold.first, warm.first)
            GitHubPersistedRanking.clear()
            val restarted = query("account-a:repository")
            assertEquals(JsonPrimitive(true), restarted.second["disk_restored"])
            assertEquals(JsonPrimitive(0), restarted.second["changed_documents"])
            assertEquals(cold.first, restarted.first)
            val hydrated = query("account-a:repository", files = files().map { if (it.path == "core/CursorStore.kt") it.copy(documentation = "freshly hydrated lease ownership", symbols = "leases") else it })
            assertEquals(JsonPrimitive(false), hydrated.second["memory_reused"])
            assertEquals(JsonPrimitive(1), hydrated.second["changed_documents"])
            val other = query("account-b:repository", files = listOf(GitHubContextFile("isolated.kt", sha)))
            assertFalse(other.first.containsKey("core/CursorStore.kt"))
            assertEquals(JsonPrimitive(false), other.second["disk_restored"])
            val updated = query("account-a:repository", "2", files().dropLast(1))
            assertTrue(updated.first.isEmpty())
            assertEquals(JsonPrimitive(1), updated.second["changed_documents"])
        } finally {
            GitHubPersistedRanking.clear()
        }
    }

    @Test fun vocabularyCapacityFallsBackWithoutLosingRelevantFiles() = runTest {
        val store = GitHubRepositoryStateStore()
        val files = (0 until 400).map { file ->
            GitHubContextFile("part$file/File.kt", sha, symbols = "sentinel$file " + (0 until 500).joinToString(" ") { "v${file}term$it" })
        }
        try {
            val result = GitHubPersistedRanking.score(store, "bounded", sha, "1", "sentinel399", files, emptySet(), emptySet(), emptySet())
            assertEquals(JsonPrimitive("INDEX_VOCABULARY_CAPACITY"), result.second["fallback"])
            assertTrue(result.first.getValue(files.last().path) > 0)
        } finally {
            GitHubPersistedRanking.clear()
        }
    }

    @Test fun removingEveryIndexedFileClearsScoringReceiptBeforeWarmReuse() = runTest {
        val store = GitHubRepositoryStateStore()
        val source = listOf(GitHubContextFile("Cursor.kt", sha, symbols = "pagination"))
        suspend fun query(files: List<GitHubContextFile>) =
            GitHubPersistedRanking.score(store, "removed-corpus", sha, "1", "pagination", files, emptySet(), emptySet(), emptySet())
        try {
            val populated = query(source)
            assertTrue(populated.first.getValue(source.single().path) > 0)
            assertEquals(JsonPrimitive(1), populated.second["scored_documents"])
            repeat(2) {
                val removed = query(emptyList())
                assertTrue(removed.first.isEmpty())
                assertEquals(JsonPrimitive(0), removed.second["corpus_documents"])
                assertEquals(JsonPrimitive(0), removed.second["scored_documents"])
                assertEquals(JsonPrimitive(it == 1), removed.second["memory_reused"])
            }
            val restored = query(source)
            assertEquals(populated.first, restored.first)
            assertEquals(JsonPrimitive(1), restored.second["scored_documents"])
        } finally {
            GitHubPersistedRanking.clear()
        }
    }

    @Test fun interruptedUpdateCannotReuseThePreviousCorpusIdentity() = runTest {
        val store = GitHubRepositoryStateStore()
        val original = listOf(GitHubContextFile("First.kt", sha, symbols = "alpha"), GitHubContextFile("Second.kt", sha, symbols = "gamma"))
        suspend fun query(files: List<GitHubContextFile>, revision: String, check: () -> Unit = {}) =
            GitHubPersistedRanking.score(store, "cancelled-update", revision, revision, "alpha", files, emptySet(), emptySet(), emptySet(), check)
        try {
            val before = query(original, "a")
            var checks = 0
            val update = runCatching {
                query(original.map { it.copy(blobSha = "b".repeat(40), symbols = "beta") }, "b") {
                    if (++checks == 3) throw kotlinx.coroutines.CancellationException("revoked")
                }
            }
            assertTrue(update.exceptionOrNull() is kotlinx.coroutines.CancellationException)
            val restored = query(original, "a")
            assertEquals(before.first, restored.first)
            assertEquals(JsonPrimitive(false), restored.second["memory_reused"])
        } finally {
            GitHubPersistedRanking.clear()
        }
    }
}
