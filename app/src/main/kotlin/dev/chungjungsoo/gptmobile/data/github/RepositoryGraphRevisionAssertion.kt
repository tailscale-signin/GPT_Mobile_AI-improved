package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Graph node selectors cannot silently act as a different repository revision. */
internal object RepositoryGraphRevisionAssertion {
    fun options(action: String, options: JsonObject, selectedSha: String?, selectedBranch: String?): JsonObject? {
        if (action !in setOf("status", "task_context_bundle")) return options
        val assertions = if (action == "task_context_bundle") setOf("commit_sha", "source", "target") else setOf("commit_sha")
        for (key in assertions.filter(options::containsKey)) {
            val value = (options[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
            val expected = if (key == "target") selectedBranch else selectedSha
            if (expected.isNullOrBlank() || if (key == "target") value != expected else !value.equals(expected, ignoreCase = true)) return null
        }
        return JsonObject(options - assertions)
    }

    fun responseMatches(action: String, result: JsonObject, selectedSha: String?, selectedBranch: String?): Boolean {
        if (action != "task_context_bundle" || selectedSha == null) return true
        val revisions = listOf("source_sha", "commit_sha").filter(result::containsKey).map { key ->
            (result[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        }
        val branch = (result["branch"] as? JsonPrimitive)?.contentOrNull
        return revisions.isNotEmpty() &&
            revisions.all { it.equals(selectedSha, ignoreCase = true) } &&
            ("branch" !in result || branch == selectedBranch)
    }
}
