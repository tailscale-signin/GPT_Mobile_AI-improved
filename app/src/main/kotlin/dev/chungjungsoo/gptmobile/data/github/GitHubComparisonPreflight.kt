package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

internal const val GITHUB_INSPECTION_BYTES = 4 * 1024 * 1024

/**
 * Process-local scheduling hints. No response, source text or credential is
 * retained. A hint can only suppress an optional bulk GET. The caller still
 * obtains the pinned inventory under the current task's authorization.
 */
internal class GitHubComparisonPreflight(private val nanos: () -> Long = System::nanoTime) {
    private val refusals = linkedMapOf<String, Long>()

    fun identity(account: String, connection: String, conversation: String, repository: String, base: String, head: String): String? {
        if (account.isBlank() || connection.isBlank() || conversation.isBlank()) return null
        val parts = listOf(account, connection, conversation, repository.lowercase(), base.lowercase(), head.lowercase())
        return GitHubRepositoryStateStore.digest(JsonArray(parts.map { JsonPrimitive(it) }).toString())
    }

    @Synchronized
    fun rejected(key: String?) {
        if (key == null) return
        refusals.remove(key)
        refusals[key] = nanos()
        if (refusals.size > 64) refusals.remove(refusals.keys.first())
    }

    @Synchronized
    fun recentlyRejected(key: String?): Boolean {
        if (key == null) return false
        val time = refusals[key] ?: return false
        if (nanos() - time in 0L until TTL_NANOS) return true
        refusals.remove(key)
        return false
    }

    companion object {
        const val TTL_NANOS = 600_000_000_000L

        // The REST file ceiling and the local byte cap have different remedies.
        // Blob sizes estimate a whole-file rewrite, not actual diff bytes. A small
        // edit to a large file can still be inspected using scoped source reads.
        fun bulkPatchRisk(paths: List<String>, before: Map<String, JsonObject>, after: Map<String, JsonObject>): String? {
            if (paths.size > 300) return "COMPARE_FILE_LIMIT"
            var projected = 0L
            for (path in paths) {
                for (tree in listOf(before, after)) {
                    val size = (tree[path]?.get("size") as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: continue
                    if (size <= 0) continue
                    if (size >= GITHUB_INSPECTION_BYTES - projected) return "PATCH_SIZE_ESTIMATE"
                    projected += size
                }
            }
            return null
        }
    }
}
