package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Collect a large PR once per pinned pair. Only file metadata and hunk positions survive each page. */
internal object GitHubReviewInventory {
    const val MIN_FILES = 300
    private const val LEGACY_PAGE_SIZE = 50
    private const val PAGE_SIZE = 100
    private val collectionLocks = Array(64) { Mutex() }

    suspend fun <T> withCollectionLock(scope: String, collect: suspend () -> T): T =
        collectionLocks[scope.hashCode().ushr(1) % collectionLocks.size].withLock { collect() }

    private const val SAMPLE_SIZE = 8
    private const val SCHEMA = "github.pr-review-inventory.v1"
    private val sha = Regex("[a-f0-9]{40}")
    private val digest = Regex("[a-f0-9]{64}")
    private val source = Regex("(?i)\\.(kt|kts|java|py|js|jsx|ts|tsx|go|rs|c|cc|cpp|h|swift|sh|sql)$")
    private val test = Regex("(?i)(?:^|/)(?:tests?|androidTest)/|(?:tests?|spec)\\.[^.]+$|(?:^|/)test_")
    private val hunk = Regex("(?m)^@@ -[0-9]+(?:,[0-9]+)? \\+[0-9]+(?:,[0-9]+)? @@")
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull

    private fun reject(reason: String): Nothing = throw GitHubReadValidation(
        "GITHUB_PAGINATION_INCOMPLETE",
        buildJsonObject {
            put("reason", reason)
            put("complete", false)
        }
    )

    suspend fun collect(
        repository: String,
        pull: Int,
        base: String,
        head: String,
        maxNewPages: Int = Int.MAX_VALUE,
        preferredPageSize: Int = PAGE_SIZE,
        metadata: suspend () -> JsonObject,
        page: suspend (Int, Int) -> JsonArray,
        load: suspend (String) -> JsonObject?,
        save: suspend (String, JsonObject) -> Unit,
        checkAuthority: suspend () -> Unit
    ): JsonObject {
        require(pull > 0 && sha.matches(base) && sha.matches(head) && maxNewPages > 0 && preferredPageSize in setOf(LEGACY_PAGE_SIZE, PAGE_SIZE))
        suspend fun observePair(): Int {
            checkAuthority()
            val pr = metadata()
            fun matches(field: String, revision: String): Boolean {
                val ref = pr[field] as? JsonObject ?: return false
                return ref.text("sha") == revision && (ref["repo"] as? JsonObject)?.text("full_name").equals(repository, true)
            }
            if (pr.number("number") != pull || !matches("head", head) || !matches("base", base)) {
                val observedHead = (pr["head"] as? JsonObject)?.text("sha").orEmpty()
                val observedBase = (pr["base"] as? JsonObject)?.text("sha").orEmpty()
                val samePull = pr.number("number") == pull &&
                    sha.matches(observedHead) &&
                    sha.matches(observedBase) &&
                    matches("head", observedHead) &&
                    matches("base", observedBase)
                throw GitHubReadValidation(
                    "EVIDENCE_REVISION_MISMATCH",
                    buildJsonObject {
                        put("message", "Refresh the PR revision pair before resuming its file inventory.")
                        put("pull_number", pull)
                        put("retry_same_inventory", false)
                        put("next_action", "REFRESH_PR_METADATA")
                        // Only a matching repository and pull can supply a hint.
                        // This observation never changes the accepted revision.
                        if (samePull) {
                            put("observed_head_sha", observedHead)
                            put("observed_base_sha", observedBase)
                        }
                    }
                )
            }
            val total = pr.number("changed_files")?.takeIf { it >= 0 } ?: reject("PR_FILE_COUNT_OUTSIDE_REST_COVERAGE")
            if (total > GitHubPullFileInventory.REST_LIMIT) {
                throw GitHubReadValidation(
                    "GITHUB_PAGINATION_INCOMPLETE",
                    buildJsonObject {
                        put("reason", "PR_FILE_COUNT_OUTSIDE_REST_COVERAGE")
                        put("complete", false)
                        put("file_inventory_complete", false)
                        put("observed_files_total", total)
                        put("rest_file_limit", GitHubPullFileInventory.REST_LIMIT)
                        put("pull_number", pull)
                        put("base_sha", base)
                        put("head_sha", head)
                        put("retry_same_inventory", false)
                        put("next_action", "PINNED_COMPARISON_OR_TARGETED_SOURCE")
                        put("message", "The observed changed-file count exceeds REST coverage. Preserve the pinned pair, use an authorized Git/tree comparison or targeted source reads, and do not claim complete inventory coverage without proof.")
                    }
                )
            }
            return total
        }
        val total = observePair()
        fun scope(size: Int) = "$SCHEMA|$repository|$pull|$base|$head|$total|$size"
        fun key(size: Int) = GitHubRepositoryStateStore.digest("${scope(size)}|checkpoint-v2")
        fun restore(checkpoint: JsonObject?, size: Int): JsonObject? {
            val body = checkpoint?.get("body") as? JsonObject ?: return null
            return body.takeIf { state ->
                val hashes = state["pages"] as? JsonArray ?: return@takeIf false
                val index = state.text("path_index")
                state.text("scope") == key(size) &&
                    checkpoint.text("digest") == GitHubRepositoryStateStore.digest(state.toString()) &&
                    hashes.size in 1..maxOf(1, (total + size - 1) / size) &&
                    hashes.all { it is JsonPrimitive && it.isString && digest.matches(it.content) } &&
                    index.length == minOf(total, hashes.size * size) * 64 &&
                    validIndex(index) &&
                    listOf("sample", "incident_sample").all { name ->
                        val rows = state[name] as? JsonArray
                        rows != null &&
                            rows.size <= SAMPLE_SIZE &&
                            rows.all { row ->
                                row is JsonObject && validPath(row.text("filename")) && indexed(index, GitHubRepositoryStateStore.digest(row.text("filename")))
                            }
                    }
            }
        }
        // A running 50-file inventory keeps its original page identity after an
        // app update. New inventories use GitHub's bounded 100-file page size.
        val restoredPage = if (maxNewPages < Int.MAX_VALUE) {
            listOf(preferredPageSize, LEGACY_PAGE_SIZE).distinct().firstNotNullOfOrNull { size ->
                restore(load(key(size)), size)?.let { size to it }
            }
        } else {
            null
        }
        val pageSize = restoredPage?.first ?: preferredPageSize
        val restored = restoredPage?.second
        val scope = scope(pageSize)
        val lastPage = maxOf(1, (total + pageSize - 1) / pageSize)
        val checkpointKey = key(pageSize)
        val pages = (restored?.get("pages") as? JsonArray).orEmpty().map { (it as JsonPrimitive).content }.toMutableList()
        val prefixCount = minOf(total, pages.size * pageSize)
        val pathIndex = restored?.text("path_index").orEmpty()
        val addedPaths = mutableSetOf<String>()
        val files = (restored?.get("sample") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().toMutableList()
        val incidentFiles = (restored?.get("incident_sample") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().toMutableList()
        suspend fun saveProgress() {
            if (maxNewPages == Int.MAX_VALUE || pages.size == (restored?.get("pages") as? JsonArray)?.size) return
            val state = buildJsonObject {
                put("scope", checkpointKey)
                put("pages", JsonArray(pages.map(::JsonPrimitive)))
                put("path_index", mergePathIndex(pathIndex, addedPaths))
                put("sample", JsonArray(sample(files)))
                put("incident_sample", JsonArray(incidentSample(incidentFiles)))
            }
            save(
                checkpointKey,
                buildJsonObject {
                    put("body", state)
                    put("digest", GitHubRepositoryStateStore.digest(state.toString()))
                }
            )
        }
        var fetched = 0
        for (number in pages.size + 1..lastPage) {
            checkAuthority()
            val key = GitHubRepositoryStateStore.digest("$scope|$number")
            val expected = (total - (number - 1) * pageSize).coerceIn(0, pageSize)
            val cached = load(key)
            val cachedRows = cached?.get("files") as? JsonArray
            fun consistent(rows: JsonArray): Boolean {
                val paths = rows.map { (it as? JsonObject)?.text("filename").orEmpty() }
                return paths.size == expected && paths.all { validPath(it) } && paths.distinct().size == paths.size
            }
            val rows = if (cachedRows != null &&
                cached.text("identity") == key &&
                consistent(cachedRows) &&
                cached.text("digest") == GitHubRepositoryStateStore.digest(cachedRows.toString())
            ) {
                cachedRows
            } else {
                if (fetched == maxNewPages) {
                    if (observePair() != total) reject("PR_CHANGED_DURING_READ")
                    checkAuthority()
                    saveProgress()
                    return buildJsonObject {
                        put("base_sha", base)
                        put("head_sha", head)
                        put("pull_number", pull)
                        put("files_total", total)
                        put("incident_sample", JsonArray(incidentSample(incidentFiles)))
                        put("verified_paths", prefixCount + addedPaths.size)
                        put("inventory_after_page", number - 1)
                        put("inventory_page_size", pageSize)
                        put("file_inventory_complete", false)
                        put("source_review_verified", false)
                    }
                }
                val raw = page(number, pageSize)
                fetched++
                if (raw.size != expected) reject("INCONSISTENT_PR_FILE_PAGE")
                val projected = JsonArray(raw.map { project(it as? JsonObject ?: reject("INVALID_PR_FILE")) })
                if (!consistent(projected) ||
                    projected.any {
                        val hash = GitHubRepositoryStateStore.digest((it as JsonObject).text("filename"))
                        hash in addedPaths || indexed(pathIndex, hash)
                    }
                ) {
                    reject("DUPLICATE_OR_INVALID_PR_PATH")
                }
                if (observePair() != total) reject("PR_CHANGED_DURING_READ")
                save(
                    key,
                    buildJsonObject {
                        put("identity", key)
                        put("files", projected)
                        put("digest", GitHubRepositoryStateStore.digest(projected.toString()))
                    }
                )
                projected
            }
            for (entry in rows) {
                val file = entry as? JsonObject ?: reject("INVALID_PR_FILE")
                val hash = GitHubRepositoryStateStore.digest(file.text("filename"))
                if (indexed(pathIndex, hash) || !addedPaths.add(hash)) reject("DUPLICATE_OR_INVALID_PR_PATH")
                files += file
                if (incidentCandidate(file.text("filename"))) incidentFiles += file
            }
            pages += GitHubRepositoryStateStore.digest(rows.toString())
        }
        if (observePair() != total || prefixCount + addedPaths.size != total) reject("INCOMPLETE_PR_FILE_INVENTORY")
        checkAuthority()
        saveProgress()
        val sample = sample(files)
        return buildJsonObject {
            put("owner", repository.substringBefore('/'))
            put("repo", repository.substringAfter('/'))
            put("base_sha", base)
            put("head_sha", head)
            put("files_total", total)
            put("files", JsonArray(sample))
            put("incident_sample", JsonArray(incidentSample(incidentFiles)))
            put("file_inventory_complete", true)
            put("has_more", false)
            put(
                "review_inventory",
                buildJsonObject {
                    put("schema", SCHEMA)
                    put("repository", repository)
                    put("pull_number", pull)
                    put("base_sha", base)
                    put("head_sha", head)
                    put("expected_paths", total)
                    put("unique_paths", prefixCount + addedPaths.size)
                    put("page_size", pageSize)
                    put("pages_verified", pages.size)
                    put("pages_fetched_this_attempt", fetched)
                    put("inventory_sha256", GitHubRepositoryStateStore.digest(scope + "|" + pages.joinToString("|")))
                    put("sampled_paths", sample.size)
                    put("projection", "RANKED_FILE_METADATA")
                    put("source_review_verified", false)
                }
            )
        }
    }

    private fun validIndex(index: String): Boolean {
        var previous = ""
        for (offset in index.indices step 64) {
            val key = index.substring(offset, offset + 64)
            if (!digest.matches(key) || key <= previous) return false
            previous = key
        }
        return true
    }

    /** Binary search over fixed-width SHA-256 keys without hydrating the old file rows. */
    private fun indexed(index: String, key: String): Boolean {
        var low = 0
        var high = index.length / 64 - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val order = index.substring(mid * 64, mid * 64 + 64).compareTo(key)
            if (order == 0) return true
            if (order < 0) low = mid + 1 else high = mid - 1
        }
        return false
    }

    private fun mergePathIndex(index: String, additions: Set<String>): String = buildString(index.length + additions.size * 64) {
        var offset = 0
        for (key in additions.sorted()) {
            while (offset < index.length && index.substring(offset, offset + 64) < key) {
                append(index, offset, offset + 64)
                offset += 64
            }
            append(key)
        }
        append(index, offset, index.length)
    }

    private val incidentPath = Regex("(?i)(?:GitHub(?:Review|Evidence|Verified|Execution|Claim|Task|Read|Checklist|PrRead|RunIncident)|Diagnostic(?:Capture|Database|Failure)|StagedChatDebug|ToolReportDiagnostic|ChatRepositoryImpl|IssueReportIncident)")
    fun incidentCandidate(path: String): Boolean = incidentPath.containsMatchIn(path.substringAfterLast('/'))
    private fun incidentSample(files: List<JsonObject>): List<JsonObject> = sample(files.filter { incidentCandidate(it.text("filename")) })

    private fun sample(files: List<JsonObject>): List<JsonObject> {
        val ranked = files.sortedWith(
            compareByDescending<JsonObject> { source.containsMatchIn(it.text("filename")) }
                .thenByDescending { it.number("changes") ?: 0 }.thenBy { it.text("filename") }
        )
        return (listOfNotNull(ranked.firstOrNull { !test.containsMatchIn(it.text("filename")) }, ranked.firstOrNull { test.containsMatchIn(it.text("filename")) }) + ranked)
            .distinctBy { it.text("filename") }.take(SAMPLE_SIZE)
    }

    /** A cursor changes the next attempt identity. It never authorizes skipping a cached page. */
    fun progressPage(result: JsonObject, pull: Int, base: String, head: String, total: Int?): Int? {
        val after = result.number("inventory_after_page") ?: return null
        val pageSize = (if ("inventory_page_size" in result) result.number("inventory_page_size") else LEGACY_PAGE_SIZE)
            ?.takeIf { it in setOf(LEGACY_PAGE_SIZE, PAGE_SIZE) } ?: return null
        if (total == null ||
            total !in 1..GitHubPullFileInventory.REST_LIMIT ||
            after !in 1..((total - 1) / pageSize) ||
            result.number("verified_paths") != after * pageSize ||
            result.number("files_total") != total ||
            result.number("pull_number") != pull ||
            result.text("base_sha") != base ||
            result.text("head_sha") != head ||
            result["file_inventory_complete"] != JsonPrimitive(false)
        ) {
            return null
        }
        return after
    }

    private fun validPath(path: String) = path.isNotEmpty() &&
        path.length <= 4096 &&
        !path.startsWith('/') &&
        path.none(Char::isISOControl) &&
        path.split('/').none { it in setOf("", ".", "..") }

    private fun project(row: JsonObject): JsonObject {
        val path = row.text("filename")
        if (!validPath(path) || row.text("status") !in setOf("added", "modified", "removed", "renamed", "copied", "changed", "unchanged")) reject("INVALID_PR_FILE")
        if (row.text("status") == "renamed" && !validPath(row.text("previous_filename"))) reject("INVALID_PR_RENAME")
        return buildJsonObject {
            put("filename", path)
            put("status", row.getValue("status"))
            if (row.text("status") == "renamed") put("previous_filename", row.getValue("previous_filename"))
            row.number("changes")?.takeIf { it >= 0 }?.let { put("changes", it) }
            val headers = hunk.findAll(row.text("patch")).take(4).map { it.value }.joinToString("\n")
            if (headers.isNotEmpty()) put("hunk_headers", headers)
        }
    }

    /** The locally issued request and its two immutable pins must agree with the producer's manifest. */
    fun verifiedTotal(args: JsonObject, result: JsonObject, repository: String): Int? {
        val manifest = result["review_inventory"] as? JsonObject ?: return null
        val total = manifest.number("expected_paths")?.takeIf { it in 0..GitHubPullFileInventory.REST_LIMIT } ?: return null
        val files = result["files"] as? JsonArray ?: return null
        val pageSize = manifest.number("page_size")?.takeIf { it in setOf(LEGACY_PAGE_SIZE, PAGE_SIZE) } ?: return null
        if (manifest.text("schema") != SCHEMA ||
            !manifest.text("repository").equals(repository, true) ||
            !"${result.text("owner")}/${result.text("repo")}".equals(repository, true) ||
            args["review_inventory"] != JsonPrimitive(true) ||
            args.number("pull_number") != manifest.number("pull_number") ||
            (manifest.number("pull_number") ?: 0) <= 0 ||
            !sha.matches(manifest.text("base_sha")) ||
            !sha.matches(manifest.text("head_sha")) ||
            args["expected_base_sha"] != manifest["base_sha"] ||
            args["expected_head_sha"] != manifest["head_sha"] ||
            result["head_sha"] != manifest["head_sha"] ||
            result["base_sha"] != manifest["base_sha"] ||
            manifest.number("unique_paths") != total ||
            result.number("files_total") != total ||
            manifest.number("pages_verified") != maxOf(1, (total + pageSize - 1) / pageSize) ||
            !digest.matches(manifest.text("inventory_sha256")) ||
            manifest.number("sampled_paths") != files.size ||
            files.size != minOf(total, SAMPLE_SIZE) ||
            files.map { (it as? JsonObject)?.text("filename").orEmpty() }.let { paths -> paths.any { !validPath(it) } || paths.distinct().size != paths.size }
        ) {
            return null
        }
        return total
    }
}
