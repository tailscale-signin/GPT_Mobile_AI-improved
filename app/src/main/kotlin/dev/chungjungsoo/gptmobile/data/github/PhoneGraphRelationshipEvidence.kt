package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Phone topology is a projection of a validated tree and lexical source shards.
 * Bind provenance at delivery, not inside the tree-addressed topology cache:
 * distinct commits may legitimately share the same tree and source blobs.
 * Name resolution heuristics are never compiler resolution.
 */
internal object PhoneGraphRelationshipEvidence {
    enum class Kind { TREE_OBSERVED, LEXICAL }

    fun bind(edge: JsonObject, packet: JsonObject): JsonObject {
        val kind = if (edge["relation"] == JsonPrimitive("contains") && edge["confidence"] == JsonPrimitive("tree")) {
            Kind.TREE_OBSERVED
        } else {
            Kind.LEXICAL
        }
        val scope = packet["graph"] as? JsonObject
        val revision = (scope?.get("commit_sha") as? JsonPrimitive)?.takeIf { it.isString && it.content.matches(Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")) }
        val fields = mapOf(
            "evidence_kind" to JsonPrimitive(kind.name),
            "compiler_resolved" to JsonPrimitive(false),
            "mutation_authority" to JsonPrimitive(false)
        )
        val scoped = edge - "source_sha" + fields
        return JsonObject(if (revision == null) scoped else scoped + ("source_sha" to revision))
    }
}
