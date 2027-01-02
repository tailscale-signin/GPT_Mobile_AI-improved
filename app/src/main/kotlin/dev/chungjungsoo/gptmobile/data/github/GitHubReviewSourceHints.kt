package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Source locations guide a new authorized read; neither search previews nor map nodes prove review. */
internal object GitHubReviewSourceHints {
    private const val MAX_RECEIPTS = 128
    private const val MAX_LOCATIONS = 2048
    private const val MAX_LOCATIONS_PER_FILE = 8
    private val sha = Regex("[a-fA-F0-9]{40}")
    private val identifier = Regex("[A-Za-z_][A-Za-z_0-9]{2,159}")

    data class File(val revision: String, val path: String)
    data class Location(val line: Int, val score: Int)
    data class Index(val files: Map<File, List<Location>>, val receipts: Int, val bounded: Boolean) {
        fun locations(revision: String, path: String): List<Location> = files[File(revision.lowercase(), path)].orEmpty()
        fun score(revision: String, path: String): Int = locations(revision, path).maxOfOrNull { it.score } ?: 0
    }

    private val windowsRunner = Regex("[A-Z]:/a/_temp/.+", RegexOption.IGNORE_CASE)

    // CI logs can omit the leading dollar sign when a shell variable is rendered.
    // Match complete root segments. Keep repository paths such as src/RUNNER_TEMP
    // eligible and let ordinary validation reject traversal or malformed paths.
    fun runnerTempPath(path: String): Boolean {
        if (path.length > 1024 || path.any(Char::isISOControl)) return false
        val normalized = path.trim().replace('\\', '/').removePrefix("./")
        val root = normalized.substringBefore('/')
        val tail = normalized.substringAfter('/', "")
        if (tail.isEmpty() || tail.split('/').any { it.isBlank() || it == "." || it == ".." }) return false
        if (root.startsWith("\${{") && root.endsWith("}}")) {
            val expression = root.drop(3).dropLast(2).trim()
            return expression.equals("runner.temp", ignoreCase = true) || expression.equals("env.RUNNER_TEMP", ignoreCase = true)
        }
        return when (root) {
            "RUNNER_TEMP", "\$RUNNER_TEMP", "\${RUNNER_TEMP}" -> true
            else -> root.equals("%RUNNER_TEMP%", ignoreCase = true) ||
                root.equals("\$env:RUNNER_TEMP", ignoreCase = true) ||
                normalized.startsWith("/home/runner/work/_temp/") ||
                normalized.startsWith("/Users/runner/work/_temp/") ||
                normalized.startsWith("/__w/_temp/") ||
                windowsRunner.matches(normalized)
        }
    }

    /**
     * Literal locations in an already authorized CI observation are direct read
     * candidates even when the phone index has no source. The caller supplies and
     * validates the repository/head; a location is neither source nor cause proof.
     */
    fun exactSourceLocations(result: JsonObject, ciObservation: Boolean = false): List<JsonObject> {
        val extensions = "(?:kt|kts|java|py|js|jsx|ts|tsx|rs|go|c|cc|cpp|h|hpp|swift|sh|bash|yml|yaml|toml|json|gradle)"
        // Require a complete path token. For example .js must not match the start
        // of .json or .jsx, and a source map is not its associated source file.
        val literal = Regex("(?<![A-Za-z0-9_./:~\\\\-])(?:\\./)?([A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.$-]+)+\\.$extensions)(?![\\p{L}\\p{N}_/$\\\\-]|\\.[\\p{L}\\p{N}_$.-])(?:[:(]([1-9][0-9]{0,8}))?")
        val rootScript = Regex("(?:^|\\s)(?:python[23]?|bash|sh|node|ruby)\\s+(?:\\./)?([A-Za-z0-9_.$-]+\\.$extensions)(?=\\s|$)")
        data class Candidate(val start: Int, val explicitLine: Boolean)
        val locations = linkedMapOf<String, Candidate>()
        var visited = 0
        var inspectedCharacters = 0
        fun add(path: String, line: Int? = null, bare: Boolean = false) {
            // CI upload manifests, redirects and commands often list generated files, such as
            // --output build/report.json. They are not in the repository. Only
            // use a location in that directory when an annotation or line points
            // to source. Explicit requests outside CI keep the exact path.
            if (ciObservation && bare && (path.startsWith("artifacts/") || "build" in path.split('/').dropLast(1))) return
            if ((locations.size >= 16 && path !in locations) ||
                path.length > 1024 ||
                runnerTempPath(path) ||
                path.startsWith('/') ||
                '\\' in path ||
                path.any(Char::isISOControl) ||
                path.split('/').any { it in setOf("", ".", "..", ".git") } ||
                !Regex("(?i)\\.$extensions$").containsMatchIn(path)
            ) {
                return
            }
            val explicit = line?.takeIf { it > 0 }
            val prior = locations[path]
            // A filename mentioned in a command is weaker than a later exact
            // line annotation. Preserve the first precise observation, but
            // upgrade a header-only candidate when its location becomes known.
            if (prior == null || !prior.explicitLine && explicit != null) {
                locations[path] = Candidate(((explicit ?: 1) - 8).coerceAtLeast(1), explicit != null)
            }
        }
        fun walk(value: JsonElement, depth: Int) {
            if (depth > 12 || visited++ >= 2048 || inspectedCharacters >= 64 * 1024) return
            when (value) {
                is JsonObject -> {
                    val line = value.number("start_line") ?: value.number("line")
                    for (key in listOf("source_path", "path", "filename")) {
                        value.text(key).takeIf(String::isNotBlank)?.let {
                            add(it, line, bare = key == "path" && line == null)
                        }
                    }
                    for ((key, child) in value) {
                        if (child is JsonObject || child is JsonArray) {
                            walk(child, depth + 1)
                        } else if (key in setOf("text", "excerpt", "command", "command_line", "run", "script", "message") && child is JsonPrimitive && child.isString) {
                            val text = child.content.take(minOf(8192, 64 * 1024 - inspectedCharacters))
                            inspectedCharacters += text.length
                            literal.findAll(text).take(32).forEach {
                                val sourceLine = it.groupValues[2].toIntOrNull()
                                add(it.groupValues[1], sourceLine, bare = sourceLine == null)
                            }
                            if (key in setOf("command", "command_line", "run", "script")) rootScript.findAll(text).take(4).forEach { add(it.groupValues[1]) }
                        }
                    }
                }
                is JsonArray -> value.take(256).forEach { walk(it, depth + 1) }
                else -> Unit
            }
        }
        walk(result, 0)
        return locations.map { (path, candidate) ->
            val start = candidate.start
            buildJsonObject {
                put("path", path)
                put("start_line", start)
                put("end_line", (start.toLong() + 159).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            }
        }
    }

    fun collect(
        task: String,
        receipts: Map<String, JsonObject>,
        candidates: Map<File, String?>,
        repository: String,
        binding: String?
    ): Index {
        val targets = candidates.mapKeys { (file, _) -> file.copy(revision = file.revision.lowercase()) }
        val revisions = targets.keys.mapTo(hashSetOf()) { it.revision }
        val symbols = identifier.findAll(task.take(64 * 1024)).mapTo(hashSetOf()) { it.value.lowercase() }
        val terms = GitHubContextTerms.terms(task.take(64 * 1024))
        val rows = receipts.values.filter { row ->
            row["trusted"] == JsonPrimitive(true) &&
                row["success"] == JsonPrimitive(true) &&
                row["verification_eligible"] == JsonPrimitive(true) &&
                row.text("repository").equals(repository, true) &&
                (binding == null || row.text("binding") == binding) &&
                row["repository_role"] != JsonPrimitive("READ_SOURCE") &&
                row.text("tool").githubOperationFamily() in setOf("github_search", "repository_graph")
        }
        val locations = linkedMapOf<File, MutableList<Location>>()
        val blobs = mutableMapOf<File, String>()
        val conflicts = mutableSetOf<File>()
        var count = 0
        var bounded = rows.size > MAX_RECEIPTS
        var inspected = 0
        fun add(revision: String, path: String, blob: String, line: Int?, name: String) {
            val file = File(revision.lowercase(), path)
            if (file !in targets ||
                !sha.matches(blob) ||
                line == null ||
                line !in 1..Int.MAX_VALUE - 2000 ||
                targets[file]?.takeIf(sha::matches)?.let { !it.equals(blob, true) } == true
            ) {
                return
            }
            val previous = blobs.putIfAbsent(file, blob.lowercase())
            if (previous != null && !previous.equals(blob, true)) {
                conflicts += file
                return
            }
            if (count >= MAX_LOCATIONS) {
                bounded = true
                return
            }
            val score = (if (name.length >= 3 && name.lowercase() in symbols) 24 else 0) +
                GitHubContextTerms.terms(name, 32).count { it in terms }.coerceAtMost(4) * 2
            locations.getOrPut(file) { mutableListOf() } += Location(line, score)
            count++
        }
        for (receipt in rows.takeLast(MAX_RECEIPTS)) {
            val args = receipt["arguments"] as? JsonObject ?: continue
            val source = GitHubSemanticSummary.data(receipt["result"] as? JsonObject ?: continue)
            val search = receipt.text("tool").githubOperationFamily() == "github_search"
            val identity = if (search) source else source["graph"] as? JsonObject ?: continue
            val revision = identity.text("commit_sha").takeIf(sha::matches) ?: continue
            if (revision.lowercase() !in revisions ||
                listOf(args.text("commit_sha"), receipt.text("source_head_sha")).any { it.isNotEmpty() && !it.equals(revision, true) } ||
                identity.text("repository").let { it.isNotEmpty() && !it.equals(repository, true) } ||
                (("owner" in args || "repo" in args) && !"${args.text("owner")}/${args.text("repo")}".equals(repository, true))
            ) {
                continue
            }
            // Live issue searches and mutable map assertions cannot supply source locations.
            if (search &&
                (
                    args.text("commit_sha").let { !sha.matches(it) || !it.equals(revision, true) } ||
                        args.text("query").isBlank() ||
                        args.text("action") !in setOf("", "search", "search_repository", "search_code") ||
                        GitHubInspection.issueSearchQualifier.containsMatchIn(args.text("query"))
                    )
            ) {
                continue
            }
            inspected++
            if (search) {
                for (item in source.objects("items").take(256)) {
                    for (match in item.objects("matches").take(10)) {
                        val line = match.number("line") ?: continue
                        val context = match["context"] as? JsonObject
                        val declaration = context?.number("declaration_line")?.takeIf { it > 0 && it <= line && line.toLong() - it <= 80 }
                        add(revision, item.text("path"), item.text("sha"), declaration ?: line, context?.text("nearby_declaration").orEmpty())
                    }
                }
            } else {
                for (node in source.objects("nodes").take(256)) {
                    if (node.text("kind") in setOf("file", "directory") || node["indexed"] == JsonPrimitive(false)) continue
                    add(revision, node.text("path"), node.text("blob_sha"), node.number("line"), node.text("name"))
                }
            }
        }
        val selected = locations.filterKeys { it !in conflicts }.mapValues { (_, values) ->
            val unique = values.groupBy { it.line }.map { (_, at) -> at.maxBy { it.score } }
                .sortedWith(compareByDescending<Location> { it.score }.thenBy { it.line })
            if (unique.size > MAX_LOCATIONS_PER_FILE) bounded = true
            unique.take(MAX_LOCATIONS_PER_FILE)
        }
        return Index(selected, inspected, bounded)
    }

    private fun JsonObject.objects(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
}
