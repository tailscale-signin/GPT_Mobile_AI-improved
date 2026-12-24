package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * Disposable, encrypted query postings. The source inventory and immutable tree own
 * this index; current repository authorization still happens before the session calls it.
 * Missing/corrupt/old pages fall back to the source-derived map, never an empty answer.
 */
internal object PhoneGraphQueryIndex {
    private const val VERSION = 3
    private const val PAGE_SIZE = 128
    private const val BUCKETS = 128
    private const val MAX_POSTINGS = 2_000_000
    private const val MAX_INDEX_BYTES = 48 * 1024 * 1024
    private val actions = setOf("query", "node", "callers", "callees")
    private val baseFields = setOf("status", "source_coverage_state", "graph", "map_source", "graph_source", "compiler_resolution", "limitations", "qualification_scope", "qualification_paths", "qualification_expected_files", "qualification_complete")

    fun key(context: GitHubTaskSnapshot, tree: JsonObject, sourceKeys: Set<String>, arguments: JsonObject, preparedThrough: Int = 0, orderIdentity: String = ""): String {
        val identity = buildJsonObject {
            put("account", context.accountId)
            put("connection", context.connectionUid)
            put("repository", "${context.owner}/${context.repo}")
            put("ref", context.ref)
            put("commit", context.commitSha)
            put("tree", context.treeSha)
            put("observed_tree", GitHubRepositoryStateStore.digest(tree.toString()))
            put("parser", PhoneRepositoryGraph.PARSER_VERSION)
            put("sources", JsonArray(sourceKeys.sorted().map(::JsonPrimitive)))
            put("prepared_through", preparedThrough)
            put("preparation_order", orderIdentity)
            put("paths", arguments["paths"] ?: JsonArray(emptyList()))
            put("qualification", arguments["qualification_scope"] ?: JsonPrimitive("repository"))
        }
        return "phone-graph:lookup-v$VERSION:" + GitHubRepositoryStateStore.digest(identity.toString())
    }

    /**
     * Publication is last. Every referenced page is content addressed and checked when used.
     *
     * A slow phone can run out of read time before the last page. The pages that were
     * written stay, so the next read continues there instead of starting again. With a
     * published index the caller only comes here because a page was unusable, and then
     * every page is written again.
     */
    suspend fun save(store: GitHubRepositoryStateStore, scope: String, key: String, topology: PhoneMapTopology, base: JsonObject, snapshot: String): Boolean {
        if (topology.nodes.size > 40_000 || topology.edges.size > 60_000) return false
        val active = currentCoroutineContext()
        val buckets = Array(BUCKETS) { sortedMapOf<String, MutableList<Int>>() }
        var postingCount = 0
        fun post(term: String, ordinal: Int): Boolean {
            if (++postingCount > MAX_POSTINGS) return false
            buckets[bucket(term)].getOrPut(term) { mutableListOf() }.add(ordinal)
            return true
        }
        for ((ordinal, node) in topology.nodes.withIndex()) {
            active.ensureActive()
            val id = node.text("id")
            val path = node.text("path")
            if (!post("id:$id", ordinal)) return false
            for (value in listOf(node.text("name"), node.text("qualified"), path).distinct()) {
                if (!post("match:$value", ordinal)) return false
            }
            if (!post("path:$path", ordinal)) return false
            var directory = path.substringBeforeLast('/', "")
            while (directory.isNotEmpty()) {
                if (!post("directory:$directory", ordinal)) return false
                directory = directory.substringBeforeLast('/', "")
            }
            // Only literal-search fields participate. An index cannot invent a new
            // matching rule or promote a lexical reference to compiler evidence.
            val grams = (grams(node.text("qualified")) + grams(path)).toSet()
            for (gram in grams) if (!post("gram:$gram", ordinal)) return false
        }
        for ((ordinal, edge) in topology.edges.withIndex()) {
            active.ensureActive()
            val source = edge.text("source")
            val target = edge.text("target")
            for (id in setOf(source, target)) if (!post("incident:$id", ordinal)) return false
            if (edge.text("relation") == "call_candidate") {
                if (!post("out:$source", ordinal) || !post("in:$target", ordinal)) return false
            }
        }
        var bytes = 0L
        val interrupted = !store.containsRetainedBody(scope, key)
        suspend fun write(value: JsonObject): String? {
            active.ensureActive()
            val text = value.toString()
            bytes += text.encodeToByteArray().size
            if (bytes > MAX_INDEX_BYTES || text.length > GitHubRepositoryStateStore.MAX_RECORD_BYTES / 2) return null
            val digest = GitHubRepositoryStateStore.digest(text)
            val page = "$key:page:$digest"
            if (!interrupted || !store.containsRetainedBody(scope, page)) store.write(scope, page, value)
            return digest
        }
        suspend fun rows(values: List<JsonObject>): List<String>? {
            val pages = mutableListOf<String>()
            for (page in values.chunked(PAGE_SIZE)) {
                pages += write(buildJsonObject { put("rows", JsonArray(page)) }) ?: return null
            }
            return pages
        }
        val nodes = rows(topology.nodes) ?: return false
        val edges = rows(topology.edges) ?: return false
        val postings = mutableListOf<String>()
        for (bucket in buckets) {
            postings += write(JsonObject(bucket.mapValues { (_, ordinals) -> JsonArray(ordinals.distinct().map(::JsonPrimitive)) })) ?: return false
        }
        val manifest = buildJsonObject {
            put("version", VERSION)
            put("nodes", topology.nodes.size)
            put("edges", topology.edges.size)
            put("node_pages", JsonArray(nodes.map(::JsonPrimitive)))
            put("edge_pages", JsonArray(edges.map(::JsonPrimitive)))
            put("posting_pages", JsonArray(postings.map(::JsonPrimitive)))
            put(
                "eligibility",
                buildJsonObject {
                    for (indexedOnly in listOf(false, true)) {
                        for (includeDotfiles in listOf(false, true)) {
                            put(
                                "${if (indexedOnly) 1 else 0}${if (includeDotfiles) 1 else 0}",
                                topology.nodes.count {
                                    (!indexedOnly || it["indexed"] == JsonPrimitive(true)) && (includeDotfiles || it.text("path").split('/').none { segment -> segment.startsWith('.') })
                                }
                            )
                        }
                    }
                }
            )
            put("snapshot", snapshot)
            put("base", JsonObject(base.filterKeys(baseFields::contains)))
            put("bytes", bytes)
        }
        store.write(scope, key, manifest)
        return true
    }

    /** [published] is false when the index is missing or unusable, and only then is it worth writing. */
    class Lookup(val answer: JsonObject?, val published: Boolean)

    suspend fun query(store: GitHubRepositoryStateStore, scope: String, key: String, arguments: JsonObject): JsonObject? = lookup(store, scope, key, arguments).answer

    suspend fun lookup(store: GitHubRepositoryStateStore, scope: String, key: String, arguments: JsonObject): Lookup = try {
        val reader = store.read(scope, key)?.let { Reader(store, scope, key, it) }
        // A whole-map action and a search without a literal match read the map itself. Neither makes the index unusable.
        Lookup(reader?.takeIf { arguments.text("action") in actions }?.query(arguments), reader != null)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Unavailable) {
        Lookup(null, false)
    } catch (_: java.io.IOException) {
        Lookup(null, false)
    }

    private class Unavailable : IllegalStateException()

    private class Reader(val store: GitHubRepositoryStateStore, val scope: String, val key: String, val manifest: JsonObject) {
        private val pages = mutableMapOf<String, JsonObject>()
        private var decodedNodes = 0
        private var decodedEdges = 0
        private val nodeCount = manifest.number("nodes", 40_000)
        private val edgeCount = manifest.number("edges", 60_000)
        private val nodePages = manifest.digests("node_pages", (nodeCount + PAGE_SIZE - 1) / PAGE_SIZE)
        private val edgePages = manifest.digests("edge_pages", (edgeCount + PAGE_SIZE - 1) / PAGE_SIZE)
        private val postingPages = manifest.digests("posting_pages", BUCKETS)
        private val base = manifest["base"] as? JsonObject ?: throw Unavailable()
        private val snapshot = manifest.text("snapshot").takeIf { it.matches(Regex("[a-f0-9]{24}")) } ?: throw Unavailable()

        init {
            if (manifest["version"] != JsonPrimitive(VERSION)) throw Unavailable()
        }

        private suspend fun page(digest: String): JsonObject {
            currentCoroutineContext().ensureActive()
            return pages[digest] ?: (store.read(scope, "$key:page:$digest") ?: throw Unavailable()).also {
                if (GitHubRepositoryStateStore.digest(it.toString()) != digest) throw Unavailable()
                pages[digest] = it
            }
        }

        private suspend fun posting(term: String, edge: Boolean = false): List<Int> {
            val value = page(postingPages[bucket(term)])[term] ?: return emptyList()
            val rows = value as? JsonArray ?: throw Unavailable()
            val bound = if (edge) edgeCount else nodeCount
            if (rows.size > bound) throw Unavailable()
            val result = rows.map { (it as? JsonPrimitive)?.takeUnless { number -> number.isString }?.intOrNull?.takeIf { number -> number in 0 until bound } ?: throw Unavailable() }
            if (result.zipWithNext().any { (a, b) -> a >= b }) throw Unavailable()
            return result
        }

        private suspend fun row(ordinal: Int, edge: Boolean = false): JsonObject {
            val count = if (edge) edgeCount else nodeCount
            if (ordinal !in 0 until count) throw Unavailable()
            val keys = if (edge) edgePages else nodePages
            val digest = keys[ordinal / PAGE_SIZE]
            val newPage = digest !in pages
            val rows = page(digest)["rows"] as? JsonArray ?: throw Unavailable()
            if (rows.size != minOf(PAGE_SIZE, count - ordinal / PAGE_SIZE * PAGE_SIZE)) throw Unavailable()
            if (newPage) {
                if (edge) decodedEdges += rows.size else decodedNodes += rows.size
            }
            return rows[ordinal % PAGE_SIZE] as? JsonObject ?: throw Unavailable()
        }

        private suspend fun node(id: String): JsonObject {
            val ids = posting("id:$id")
            if (ids.size != 1) throw Unavailable()
            return row(ids.single())
        }

        suspend fun query(arguments: JsonObject): JsonObject? {
            val action = arguments.text("action")
            val extra = mutableMapOf<String, JsonElement>()
            val nodes: List<JsonObject>
            val edges: List<JsonObject>
            if (action == "query") {
                val query = arguments.text("query").trim().take(2000)
                if (query.length < 3) return null
                for (option in listOf("indexed_only", "include_dotfiles")) {
                    require(arguments[option] == null || arguments[option] in setOf(JsonPrimitive(true), JsonPrimitive(false))) { "$option must be a boolean." }
                }
                val indexedOnly = arguments["indexed_only"] != JsonPrimitive(false)
                val includeDotfiles = arguments["include_dotfiles"] == JsonPrimitive(true)
                fun eligible(node: JsonObject) = (!indexedOnly || node["indexed"] == JsonPrimitive(true)) && (includeDotfiles || node.text("path").split('/').none { it.startsWith('.') })
                val queryGrams = grams(query).distinct()
                val selectedGrams = queryGrams.filterIndexed { index, _ -> index % maxOf(1, queryGrams.size / 8) == 0 }.take(8)
                var candidates: Set<Int>? = null
                for (gram in selectedGrams) {
                    val values = posting("gram:$gram").toSet()
                    candidates = candidates?.intersect(values) ?: values
                    if (candidates.isEmpty()) return null // Typo/term expansion remains the canonical fallback.
                }
                val matches = mutableListOf<JsonObject>()
                for (ordinal in candidates.orEmpty().sorted()) {
                    val item = row(ordinal)
                    if (eligible(item) && (item.text("qualified").contains(query, true) || item.text("path").contains(query, true))) matches += item
                }
                if (matches.isEmpty()) return null
                val edgeOrdinals = sortedSetOf<Int>()
                for (match in matches) edgeOrdinals += posting("incident:${match.text("id")}", edge = true)
                val eligibleEdges = mutableListOf<JsonObject>()
                for (ordinal in edgeOrdinals) {
                    val edge = row(ordinal, edge = true)
                    if (eligible(node(edge.text("source"))) && eligible(node(edge.text("target")))) eligibleEdges += edge
                }
                nodes = PhoneRepositoryGraph.queryNodes(matches, query, eligibleEdges).first
                val order = nodes.mapIndexed { index, node -> node.text("id") to index }.toMap()
                edges = eligibleEdges.sortedWith(compareBy<JsonObject> { minOf(order[it.text("source")] ?: Int.MAX_VALUE, order[it.text("target")] ?: Int.MAX_VALUE) }.thenBy { if (it.text("relation") in setOf("call_candidate", "import_candidate")) 0 else 1 }.thenBy { it.text("source") }.thenBy { it.text("target") })
                extra["search_strategy"] = JsonPrimitive("LITERAL")
                extra["indexed_only"] = JsonPrimitive(indexedOnly)
                extra["include_dotfiles"] = JsonPrimitive(includeDotfiles)
                // Exact filtered count is retained in the generation, without loading node rows.
                val counts = manifest["eligibility"] as? JsonObject ?: throw Unavailable()
                val countKey = "${if (indexedOnly) 1 else 0}${if (includeDotfiles) 1 else 0}"
                extra["filtered_nodes"] = JsonPrimitive(nodeCount - counts.number(countKey, nodeCount))
                extra["ranking"] = JsonPrimitive("RELEVANCE_EDGE_DEGREE_INDEXED")
                extra["query_scope"] = JsonPrimitive(if (indexedOnly) "INDEXED_SOURCE_CANDIDATES" else "TREE_AND_SOURCE_CANDIDATES")
            } else {
                val symbol = arguments.text("symbol").take(4000).ifBlank { arguments.text("source") }
                val ids = posting("id:$symbol").ifEmpty { posting("match:$symbol") }
                val selected = ids.map { row(it) }
                val selectedOrdinals = ids.toMutableSet()
                if (action != "node") {
                    for (item in selected) {
                        if (item.text("kind") == "file") selectedOrdinals += posting("path:${item.text("path")}")
                        if (item.text("kind") == "directory") selectedOrdinals += posting("directory:${item.text("path")}")
                    }
                }
                val edgeOrdinals = sortedSetOf<Int>()
                val prefix = when (action) {
                    "callers" -> "in"
                    "callees" -> "out"
                    else -> "incident"
                }
                for (ordinal in selectedOrdinals) edgeOrdinals += posting("$prefix:${row(ordinal).text("id")}", edge = true)
                edges = edgeOrdinals.map { row(it, edge = true) }
                val resultOrdinals = selectedOrdinals.toMutableSet()
                for (edge in edges) {
                    resultOrdinals += posting("id:${edge.text("source")}")
                    resultOrdinals += posting("id:${edge.text("target")}")
                }
                nodes = if (action == "node") selected + (resultOrdinals - selectedOrdinals).sorted().map { row(it) } else resultOrdinals.sorted().map { row(it) }
                if (action == "node") extra["candidates"] = JsonArray(selected) else extra["relationship_scope"] = JsonPrimitive("LEXICAL_CALL_CANDIDATES")
            }
            extra["query_index"] = buildJsonObject {
                put("version", VERSION)
                put("pages_read", pages.size)
                put("node_rows_decoded", decodedNodes)
                put("edge_rows_decoded", decodedEdges)
            }
            val actualBase = JsonObject(base + ("status" to JsonPrimitive(if (nodes.isEmpty()) "NOT_FOUND_IN_INDEX" else "INDEXED")))
            val identity = PhoneRepositoryGraph.queryIdentity(arguments)
            return if (action == "query") PhoneGraphQueryPage.render(actualBase, nodes, edges, arguments, snapshot, identity, extra) else PhoneRepositoryGraph.page(actualBase, nodes, edges, arguments, snapshot, identity, extra)
        }
    }

    private fun grams(text: String): List<String> {
        val folded = text.map { it.uppercaseChar().lowercaseChar() }.joinToString("")
        return folded.windowed(3).distinct()
    }

    private fun bucket(term: String) = (term.hashCode() and Int.MAX_VALUE) % BUCKETS
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.number(key: String, maximum: Int): Int = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in 0..maximum } ?: throw Unavailable()
    private fun JsonObject.digests(key: String, count: Int): List<String> {
        val rows = get(key) as? JsonArray ?: throw Unavailable()
        if (rows.size != count) throw Unavailable()
        return rows.map { (it as? JsonPrimitive)?.takeIf { value -> value.isString && value.content.matches(Regex("[a-f0-9]{64}")) }?.content ?: throw Unavailable() }
    }
}
