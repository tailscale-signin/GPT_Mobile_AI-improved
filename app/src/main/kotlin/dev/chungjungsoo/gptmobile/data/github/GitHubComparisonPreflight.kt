package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

internal const val GITHUB_INSPECTION_BYTES = 4 * 1024 * 1024

/** GitHub itself ends a recursive tree at 7 MB or 100,000 entries, so this limit admits every listing it can send. */
internal const val GITHUB_TREE_INSPECTION_BYTES = 8 * 1024 * 1024

private val recursiveTreeEndpoint = Regex("""/repos/[^/]+/[^/]+/git/trees/(?:[a-fA-F0-9]{40}|[a-fA-F0-9]{64})\?recursive=1""")

/** Only an immutable recursive listing gets the larger limit. Every other response keeps the ordinary one. */
internal fun githubInspectionLimit(url: String): Int {
    val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return GITHUB_INSPECTION_BYTES
    val target = uri.rawPath.orEmpty().removePrefix("/api/v3") + uri.rawQuery?.let { "?$it" }.orEmpty()
    return if (recursiveTreeEndpoint.matches(target)) GITHUB_TREE_INSPECTION_BYTES else GITHUB_INSPECTION_BYTES
}

internal object GitHubComparisonPreflight {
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
