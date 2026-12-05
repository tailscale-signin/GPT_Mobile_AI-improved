package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** A read-only view of source dependencies. It cannot approve a patch or satisfy a test gate. */
internal data class GitHubChangeImpact(
    val revision: String,
    val source: String,
    val paths: List<Path>,
    val missingPaths: List<String>,
    val coverageComplete: Boolean,
    val truncated: Boolean,
    val compilerAvailable: Boolean,
    val limitation: String
) {
    data class Path(val path: String, val reason: String, val test: Boolean, val compilerBacked: Boolean)

    companion object {
        private const val MAX_PATHS = 60

        fun project(result: JsonObject, repository: String, revision: String, requestedPaths: Collection<String>): GitHubChangeImpact {
            require(revision.matches(Regex("[a-f0-9]{40}"))) { "Choose an immutable source revision." }
            require(requestedPaths.isNotEmpty() && requestedPaths.size <= 20 && requestedPaths.all(::validPath)) { "Choose up to 20 repository paths." }
            val graph = result["graph"] as? JsonObject ?: error("The repository map has no source coverage for this revision. Open the map to prepare it.")
            require(graph.text("repository").equals(repository, true) && graph.text("commit_sha") == revision) { "The impact result belongs to a different repository revision. Inspect the current proposal again." }
            require(result["stale"] != JsonPrimitive(true)) { "The branch moved while inspecting impact. Refresh the proposal before using these candidates." }
            val compiler = (result["compiler_impact"] as? JsonObject)?.takeIf {
                it.text("source_sha") == revision &&
                    it.text("status") == "COMPILER_BACKED" &&
                    it.text("confidence") == "JVM_INVOKE_INSTRUCTION" &&
                    it.text("test_execution") == "NOT_RUN"
            }
            val rows = linkedMapOf<String, Path>()
            fun retain(path: String, reason: String, test: Boolean, compiled: Boolean) {
                if (!validPath(path)) return
                val old = rows[path]
                if (old == null || compiled && !old.compilerBacked) {
                    rows[path] = Path(path, reason, test || old?.test == true, compiled)
                } else if (test && !old.test) {
                    rows[path] = old.copy(test = true)
                }
            }
            compiler?.let { evidence ->
                listOf("tests", "callers").forEach { field ->
                    evidence.objects(field).forEach { row ->
                        val chain = (row["chain"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.take(4)
                        retain(row.text("path"), if (chain.isEmpty()) "Compiled call relationship" else "Compiled call: ${chain.joinToString(" → ").take(600)}", field == "tests", true)
                    }
                }
            }
            result.objects("tests").forEach { row -> retain(row.text("path"), "Test candidate from indexed dependencies; execution is not established", true, false) }
            result.objects("paths").forEach { row ->
                val path = row.text("path")
                val distance = (row["distance"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 0..100 }
                retain(path, if (path in requestedPaths) "Selected change path" else "Possible dependency${distance?.let { " · $it link(s)" }.orEmpty()}", isTest(path), false)
            }
            val indexed = result.objects("nodes").filter { it["indexed"] != JsonPrimitive(false) }.map { it.text("path") }.toSet()
            val unindexedNodes = result.objects("nodes").filter { it["indexed"] == JsonPrimitive(false) }.map { it.text("path") }.toSet()
            val explicitlyMissing = (result["unindexed_paths"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.filter(::validPath)
            val missing = (explicitlyMissing + requestedPaths.filter { it in unindexedNodes || it !in rows && it !in indexed }).distinct().sorted()
            val ordered = rows.values.sortedWith(compareByDescending<Path> { it.test }.thenByDescending { it.compilerBacked }.thenBy { it.path })
            val truncated = ordered.size > MAX_PATHS ||
                result["truncated"] == JsonPrimitive(true) ||
                graph["graph_truncated"] == JsonPrimitive(true) ||
                graph["truncated"] == JsonPrimitive(true) ||
                compiler?.get("truncated") == JsonPrimitive(true) ||
                result["impact_search_complete"] == JsonPrimitive(false)
            val full = graph["coverage_complete"] == JsonPrimitive(true) && missing.isEmpty() && !truncated
            return GitHubChangeImpact(
                revision,
                result.text("map_source").ifBlank { graph.text("source").ifBlank { "unknown" } },
                ordered.take(MAX_PATHS),
                missing,
                full,
                truncated,
                compiler != null,
                if (compiler != null) {
                    "Compiled calls cover the qualified build variant. Reflection, dynamic calls, generated variants and inlining can leave gaps. Suggested tests still need to run."
                } else {
                    "Relationships are source candidates. Unresolved symbols and unindexed files can hide dependencies. Suggested tests still need to run."
                }
            )
        }

        internal fun validPath(path: String): Boolean = path.isNotBlank() &&
            path.length <= 1024 &&
            !path.startsWith('/') &&
            '\\' !in path &&
            path.none(Char::isISOControl) &&
            path.split('/').none { it in setOf("", ".", "..", ".git") }

        private fun isTest(path: String): Boolean = path.split('/').any { it in setOf("test", "tests", "androidTest", "jvmTest", "commonTest") } || path.substringAfterLast('/').let { it.endsWith("Test.kt") || it.startsWith("test_") }
        private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
        private fun JsonObject.objects(key: String): List<JsonObject> = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    }
}
