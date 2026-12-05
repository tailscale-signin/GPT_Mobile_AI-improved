package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticExportGate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** The caller has already admitted the account and selected revision. Only read retained blobs. */
internal object GitHubCompactTaskContext {
    private val blobIdentity = Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")

    suspend fun prepare(context: GitHubTaskSnapshot, tree: JsonObject?, query: String, cachedBlob: suspend (String) -> JsonObject?): JsonObject {
        val hints = GitHubTaskContextBundle.cachedPathHints("${context.owner}/${context.repo}", context.ref, context.commitSha, tree, query)
        val paths = hints["source_read_candidates"] as JsonArray
        val candidates = paths.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        val treeEntries = (tree?.get("tree") as? JsonArray).orEmpty().asSequence().filterIsInstance<JsonObject>()
        val entries = treeEntries
            .filter { (it["path"] as? JsonPrimitive)?.contentOrNull in candidates && it["type"] == JsonPrimitive("blob") && it["mode"] !in setOf(JsonPrimitive("120000"), JsonPrimitive("160000")) }
            .associateBy { it["path"] }
        // Try the ranked pointers in order, stopping at the first usable retained window.
        val window = candidates.firstNotNullOfOrNull { path ->
            val entry = entries[JsonPrimitive(path)] ?: return@firstNotNullOfOrNull null
            val sha = (entry["sha"] as? JsonPrimitive)?.contentOrNull?.takeIf(blobIdentity::matches) ?: return@firstNotNullOfOrNull null
            val size = (entry["size"] as? JsonPrimitive)?.longOrNull ?: return@firstNotNullOfOrNull null
            if (size !in 1..65_536L) return@firstNotNullOfOrNull null
            // Metadata preparation may suspend after the caller's initial check.
            // Admit the actual cache read and parsing together, or retain only hints.
            DiagnosticExportGate.prepareSource {
                val retained = cachedBlob(sha)?.takeIf { it["sha"] == JsonPrimitive(sha) }
                (retained?.get("content") as? JsonPrimitive)?.contentOrNull
                    ?.takeIf { it.length <= 65_536 && it.isNotBlank() }?.let { content ->
                        val location = GitHubTaskContextBundle.requestedLine(path, query) { name ->
                            tree?.get("truncated") != JsonPrimitive(true) &&
                                treeEntries.none { row ->
                                    val other = (row["path"] as? JsonPrimitive)?.contentOrNull
                                    row["type"] == JsonPrimitive("blob") && other != path && other?.substringAfterLast('/') == name
                                }
                        }
                        sourceWindow(path, sha, query, content, location)
                    }
            }
        }
        return buildJsonObject {
            put("repository", hints.getValue("repository"))
            put("branch", hints.getValue("branch"))
            put("commit_sha", hints.getValue("commit_sha"))
            put("source_sha", hints.getValue("source_sha"))
            put("tree_reused", tree != null)
            put("source_read_candidates", if (window == null) paths else JsonArray(paths.filter { it != window["path"] }))
            if (window != null) {
                put("source_window", window)
            }
            if (window == null || (window["path"] as? JsonPrimitive)?.contentOrNull != candidates.firstOrNull()) {
                val first = candidates.firstOrNull()?.let { entries[JsonPrimitive(it)] }
                if (first != null) {
                    put(
                        "next_read",
                        buildJsonObject {
                            put("path", first.getValue("path"))
                            put("blob_sha", first.getValue("sha"))
                            put("commit_sha", context.commitSha)
                            val path = (first["path"] as JsonPrimitive).content
                            GitHubTaskContextBundle.requestedLine(path, query) { false }?.let { put("start_line", it) }
                        }
                    )
                }
            }
        }
    }

    private fun sourceWindow(path: String, sha: String, query: String, source: String, location: Int?): JsonObject? {
        val lines = GitHubRepositorySession.sourceLines(source)
        val terms = Regex("""[\p{L}\p{N}_]{3,}""").findAll(query.take(2048)).map { it.value }.distinct().take(16).toList()
        val start = if (location != null) {
            if (location !in 1..lines.size) return null
            location - 1
        } else {
            lines.indices.maxByOrNull { index -> terms.count { lines[index].contains(it, ignoreCase = true) } } ?: return null
        }
        val excerpt = mutableListOf<String>()
        var bytes = 0
        for (line in lines.subList(start, minOf(lines.size, start + 6))) {
            if (line.length > 384) break
            val nextBytes = line.toByteArray(Charsets.UTF_8).size + if (excerpt.isEmpty()) 0 else 1
            if (bytes + nextBytes > 384) break
            excerpt.add(line)
            bytes += nextBytes
        }
        if (excerpt.all(String::isBlank)) return null
        val window = buildJsonObject {
            put("path", path)
            put("blob_sha", sha)
            put("start_line", start + 1)
            put("end_line", start + excerpt.size)
            val content = excerpt.joinToString("\n")
            put("excerpt", content)
            put("content_sha256", GitHubRepositoryStateStore.digest(content))
        }
        return window.takeIf { it.toString().toByteArray(Charsets.UTF_8).size <= 896 }
    }
}
