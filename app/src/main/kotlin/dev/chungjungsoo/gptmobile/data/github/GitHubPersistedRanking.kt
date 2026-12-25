package dev.chungjungsoo.gptmobile.data.github

import java.util.WeakHashMap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Account/repository-scoped encrypted persistence; never an authorization cache.
 * Callers must complete the session's current access/identity checks first. */
internal object GitHubPersistedRanking {
    private const val KEY = "source-symbols:ranking-v1:corpus"
    private const val MAX_MEMORY = 24L * 1024 * 1024
    private const val MAX_PERSISTED = 6 * 1024 * 1024
    private data class Slot(val mutex: Mutex = Mutex(), @Volatile var identity: String? = null, @Volatile var index: GitHubRankingIndex? = null)
    private val stores = WeakHashMap<GitHubRepositoryStateStore, LinkedHashMap<String, Slot>>()

    private fun slot(store: GitHubRepositoryStateStore, scope: String): Slot = synchronized(stores) {
        val scopes = stores.getOrPut(store) { LinkedHashMap(4, 0.75f, true) }
        scopes.getOrPut(scope) { Slot() }.also {
            while (scopes.size > 4) scopes.remove(scopes.keys.first())
        }
    }

    fun clear() = synchronized(stores) { stores.clear() }

    suspend fun score(
        store: GitHubRepositoryStateStore,
        scope: String,
        revision: String,
        generation: String,
        query: String,
        files: Collection<GitHubContextFile>,
        featurePaths: Set<String>,
        featureEntries: Set<String>,
        featureTests: Set<String>,
        checkCurrent: () -> Unit = {}
    ): Pair<Map<String, Double>, JsonObject> {
        val selected = slot(store, scope)
        return selected.mutex.withLock {
            val context = currentCoroutineContext()
            context.ensureActive()
            checkCurrent()
            // Catalogs may advance during a concurrent hydration. Bind the actual
            // metadata snapshot too; a later generation label cannot make an older
            // field projection appear current on the next request.
            val identity = GitHubRepositoryStateStore.digest(
                "$revision|$generation|" + files.joinToString("\n") {
                    "${it.path}:${it.blobSha}:${GitHubRankingField.metadataFingerprint(it.symbols, it.documentation)}"
                }
            )
            val reused = selected.identity == identity && selected.index != null
            var restored = false
            var changed = 0
            val index = selected.index ?: GitHubRankingIndex.restore(store.read(scope, KEY)).also { restored = it != null } ?: GitHubRankingIndex()
            try {
                if (!reused) {
                    // Never label an in-place partial update with the previous
                    // corpus identity if cancellation or a revoked policy stops it.
                    selected.identity = null
                    index.reconcile(files) {
                        context.ensureActive()
                        checkCurrent()
                    }
                    changed = index.changedFiles
                    context.ensureActive()
                    checkCurrent()
                    if (changed > 0 || !restored) {
                        // Avoid a large duplicate serialized payload; over-budget indexes
                        // still rank this request, but are not retained in memory or on disk.
                        if (index.estimatedBytes <= MAX_MEMORY) {
                            val snapshot = index.snapshot()
                            if (snapshot.toString().length <= MAX_PERSISTED / 3) store.write(scope, KEY, snapshot)
                        }
                    }
                    selected.index = index.takeIf { it.estimatedBytes <= MAX_MEMORY }
                    selected.identity = identity.takeIf { selected.index != null }
                    evictExcess(selected)
                }
                val scores = index.score(query, featurePaths, featureEntries, featureTests)
                scores to buildJsonObject {
                    put("mode", "PERSISTED_INCREMENTAL_BM25F")
                    put("source_sha", revision)
                    put("corpus_documents", index.size)
                    put("scored_documents", index.scoredFiles)
                    put("changed_documents", changed)
                    put("memory_reused", reused)
                    put("disk_restored", restored)
                    put("ranking_complete", true)
                    put("source_complete", false)
                    put("selection", index.explanation(query, scores, featurePaths))
                }
            } catch (_: RankingIndexCapacity) {
                selected.index = null
                selected.identity = null
                // Full bounded scan preserves recall for oversized vocabularies. The
                // index-capacity fallback is visible; it cannot claim a warmed index.
                val scores = GitHubHybridRanking.score(query, files, featurePaths, featureEntries, featureTests)
                scores to buildJsonObject {
                    put("mode", "BOUNDED_BM25F_SCAN")
                    put("source_sha", revision)
                    put("fallback", "INDEX_VOCABULARY_CAPACITY")
                    put("ranking_complete", true)
                    put("source_complete", false)
                }
            }
        }
    }

    private fun evictExcess(current: Slot) = synchronized(stores) {
        val slots = stores.values.flatMap { it.values }
        var used = slots.sumOf { it.index?.estimatedBytes ?: 0 }
        for (candidate in slots) {
            if (used <= MAX_MEMORY) break
            if (candidate === current || !candidate.mutex.tryLock()) continue
            try {
                used -= candidate.index?.estimatedBytes ?: 0
                candidate.index = null
                candidate.identity = null
            } finally {
                candidate.mutex.unlock()
            }
        }
        if (used > MAX_MEMORY) {
            current.index = null
            current.identity = null
        }
    }
}
