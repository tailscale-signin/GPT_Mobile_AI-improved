package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Ranked nodes and their incident edges have independent, revision-bound continuation offsets. */
internal object PhoneGraphQueryPage {
    private val nodeFields = setOf("id", "path", "kind", "name", "qualified", "line", "end_line", "excerpt", "documentation", "confidence", "blob_sha", "indexed", "relevance_score", "edge_degree")

    fun render(base: JsonObject, nodes: List<JsonObject>, edges: List<JsonObject>, arguments: JsonObject, snapshot: String, query: String, extra: Map<String, JsonElement>): JsonObject {
        val fields = arguments["fields"]?.let { value ->
            val array = value as? JsonArray ?: fail("PHONE_GRAPH_FIELDS_INVALID", "fields must be an array of node field names and optional edges.")
            require(array.isNotEmpty() && array.size <= nodeFields.size + 1 && array.all { it is JsonPrimitive && it.isString && it.content in nodeFields + "edges" }) { "Choose supported graph fields such as path, kind and edges." }
            array.filterIsInstance<JsonPrimitive>().map { it.content }.toSet()
        }
        val includeEdges = fields == null || "edges" in fields
        val selectedEdges = if (includeEdges) edges else emptyList()
        val rawCursor = arguments.text("result_cursor")
        val offsets = if (rawCursor.isBlank()) {
            0 to 0
        } else {
            val parts = rawCursor.split(':')
            if (parts.size != 5 || parts[0] != "phone-query-v1" || parts[1] != snapshot || parts[2] != query) fail("PHONE_GRAPH_CURSOR_CHANGED", "The revision, source coverage, query or projection changed. Restart this graph query.")
            val nodeOffset = parts[3].toIntOrNull()
            val edgeOffset = parts[4].toIntOrNull()
            if (nodeOffset == null || edgeOffset == null || nodeOffset !in 0..nodes.size || edgeOffset !in 0..selectedEdges.size || nodeOffset == nodes.size && edgeOffset == selectedEdges.size) fail("PHONE_GRAPH_CURSOR_INVALID", "This graph continuation is unavailable. Restart this graph query.")
            nodeOffset to edgeOffset
        }
        val (nodeOffset, edgeOffset) = offsets
        val nodeLimit = minOf(nodes.size, nodeOffset + arguments.number("page_size", 60).coerceIn(1, 80))
        val edgeLimit = minOf(selectedEdges.size, edgeOffset + 160)
        val budget = minOf(arguments.number("budget_bytes", 32000), arguments.number("remaining_tool_bytes", Int.MAX_VALUE), 128000)
        if (budget < 1024) fail("PHONE_GRAPH_RESULT_TOO_LARGE", "The remaining result allowance cannot hold a graph page and its source identity.")
        fun compose(nodeEnd: Int, edgeEnd: Int): JsonObject = buildJsonObject {
            base.forEach { (key, value) -> put(key, value) }
            extra.forEach { (key, value) -> put(key, value) }
            val pageNodes = nodes.subList(nodeOffset, nodeEnd)
            val ids = pageNodes.mapTo(mutableSetOf()) { it.text("id") }
            val pageEdges = selectedEdges.subList(edgeOffset, edgeEnd)
            put("nodes", JsonArray(if (fields == null) pageNodes else pageNodes.map { node -> JsonObject(node.filterKeys { it == "id" || it in fields }) }))
            put("edges", JsonArray(pageEdges.map { PhoneGraphRelationshipEvidence.bind(it, base) }))
            put("total_matches", nodes.size)
            put("total_links", edges.size)
            put("result_offset", nodeOffset)
            put("edge_result_offset", edgeOffset)
            put("external_connections", pageEdges.count { it.text("source") !in ids || it.text("target") !in ids })
            put("omitted_links", if (includeEdges) selectedEdges.size - edgeEnd else edges.size)
            put("edge_scope", "INCIDENT_QUERY_MATCHES")
            put("edges_requested", includeEdges)
            fields?.let { put("fields", JsonArray(it.sorted().map(::JsonPrimitive))) }
            val more = nodeEnd < nodes.size || edgeEnd < selectedEdges.size
            put("has_more", more)
            put("query_page_complete", !more)
            if (more) put("next_cursor", "phone-query-v1:$snapshot:$query:$nodeEnd:$edgeEnd")
        }
        fun JsonObject.fits() = toString().encodeToByteArray().size <= budget
        val full = compose(nodeLimit, edgeLimit)
        if (full.fits()) return full
        val firstNodeEnd = minOf(nodes.size, nodeOffset + 1)
        val firstEdgeEnd = minOf(selectedEdges.size, edgeOffset + 1)
        if (!compose(firstNodeEnd, firstEdgeEnd).fits()) fail("PHONE_GRAPH_RESULT_TOO_LARGE", "A graph identity and its next bounded record do not fit. Narrow fields or increase the result allowance.")
        fun largest(lowest: Int, highest: Int, fits: (Int) -> Boolean): Int {
            var low = lowest
            var high = highest
            var best = lowest
            while (low <= high) {
                val mid = low + (high - low) / 2
                if (fits(mid)) {
                    best = mid
                    low = mid + 1
                } else {
                    high = mid - 1
                }
            }
            return best
        }
        // Spend the next page on relationship records first. Both offsets advance independently;
        // an edge-only continuation cannot repeat nodes or hide omitted edges behind has_more=false.
        val edgeEnd = largest(firstEdgeEnd, edgeLimit) { compose(firstNodeEnd, it).fits() }
        val nodeEnd = largest(firstNodeEnd, nodeLimit) { compose(it, edgeEnd).fits() }
        return compose(nodeEnd, edgeEnd)
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.number(key: String, fallback: Int) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: fallback
    private fun fail(code: String, message: String): Nothing = throw GatewayGraphResultException(code, message, "NARROW_GRAPH_QUERY")
}
