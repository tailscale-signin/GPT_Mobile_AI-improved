package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One immutable source revision per context packet. Missing legacy row assertions
 * inherit the trusted packet scope; contradictory assertions never do.
 */
internal object GitHubAnalysisEvidenceScope {
    private val revisionFields = setOf("source_sha", "commit_sha")
    private val objectArrays = setOf("selected_ranges", "documents")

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
            if ("excerpt" in value && excerpt == null) return false
            if ("content_sha256" in value) {
                val hash = (value["content_sha256"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return false
                if (excerpt != null && !GitHubRepositoryStateStore.digest(excerpt).equals(hash, ignoreCase = true)) return false
            }
            return true
        }

        if (!scoped(receipt)) return false
        val window = receipt["source_window"]
        if (window != null && (window !is JsonObject || !scoped(window))) return false

        // Do not silently discard malformed members: projection would still
        // serialize them and could count a bogus document as delivered evidence.
        for (key in objectArrays) {
            val value = receipt[key] ?: continue
            if (value !is JsonArray) return false
            for (row in value) {
                if (row !is JsonObject || !scoped(row)) return false
                if (key == "documents" && (row["excerpt"] as? JsonPrimitive)?.isString != true) return false
            }
        }

        // Cached path hints intentionally use strings; full packets use pointers.
        val candidates = receipt["source_read_candidates"] ?: return true
        if (candidates !is JsonArray) return false
        return candidates.all { candidate ->
            when (candidate) {
                is JsonObject -> scoped(candidate) && (candidate["path"] as? JsonPrimitive)?.let { it.isString && it.content.isNotBlank() } == true
                is JsonPrimitive -> candidate.isString && candidate.content.isNotBlank()
                else -> false
            }
        }
    }
}
