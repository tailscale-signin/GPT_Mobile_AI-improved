package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Only visible import and call edges can nominate an earlier finding for another source read. */
internal object GitHubReviewDependencyImpact {
    private const val MAX_RETAINED_EDGES = 4096

    fun candidates(
        receipts: Collection<JsonObject>,
        repository: String,
        revision: String,
        changed: Set<String>,
        previouslyRead: Set<String>,
        matchesTarget: (JsonObject) -> Boolean
    ): Set<String> {
        if (changed.isEmpty() || previouslyRead.isEmpty()) return emptySet()
        val callers = mutableMapOf<String, MutableSet<String>>()
        var retained = 0
        packets@ for (row in receipts) {
            if (!matchesTarget(row) ||
                row["trusted"] != JsonPrimitive(true) ||
                row["success"] != JsonPrimitive(true) ||
                row["verification_eligible"] == JsonPrimitive(false) ||
                row.text("tool").githubOperationFamily() != "repository_graph"
            ) {
                continue
            }
            val packet = GitHubSemanticSummary.data(row["result"] as? JsonObject ?: continue)
            val graph = packet["graph"] as? JsonObject ?: continue
            if (!graph.text("repository").equals(repository, true) ||
                graph.text("commit_sha") != revision ||
                graph.text("relationship_evidence_schema") != "github.relationship-evidence.v1"
            ) {
                continue
            }
            val paths = (packet["nodes"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().associate { it.text("id") to it.text("path") }
            for (edge in (packet["edges"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
                if (edge.text("source_sha") != revision ||
                    edge.text("evidence_kind") != "LEXICAL" ||
                    edge.text("relation") !in setOf("call_candidate", "import_candidate")
                ) {
                    continue
                }
                val caller = paths[edge.text("source")] ?: continue
                val dependency = paths[edge.text("target")] ?: continue
                if (caller.isBlank() || dependency.isBlank() || caller == dependency) continue
                if (callers.getOrPut(dependency) { linkedSetOf() }.add(caller) && ++retained >= MAX_RETAINED_EDGES) break@packets
            }
        }
        val visited = changed.toMutableSet()
        val pending = ArrayDeque(changed)
        val affected = linkedSetOf<String>()
        while (pending.isNotEmpty()) {
            for (caller in callers[pending.removeFirst()].orEmpty()) {
                if (visited.add(caller)) {
                    if (caller in previouslyRead) affected += caller
                    pending.addLast(caller)
                }
            }
        }
        return affected
    }

    private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
