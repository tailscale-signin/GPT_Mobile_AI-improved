package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.GitHubSavedReadProgress
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Bounded, restart-safe source waves, never a claim that every changed file was reviewed. */
internal object GitHubReviewSourceQueue {
    /** Prepared task candidates identify a bounded window, never a branch or tool authority. */
    fun hydrationRecipe(name: String, owner: String, repository: String, candidate: JsonObject): JsonObject? {
        val path = (candidate["path"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val commit = (candidate["commit_sha"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val start = (candidate["start_line"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return null
        val end = (candidate["end_line"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return null
        if (name.githubOperationFamily() != "github_read" ||
            !commit.matches(Regex("[a-fA-F0-9]{40}")) ||
            path.isBlank() ||
            path.length > 1024 ||
            path.startsWith('/') ||
            '\\' in path ||
            path.any(Char::isISOControl) ||
            path.split('/').any { it in setOf("", ".", "..") } ||
            start <= 0 ||
            end < start ||
            end.toLong() - start >= WINDOW_LINES
        ) {
            return null
        }
        return buildJsonObject {
            put("tool", name)
            put(
                "arguments",
                buildJsonObject {
                    put("owner", owner)
                    put("repo", repository)
                    put("commit_sha", commit)
                    put(
                        "ranges",
                        JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("path", path)
                                    put("start_line", start)
                                    put("end_line", end)
                                }
                            )
                        )
                    )
                }
            )
        }
    }

    const val MAX_WINDOWS = 8
    private const val MAX_LOCAL_PAGES = 4
    private const val WINDOW_LINES = 160
    private const val MAX_HUNK_WINDOWS = 8
    private const val PREVIEW_LINES = 48
    private const val PREVIEW_WINDOWS = 2
    private val source = Regex("(?i)\\.(?:kt|kts|java|py|js|jsx|ts|tsx|go|rs|c|cc|cpp|h|swift|m|mm|rb|php|sh|sql)$")
    private val test = Regex("(?i)(?:^|/)(?:tests?|androidTest|testFixtures)(?:/|$)|(?:Test|Tests|Spec)\\.[a-z]+$|(?:^|/)test_[^/]+\\.[a-z]+$")
    private val hunk = Regex("(?m)^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@")

    /** A located production change is more useful than an unrelated file header. */
    internal fun reviewLocationPriority(row: JsonObject): Int {
        val path = row.text("filename")
        if (!source.containsMatchIn(path) || test.containsMatchIn(path)) return 0
        val located = hunk.containsMatchIn(row.text("patch").ifEmpty { row.text("hunk_headers") })
        val application = path.startsWith("app/src/main/") || path.startsWith("src/main/")
        return (if (located) 6 else 0) + (if (application) 3 else 0)
    }

    data class Work(val recipes: List<JsonObject>, val checkpoint: JsonObject)
    private data class Window(val revision: String, val path: String, val start: Int, val lines: Int, val selection: String)

    /** Exact requested/observed paths remain readable when a REST diff cannot be exhaustive. */
    fun targeted(task: String, receipts: Map<String, JsonObject>, base: String, head: String, repository: String, binding: String?): Work {
        val locations = GitHubReviewSourceHints.exactSourceLocations(buildJsonObject { put("text", task) }).toMutableList()
        for (row in receipts.values.toList().takeLast(128)) {
            // A source read returns its own start_line. Feeding it through the
            // context offset again would walk backwards by eight lines per turn.
            if (row.text("tool").githubOperationFamily() == "github_read") continue
            if (row["trusted"] != JsonPrimitive(true) ||
                row["success"] != JsonPrimitive(true) ||
                row["verification_eligible"] == JsonPrimitive(false) ||
                row["repository_role"] == JsonPrimitive("READ_SOURCE") ||
                !row.text("repository").equals(repository, true) ||
                binding != null &&
                row.text("binding") != binding
            ) {
                continue
            }
            val result = data(row)
            val revision = result.text("commit_sha").ifBlank { result.text("head_sha") }
            if (!revision.equals(head, true) || row.text("source_head_sha").let { it.isNotBlank() && !it.equals(head, true) }) continue
            locations += GitHubReviewSourceHints.exactSourceLocations(result, ciObservation = row.text("tool").githubOperationFamily() == "github_ci")
        }
        val paths = locations.distinctBy { it.text("path") }.take(16)
        val targets = buildJsonObject {
            put(
                "files",
                JsonArray(
                    paths.map { location ->
                        buildJsonObject {
                            put("filename", location.getValue("path"))
                            put("status", "inspection_target")
                            put("target_start_line", location.getValue("start_line"))
                        }
                    }
                )
            )
        }
        val work = plan(task, mapOf("targeted-paths" to buildJsonObject { put("result", targets) }), receipts, base, head, repository, binding)
        return work.copy(
            checkpoint = JsonObject(
                work.checkpoint + buildJsonObject {
                    put("policy", "TARGETED_SOURCE_WITHOUT_COMPLETE_DIFF")
                    put("inventory_complete", false)
                    put("changed_file_membership_verified", false)
                    put("exact_paths_available", paths.size)
                    put("scope", "Only requested or revision-bound observed source paths. These candidates do not establish changed-file membership or exhaustive PR/repository coverage. Each read still requires current authorization.")
                }
            )
        )
    }

    fun plan(task: String, comparison: Map<String, JsonObject>, receipts: Map<String, JsonObject>, base: String, head: String, repository: String, binding: String?, preview: Boolean = false): Work {
        val windowLines = if (preview) PREVIEW_LINES else WINDOW_LINES
        val maxWindows = if (preview) PREVIEW_WINDOWS else MAX_WINDOWS
        val integrationReview = Regex("(?i)github[ /-]+(?:integration|tools?|gateway)|gateway[ /-]+(?:integration|tools?)").containsMatchIn(task)
        val audit = GitHubRequestCompletion.interactionReview(task)
        val sampleHeaders = !preview &&
            audit &&
            GitHubRequestCompletion.informational(task) &&
            !GitHubInteractionComparison.requiresWholePullInventory(task) &&
            !GitHubAcceptanceContract.explicitlyExhaustive(GitHubTaskContinuity.request(task))
        val results = comparison.values.map(::data)
        val primary = results.flatMap { (it["files"] as? JsonArray).orEmpty() }
        val samples = if (audit) results.flatMap { (it["incident_sample"] as? JsonArray).orEmpty() } else emptyList()
        // An incident sample is a bounded projection. It must not shadow the
        // full comparison patch, even when it arrives in an earlier receipt.
        val files = (primary + samples).filterIsInstance<JsonObject>()
            .filter { validPath(it.text("filename")) }
            .groupBy { it.text("filename") }.values.map { candidates ->
                val first = candidates.first()
                val richest = candidates.filter { candidate ->
                    candidate.text("status") == first.text("status") &&
                        candidate.text("previous_filename") == first.text("previous_filename") &&
                        (first.text("sha").isBlank() || candidate.text("sha").isBlank() || candidate.text("sha") == first.text("sha"))
                }.maxWithOrNull(
                    compareBy<JsonObject> { hunk.containsMatchIn(it.text("patch")) }
                        .thenBy { hunk.findAll(it.text("patch").ifEmpty { it.text("hunk_headers") }).count() }
                ) ?: first
                JsonObject(first + richest.filterKeys { it in setOf("patch", "hunk_headers") })
            }
        val candidates = buildMap {
            for (row in files) {
                if (row.text("status") != "removed") put(GitHubReviewSourceHints.File(head, row.text("filename")), row.text("sha").ifBlank { null })
                if (row.text("status") != "added") put(GitHubReviewSourceHints.File(base, row.text("previous_filename").takeIf(::validPath) ?: row.text("filename")), null)
            }
        }
        val hints = GitHubReviewSourceHints.collect(task, receipts, candidates, repository, binding)
        val taskTerms = GitHubContextTerms.terms(task.take(64 * 1024))
        val explicitPaths = RepositorySourcePriority.resolve(files.map { it.text("filename") }, RepositorySourcePriority.requestPaths(task)).toSet()
        val ranks = files.associateWith { row ->
            val path = row.text("filename")
            (if (task.contains(path) || task.contains(path.substringAfterLast('/'))) 32 else 0) +
                (if (audit && (path.contains("/github/", true) || path.contains("/diagnostics/", true) || GitHubReviewInventory.incidentCandidate(path))) 16 else 0) +
                (if (audit) reviewLocationPriority(row) else 0) +
                (if (integrationReview && (path.contains("github", true) || path.contains("gateway", true))) 8 else 0) +
                (if (source.containsMatchIn(path)) 4 else 0) + (if (test.containsMatchIn(path)) 0 else 2) +
                GitHubContextTerms.terms(path.substringAfterLast('/'), 32).count { it in taskTerms }.coerceAtMost(4) * 3 +
                maxOf(hints.score(head, path), hints.score(base, row.text("previous_filename").takeIf(::validPath) ?: path)) -
                (if (path !in explicitPaths && RepositorySourcePriority.generatedOrVendored(path)) 64 else 0)
        }
        val ranked = files.sortedWith(compareByDescending<JsonObject> { ranks.getValue(it) }.thenBy { it.text("filename") })
        // Keep one relevant test in the seed without discarding task-named source.
        val ordered = if (preview) {
            // A small paired sample is preferable to exhausting a large inventory
            // without ever reading code. Do not sample non-source inventory rows.
            val candidates = ranked.filter { source.containsMatchIn(it.text("filename")) }
            val named = candidates.firstOrNull { it.text("filename") in explicitPaths }
            listOfNotNull(named ?: candidates.firstOrNull { it.text("status") == "modified" } ?: candidates.firstOrNull())
        } else {
            val targets = ranked.filter { source.containsMatchIn(it.text("filename")) && !test.containsMatchIn(it.text("filename")) }.take(2)
            val related = targets.flatMap { row -> GitHubSearchContext.related(row.text("filename"), ranked.map { it.text("filename") }).map { (it as JsonPrimitive).content } }.toSet()
            val tests = ranked.filter { test.containsMatchIn(it.text("filename")) }
            val candidateTest = tests.firstOrNull { it.text("filename") in related } ?: tests.firstOrNull()
            (ranked.take(2) + listOfNotNull(candidateTest) + ranked).distinctBy { it.text("filename") }
        }
        // Task-ranked retained locations lead a file's observed hunks. Nearby
        // locations share a window; unavailable metadata gets a small header
        // fallback, never an assertion that changed code was covered.
        var truncatedHunkSpans = 0
        val byFile = ordered.map { row ->
            val patch = row.text("patch").ifEmpty { row.text("hunk_headers") }
            val matches = hunk.findAll(patch).toList()
            val previous = row.text("previous_filename").takeIf(::validPath) ?: row.text("filename")
            // A location on either side ranks the same diff hunk on both sides.
            // Before/after previews must not silently pair unrelated regions.
            val priorities = matches.map { match ->
                listOf(1 to hints.locations(base, previous), 3 to hints.locations(head, row.text("filename"))).maxOf { (group, locations) ->
                    val line = match.groupValues[group].toIntOrNull()
                    val start = line?.minus(20)?.coerceAtLeast(1)
                    if (line == null || line < 1 || start == null) 0 else locations.filter { it.line.toLong() in start.toLong() until start.toLong() + windowLines }.maxOfOrNull { it.score + 1 } ?: 0
                }
            }
            fun windows(revision: String, path: String, group: Int): List<Window> {
                // The location already includes context. It is a head read target,
                // never evidence of a patch or of the same line on the other side.
                if (revision == head && row.text("status") == "inspection_target") {
                    val start = (row["target_start_line"] as? JsonPrimitive)?.intOrNull
                    if (start != null && start in 2..Int.MAX_VALUE - windowLines) {
                        return listOf(Window(revision, path, start, windowLines, "TARGET_LOCATION"))
                    }
                }
                // A hunk header describes a span, not just its first line.
                // Keep small nearby hunks together and advance through larger
                // spans in bounded windows. Never allocate from an unchecked count.
                val spans = matches.mapNotNull { match ->
                    val line = match.groupValues[group].toIntOrNull()?.takeIf { it in 1..Int.MAX_VALUE - windowLines }
                        ?: return@mapNotNull null
                    val rawCount = match.groupValues[group + 1]
                    val count = if (rawCount.isEmpty()) 1L else rawCount.toLongOrNull() ?: Long.MAX_VALUE
                    val end = minOf(line.toLong() + count.coerceIn(1L, Int.MAX_VALUE.toLong()) - 1, (Int.MAX_VALUE - windowLines).toLong()).toInt()
                    line to end
                }.distinct().sortedBy { it.first }
                val selected = mutableListOf<Int>()
                for ((line, end) in spans) {
                    val next = maxOf(line, selected.lastOrNull()?.plus(windowLines) ?: line)
                    if (next > end) continue
                    var start = if (next == line) (line - 20).coerceAtLeast(1) else next
                    // The initial context must not make adjacent windows overlap.
                    start = maxOf(start, selected.lastOrNull()?.plus(windowLines) ?: 1)
                    var emitted = 0
                    val limit = if (preview) 1 else MAX_HUNK_WINDOWS
                    while (start <= end && emitted < limit) {
                        selected += start
                        emitted++
                        start += windowLines
                    }
                    if (!preview && start <= end) truncatedHunkSpans++
                }
                val scores = IntArray(selected.size)
                for (index in matches.indices) {
                    if (priorities[index] == 0) continue
                    val line = matches[index].groupValues[group].toIntOrNull() ?: continue
                    val position = selected.binarySearch(line).let { if (it >= 0) it else -it - 2 }
                    if (position >= 0 && line.toLong() < selected[position].toLong() + windowLines) scores[position] = maxOf(scores[position], priorities[index])
                }
                val choices = selected.mapIndexed { index, start ->
                    val selection = if (hints.locations(revision, path).any { it.line in start until start + windowLines }) "RETAINED_SOURCE_LOCATION" else "PATCH_HUNK"
                    Window(revision, path, start, windowLines, selection) to scores[index]
                }.toMutableList()
                for (location in hints.locations(revision, path)) {
                    if (choices.any { (window, _) -> location.line in window.start until window.start + window.lines }) continue
                    choices += Window(revision, path, (location.line - 20).coerceAtLeast(1), windowLines, "RETAINED_SOURCE_LOCATION") to location.score + 1
                }
                val windows = choices.sortedWith(compareByDescending<Pair<Window, Int>> { it.second }.thenBy { it.first.start }).map { it.first }
                val bounded = windows.ifEmpty { listOf(Window(revision, path, 1, PREVIEW_LINES, "HEADER_FALLBACK")) }
                return if (preview) bounded.take(1) else bounded
            }
            val headWindows = if (row.text("status") == "removed") emptyList() else windows(head, row.text("filename"), 3)
            val baseWindows = if (row.text("status") == "added") emptyList() else windows(base, previous, 1)
            (0 until maxOf(headWindows.size, baseWindows.size)).map { index ->
                buildList {
                    headWindows.getOrNull(index)?.let(::add)
                    baseWindows.getOrNull(index)?.let(::add)
                }
            }
        }
        // Bucket actual windows into fair waves rather than scanning every
        // file for the largest file's hunk count. Index by immutable revision
        // and exact path so unrelated receipts never trigger full-window scans.
        val waves = mutableListOf<MutableList<Window>>()
        for (file in byFile) {
            file.forEachIndexed { index, windows ->
                if (index == waves.size) waves.add(mutableListOf())
                waves[index].addAll(windows)
            }
        }
        val windows = waves.flatten().distinct()
        val windowsByPath = windows.groupBy { it.revision to it.path }
        fun matchingWindows(args: JsonObject): Sequence<Window> {
            val revision = args.text("commit_sha")
            return (args["ranges"] as? JsonArray).orEmpty().asSequence().filterIsInstance<JsonObject>().flatMap { range ->
                windowsByPath[revision to range.text("path")].orEmpty().asSequence().filter { requestedWindow(range, it) }
            }
        }
        val roots = GitHubTestChecklist.paginationReceipts(receipts) { row ->
            val args = row["arguments"] as? JsonObject ?: JsonObject(emptyMap())
            row.text("tool").githubOperationFamily() == "github_read" &&
                row.text("repository") == repository &&
                (binding == null || row.text("binding") == binding) &&
                row["repository_role"] != JsonPrimitive("READ_SOURCE") &&
                args.text("commit_sha") in setOf(base, head) &&
                matchingWindows(args).any()
        }
        val attemptedWindows = roots.values.asSequence().mapNotNull { it["arguments"] as? JsonObject }.flatMap(::matchingWindows).toSet()
        fun attempted(window: Window) = window in attemptedWindows
        val unattempted = windows.filterNot(::attempted)
        // Advance past the initial seed while retaining the same task, revision pair
        // and caller-owned budget. A failed window stays a separate unresolved item.
        // The preview is bounded across successive comparison pages, even when a
        // newly observed path would rank higher than the original sample.
        val previewAttempts = if (preview) {
            receipts.values.count { row ->
                val args = row["arguments"] as? JsonObject
                row["trusted"] == JsonPrimitive(true) &&
                    row["verification_eligible"] != JsonPrimitive(false) &&
                    row.text("tool").githubOperationFamily() == "github_read" &&
                    row.text("repository") == repository &&
                    (binding == null || row.text("binding") == binding) &&
                    row["repository_role"] != JsonPrimitive("READ_SOURCE") &&
                    args?.text("commit_sha") in setOf(base, head) &&
                    (args?.get("ranges") as? JsonArray).orEmpty().any { range -> (range as? JsonObject)?.get("max_lines") == JsonPrimitive(PREVIEW_LINES) }
            }
        } else {
            0
        }
        // A metadata-only interaction audit otherwise walks every file header
        // across model turns. Reuse the same ranked seed after restore. Keep
        // explicit paths, located changes and their counterparts eligible even
        // outside the sample, and retain the complete unattempted count.
        val deferred = if (sampleHeaders) {
            byFile.asSequence().drop(RepositorySourcePriority.SAMPLE_FILES)
                .mapNotNull { it.singleOrNull() }
                .filter { pair -> pair.all { it.selection == "HEADER_FALLBACK" && it.path !in explicitPaths } }
                .flatten()
                .filterNot(::attempted)
                .toSet()
        } else {
            emptySet()
        }
        val pending = unattempted.asSequence().filterNot { it in deferred }.take((maxWindows - previewAttempts).coerceAtLeast(0)).toList()
        val selected = (windows.take(maxWindows).filter(::attempted) + pending).takeLast(maxWindows)

        // The cap bounds a single saved-result chain, not every source result
        // in the task. A completed or exhausted view must not starve an
        // independent view. Only exact issued cursors can enter the queue.
        fun viewKey(row: JsonObject): Pair<String, String>? {
            val args = row["arguments"] as? JsonObject ?: return null
            val cursor = GitHubSavedReadProgress.cursor(args) ?: return null
            return row.text("tool") to cursor.view
        }
        val localAttempts = roots.values.mapNotNull(::viewKey).groupingBy { it }.eachCount()
        val pages = GitHubTestChecklist.pendingPages(roots)
        val localPending = pages.filter { viewKey(it) != null }
        val suffixes = if (preview) emptyList() else issuedSuffixes(roots, pages, repository, binding, base, head)
        val exhaustedViews = localPending.mapNotNull(::viewKey).distinct().filter { (localAttempts[it] ?: 0) >= MAX_LOCAL_PAGES }.toSet()
        val alreadyAttemptedPages = localPending.filter { recipe -> roots.values.any { it["tool"] == recipe["tool"] && it["arguments"] == recipe["arguments"] } }.toSet()
        val readyContinuations = localPending.filter { viewKey(it) !in exhaustedViews && it !in alreadyAttemptedPages }
        val continuations = readyContinuations
            .sortedBy { localAttempts[viewKey(it)] ?: 0 }
            .take(if (preview) 1 else MAX_LOCAL_PAGES)
        // A one-sided diff can fill the entire wave at one revision.
        // Emit additional bounded batches instead of dropping its fifth
        // through eighth windows. Give both revisions their first batch
        // before a second batch on either side.
        val groups = pending.groupBy { it.revision }.values.map { it.chunked(if (preview) 1 else 4) }
        val readBatches = (0 until (groups.maxOfOrNull { it.size } ?: 0)).flatMap { index ->
            groups.mapNotNull { it.getOrNull(index) }
        }
        // Leave a place in each multi-read wave for untouched files.
        val recipes = continuations + suffixes.take(1) + readBatches.map { ranges ->
            buildJsonObject {
                put("tool", "github_read")
                put(
                    "arguments",
                    buildJsonObject {
                        put("commit_sha", ranges.first().revision)
                        put(
                            "ranges",
                            JsonArray(
                                ranges.map { window ->
                                    buildJsonObject {
                                        put("path", window.path)
                                        put("start_line", window.start)
                                        put("max_lines", window.lines)
                                    }
                                }
                            )
                        )
                    }
                )
            }
        }
        return Work(
            recipes + suffixes.drop(1),
            buildJsonObject {
                put("issued_range_suffixes_ready", suffixes.size)
                put("policy", if (preview) "BOUNDED_EARLY_SOURCE_SAMPLE" else "BOUNDED_CHANGED_SOURCE_WAVES")
                put("maximum_windows", maxWindows)
                put("window_lines", windowLines)
                put("header_fallback_lines", PREVIEW_LINES)
                put("selected_windows", selected.size)
                put("total_windows", windows.size)
                put(
                    "window_selection",
                    if (windows.any { it.selection == "RETAINED_SOURCE_LOCATION" }) {
                        "RETAINED_LOCATIONS_AND_HUNKS"
                    } else if (preview) {
                        "FIRST_HUNK_PREVIEW"
                    } else {
                        "SEPARATED_HUNKS_FAIR_FILE_ORDER"
                    }
                )
                put("hinted_windows", windows.count { it.selection == "RETAINED_SOURCE_LOCATION" })
                put("targeted_windows", windows.count { it.selection == "TARGET_LOCATION" })
                put("header_fallback_windows", windows.count { it.selection == "HEADER_FALLBACK" })
                put("deferred_header_windows", deferred.size)
                if (deferred.isNotEmpty()) {
                    put("header_selection_scope", "Advisory interaction sample. Remaining file headers are unverified. Request relevant pinned ranges or search for symbols before attributing a fix.")
                }
                put("source_hint_receipts_inspected", hints.receipts)
                put("source_hint_index_bounded", hints.bounded)
                put("source_hint_scope", "Same repository, binding, immutable commit and observed blob; lexical locations guide reads, not compiler resolution or reviewed source. Historical line locations are not promoted across commits.")
                put("truncated_hunk_spans", truncatedHunkSpans)
                put("maximum_windows_per_hunk_side", MAX_HUNK_WINDOWS)
                put("window_coverage_scope", "Observed source locations, bounded patch hunk spans or file headers; not full changed-line, delivered-text or correctness coverage. Truncated spans require additional targeted reads.")
                put("remaining_windows", unattempted.size)
                put("attempted_windows", attemptedWindows.size)
                put("pending_windows", pending.size)
                put("selected_paths", JsonArray(selected.map { it.path }.distinct().filter { it.length <= 384 }.map(::JsonPrimitive)))
                put("selected_path_preview_complete", selected.all { it.path.length <= 384 })
                put("issued_local_pages_pending", localPending.size)
                put("automatic_local_page_limit_reached", exhaustedViews.isNotEmpty())
                put("automatic_local_page_limit_scope", "PER_SAVED_RESULT_VIEW")
                put("local_page_views_at_limit", exhaustedViews.size)
                put("local_page_calls_already_attempted", alreadyAttemptedPages.size)
                put("local_page_views_ready", readyContinuations.mapNotNull(::viewKey).distinct().size)
                put("scope", "Next bounded changed-source wave within the accepted task budget. Attempted windows, source observations and correctness review are separate; failed or partial reads remain unverified.")
            }
        )
    }

    /** Only the native unfinished portion of an attempted range, never a next-file or next-window suggestion. */
    internal fun issuedSuffixes(
        roots: Map<String, JsonObject>,
        pages: List<JsonObject>,
        repository: String,
        binding: String?,
        base: String,
        head: String
    ): List<JsonObject> {
        if (binding.isNullOrBlank() || pages.isEmpty()) return emptyList()
        val pending = pages.toSet()
        val attempted = roots.values.map { it["tool"] to it["arguments"] }.toSet()
        val selected = linkedSetOf<JsonObject>()
        for (row in roots.values) {
            val args = row["arguments"] as? JsonObject ?: continue
            val commit = args.text("commit_sha")
            if (row["trusted"] != JsonPrimitive(true) ||
                row["verification_eligible"] != JsonPrimitive(true) ||
                row["success"] != JsonPrimitive(true) ||
                row["immutable"] != JsonPrimitive(true) ||
                row.text("tool").githubOperationFamily() != "github_read" ||
                row.text("binding") != binding ||
                row.text("repository") != repository ||
                row["repository_role"] == JsonPrimitive("READ_SOURCE") ||
                row.text("source_head_sha") != commit ||
                commit !in setOf(base, head) ||
                data(row).text("commit_sha") != commit ||
                row["retained_result_complete"] != JsonPrimitive(true)
            ) {
                continue
            }
            val items = data(row)["items"] as? JsonArray ?: continue
            val requested = args["ranges"] as? JsonArray ?: continue
            for (entry in (row["retained_remote_continuations"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
                val call = entry["call"] as? JsonObject ?: continue
                val next = call["arguments"] as? JsonObject ?: continue
                if (call !in pending ||
                    call["tool"] != row["tool"] ||
                    (row["tool"] to next) in attempted ||
                    next.keys.any { it !in setOf("owner", "repo", "commit_sha", "ranges") } ||
                    next.text("commit_sha") != commit ||
                    !"${next.text("owner")}/${next.text("repo")}".equals(repository, true)
                ) {
                    continue
                }
                val range = (next["ranges"] as? JsonArray)?.singleOrNull() as? JsonObject ?: continue
                val native = entry["native"] as? JsonObject ?: continue
                if (range.keys != setOf("path", "start_line", "end_line", "start_offset") ||
                    native != JsonObject(range + ("commit_sha" to JsonPrimitive(commit))) ||
                    !validPath(range.text("path"))
                ) {
                    continue
                }
                val index = items.indexOfFirst { it is JsonObject && it["continuation"] == native }
                val item = items.getOrNull(index) as? JsonObject ?: continue
                val prior = requested.getOrNull(index) as? JsonObject ?: continue
                fun JsonObject.integer(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                val start = prior.integer("start_line") ?: continue
                val end = range.integer("end_line") ?: continue
                val requestedEnd = prior.integer("end_line")?.toLong() ?: prior.integer("max_lines")?.let { start.toLong() + it - 1 }
                if (start <= 0 || end < start || end.toLong() != requestedEnd || end - start >= 2000) continue
                val previousOffset = if ("start_offset" in prior) prior.integer("start_offset") ?: continue else 0
                val offset = (range["start_offset"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: continue
                if (entry.text("pointer") != "/items/$index/continuation" ||
                    item["range_complete"] != JsonPrimitive(false) ||
                    item["commit_sha"] != native["commit_sha"] ||
                    !item.text("sha").matches(Regex("[a-fA-F0-9]{40}")) ||
                    item["sha"] != item["expected_blob_sha"] ||
                    item["start_offset"] != JsonPrimitive(previousOffset) ||
                    previousOffset < 0 ||
                    offset <= previousOffset ||
                    listOf("path", "start_line").any { range[it] != item[it] } ||
                    item.integer("end_line") != minOf(end, item.integer("total_lines") ?: end) ||
                    prior["path"] != range["path"] ||
                    prior["start_line"] != range["start_line"]
                ) {
                    continue
                }
                val attempts = roots.values.count { other ->
                    val parameters = other["arguments"] as? JsonObject
                    parameters?.get("commit_sha") == native["commit_sha"] &&
                        (parameters?.get("ranges") as? JsonArray).orEmpty().any { it is JsonObject && it["path"] == range["path"] && it["start_line"] == range["start_line"] && "start_offset" in it }
                }
                if (attempts < MAX_LOCAL_PAGES) selected += call
                if (selected.size >= MAX_LOCAL_PAGES) return selected.toList()
            }
        }
        return selected.toList()
    }

    /** A prior header or partial-offset read does not attempt the selected hunk window. */
    private fun requestedWindow(range: JsonObject, window: Window): Boolean {
        if (range.text("path") != window.path) return false
        fun number(key: String, default: Int): Int? = if (key in range) (range[key] as? JsonPrimitive)?.intOrNull else default
        val start = number("start_line", 1)?.takeIf { it in 1..window.start } ?: return false
        if (number("start_offset", 0) != 0) return false
        val end = if ("end_line" in range) {
            if ("max_lines" in range) return false
            when (val supplied = number("end_line", -1) ?: return false) {
                -1 -> start.toLong() + 1999
                else -> supplied.toLong().takeIf { it >= start && it - start < 2000 } ?: return false
            }
        } else {
            val count = number("max_lines", 300)?.takeIf { it in 1..2000 } ?: return false
            start.toLong() + count - 1
        }
        return end >= window.start.toLong() + window.lines - 1
    }

    private fun validPath(path: String) = path.isNotBlank() && path.length <= 1024 && !path.startsWith('/') && path.split('/').none { it in setOf(".", "..") } && path.none(Char::isISOControl)
    private fun data(row: JsonObject) = GitHubSemanticSummary.data(row["result"] as? JsonObject ?: JsonObject(emptyMap()))
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
