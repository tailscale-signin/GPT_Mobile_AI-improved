package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One immutable source revision per context packet. Missing legacy row assertions
 * inherit the trusted packet scope; contradictory assertions never do.
 */
internal object GitHubAnalysisEvidenceScope {
    private val revisionFields = setOf("source_sha", "commit_sha")
    private val rows = setOf("selected_ranges", "documents", "source_read_candidates", "source_window")

    fun matches(repository: String, revision: String, receipt: JsonObject): Boolean {
        fun scoped(value: JsonObject): Boolean {
            for (key in revisionFields) {
                if (key !in value) continue
                val sha = (value[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return false
                if (!sha.equals(revision, ignoreCase = true)) return false
            }
            if ("repository" in value) {
                val name = (value["repository"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return false
                if (!name.equals(repository, ignoreCase = true)) return false
            }
            val excerpt = (value["excerpt"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (excerpt != null && "content_sha256" in value) {
                val hash = (value["content_sha256"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return false
                if (!GitHubRepositoryStateStore.digest(excerpt).equals(hash, ignoreCase = true)) return false
            }
            return true
        }

        if (!scoped(receipt)) return false
        return rows.all { key ->
            when (val value = receipt[key]) {
                is JsonObject -> scoped(value)
                is JsonArray -> value.filterIsInstance<JsonObject>().all(::scoped)
                else -> true
            }
        }
    }
}
