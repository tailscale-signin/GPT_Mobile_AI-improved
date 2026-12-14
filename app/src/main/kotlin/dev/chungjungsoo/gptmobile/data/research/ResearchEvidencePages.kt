package dev.chungjungsoo.gptmobile.data.research

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Version 1 shares journal filenames; version 2 protects retained pages from older collectors. */
@Serializable
internal data class RetainedResearchPages(val version: Int = 1, val sources: String, val claims: String)

/** Bounded content-addressed pages; appending one claim rewrites only its changed index path. */
internal class ResearchEvidencePages(
    private val read: (String, Int) -> String?,
    private val write: (String, String) -> Unit,
    private val protectedStorage: Boolean = false
) {
    fun retain(snapshot: JsonObject): Pair<JsonObject, RetainedResearchPages> {
        val prefix = if (protectedStorage) "evidence-" else ""
        fun rows(field: String, extension: String, maximumBytes: Int): String {
            val values = snapshot[field] as? JsonArray ?: error("RESEARCH_EVIDENCE_ROWS_MISSING")
            require(values.size <= MAX_REFERENCES) { "RESEARCH_EVIDENCE_ROWS_EXCEEDED" }
            return writeReferences(
                values.map { value ->
                    require(value is JsonObject) { "RESEARCH_EVIDENCE_ROW_INVALID" }
                    val body = value.toString()
                    require(body.toByteArray().size in 1..maximumBytes) { "RESEARCH_EVIDENCE_ROW_TOO_LARGE" }
                    val name = researchHash(body) + ".$extension"
                    write(name, body)
                    name
                },
                prefix + "index"
            )
        }
        val sources = rows("sources", prefix + "source", SOURCE_BYTES)
        val claims = rows("claims", prefix + "claim", CLAIM_BYTES)
        return JsonObject(snapshot - "sources" - "claims") to RetainedResearchPages(version = if (protectedStorage) 2 else 1, sources = sources, claims = claims)
    }

    fun materialize(metadata: JsonObject, pages: RetainedResearchPages): JsonObject {
        require("sources" !in metadata && "claims" !in metadata) { "RESEARCH_EVIDENCE_PAGE_SCHEMA_CHANGED" }
        return JsonObject(metadata + mapOf("sources" to JsonArray(sourceRows(pages)), "claims" to JsonArray(rows(pages.claims, prefix(pages) + "claim", CLAIM_BYTES))))
    }

    fun sourceRows(pages: RetainedResearchPages): List<JsonObject> = rows(pages.sources, prefix(pages) + "source", SOURCE_BYTES)

    /** Used by the existing journal's collector so retained task revisions keep their shared pages. */
    fun reachable(pages: RetainedResearchPages): Set<String> {
        val prefix = prefix(pages)
        val retained = linkedSetOf<String>()
        listOf(pages.sources to prefix + "source", pages.claims to prefix + "claim").forEach { (root, extension) ->
            readReferences(root, retained).forEach { name ->
                require(name.matches(Regex("[a-f0-9]{64}\\.$extension"))) { "RESEARCH_EVIDENCE_REFERENCE_INVALID" }
                retained += name
            }
        }
        return retained
    }

    private fun rows(root: String, extension: String, maximumBytes: Int): List<JsonObject> {
        var materializedBytes = 0L
        return readReferences(root).map { name ->
            require(name.matches(Regex("[a-f0-9]{64}\\.$extension"))) { "RESEARCH_EVIDENCE_REFERENCE_INVALID" }
            val body = verified(name, maximumBytes)
            materializedBytes += body.toByteArray().size
            require(materializedBytes <= MAX_MATERIALIZED_BYTES) { "RESEARCH_EVIDENCE_MATERIALIZATION_EXCEEDED" }
            Json.parseToJsonElement(body) as? JsonObject ?: error("RESEARCH_EVIDENCE_ROW_INVALID")
        }
    }

    fun writeReferences(values: List<String>): String = writeReferences(values, "index")

    private fun writeReferences(values: List<String>, extension: String): String {
        require(values.size <= MAX_REFERENCES) { "RESEARCH_EVIDENCE_REFERENCES_EXCEEDED" }
        if (values.size > FAN_OUT) return writeReferences(values.chunked(FAN_OUT).map { writeReferences(it, extension) }, extension)
        val body = JsonArray(values.map(::JsonPrimitive)).toString()
        require(body.toByteArray().size <= INDEX_BYTES) { "RESEARCH_EVIDENCE_INDEX_TOO_LARGE" }
        return (researchHash(body) + ".$extension").also { write(it, body) }
    }

    fun readReferences(root: String, retained: MutableSet<String>? = null): List<String> {
        val extension = root.substringAfterLast('.')
        require(extension in setOf("index", "evidence-index")) { "RESEARCH_EVIDENCE_INDEX_INVALID" }
        val indexName = Regex("[a-f0-9]{64}\\.$extension")
        var leaves = 0
        var visited = 0
        fun visit(name: String, depth: Int): List<String> {
            require(depth <= MAX_DEPTH && ++visited <= MAX_REFERENCES && name.matches(indexName)) { "RESEARCH_EVIDENCE_INDEX_INVALID" }
            retained?.add(name)
            val values = Json.parseToJsonElement(verified(name, INDEX_BYTES)) as? JsonArray ?: error("RESEARCH_EVIDENCE_INDEX_INVALID")
            require(values.size <= FAN_OUT) { "RESEARCH_EVIDENCE_INDEX_TOO_LARGE" }
            return values.flatMap { value ->
                require(value is JsonPrimitive && value.isString) { "RESEARCH_EVIDENCE_REFERENCE_INVALID" }
                if (value.content.matches(indexName)) {
                    visit(value.content, depth + 1)
                } else {
                    require(++leaves <= MAX_REFERENCES) { "RESEARCH_EVIDENCE_REFERENCES_EXCEEDED" }
                    listOf(value.content)
                }
            }
        }
        return visit(root, 0)
    }

    private fun verified(name: String, maximumBytes: Int): String {
        val body = requireNotNull(read(name, maximumBytes)) { "RESEARCH_EVIDENCE_PAGE_MISSING" }
        require(body.toByteArray().size in 1..maximumBytes && researchHash(body) == name.substringBefore('.')) { "RESEARCH_EVIDENCE_PAGE_INTEGRITY_FAILED" }
        return body
    }

    private fun prefix(pages: RetainedResearchPages): String {
        val prefix = when (pages.version) {
            1 -> ""
            2 -> "evidence-"
            else -> error("RESEARCH_EVIDENCE_PAGE_SCHEMA_CHANGED")
        }
        require(listOf(pages.sources, pages.claims).all { it.matches(Regex("[a-f0-9]{64}\\.${prefix}index")) }) { "RESEARCH_EVIDENCE_PAGE_SCHEMA_CHANGED" }
        return prefix
    }

    companion object {
        const val SOURCE_BYTES = 64 * 1024
        const val CLAIM_BYTES = 16 * 1024
        const val INDEX_BYTES = 64 * 1024
        const val MAX_REFERENCES = 200_000
        private const val FAN_OUT = 100
        private const val MAX_DEPTH = 8
        private const val MAX_MATERIALIZED_BYTES = 32L * 1024 * 1024
    }
}
