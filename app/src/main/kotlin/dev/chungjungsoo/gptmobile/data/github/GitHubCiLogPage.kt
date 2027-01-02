package dev.chungjungsoo.gptmobile.data.github

import java.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Bounded excerpts with an exact continuation, including a line longer than one page. */
internal object GitHubCiLogPage {
    val lockedDependencyAdvisory = Regex(
        """^(?:\d{4}-\d{2}-\d{2}T[0-9:.]+Z\s+)?(?:npm|PyPI|Maven) (?:@[A-Za-z0-9_.-]{1,60}/)?[A-Za-z0-9][A-Za-z0-9_.:+-]{0,127} [0-9][A-Za-z0-9_.+-]{0,62} — (?:GHSA-[a-z0-9]{4}-[a-z0-9]{4}-[a-z0-9]{4}|CVE-[0-9]{4}-[0-9]{4,12}|PYSEC-[0-9]{4}-[0-9]{1,12})\s*$"""
    )
    val signalCategories = setOf("CODE", "INFRASTRUCTURE", "DEPENDENCY", "UNKNOWN")

    /** The first lines of a step share its start second, the last ones its end second. */
    private const val MAX_SECOND_LINES = 2000
    private const val FAILURE_OUTPUT_LINES = 40
    private val stepStart = Regex("""##\[group\]Run """)
    private val nextStep = Regex("""##\[group\]Run |Z Post job cleanup\.""")

    private val failureMarkers = listOf(
        lockedDependencyAdvisory,
        Regex("""(?i)\bHTTP/(?:1\.[01]|2|3)\s+(?:429|5\d\d)\b"""),
        Regex("""(?i)Each download failed|Could not resolve host|No space left on device|OutOfMemoryError"""),
        Regex("""(?i)Execution failed for task|Unresolved reference|AssertionError|CMake Error at"""),
        Regex("""##\[error\]""")
    )

    // These are diagnostic signals, not root-cause conclusions. Generic exit
    // codes and workflow names alone do not distinguish code from infrastructure.
    private val signalPatterns = listOf(
        "DEPENDENCY" to lockedDependencyAdvisory,
        "INFRASTRUCTURE" to Regex("""(?i)\bHTTP/(?:1\.[01]|2|3)\s+(?:429|5\d\d)\b|Could not resolve host|No space left on device|connection timed out|runner lost communication"""),
        "CODE" to Regex("""(?i)\bUnresolved reference\b|\bAssertionError\b|\bCompilation failed\b|\bCompilation error\b|\btests? failed\b"""),
        "UNKNOWN" to Regex("""(?i)##\[error\]|Execution failed for task|CMake Error at|OutOfMemoryError""")
    )

    /** Return closed marker types and locators only, never extra log text. */
    private fun signalLocations(lines: List<String>): JsonArray = JsonArray(
        signalPatterns.mapNotNull { (category, pattern) ->
            val index = lines.indexOfFirst { pattern.containsMatchIn(it) }
            if (index < 0) {
                null
            } else {
                buildJsonObject {
                    put("category", category)
                    put("line", index + 1)
                }
            }
        }.sortedBy { (it.getValue("line") as JsonPrimitive).content.toInt() }
    )

    /** Bounds come only from the observed selected job's failed-step timestamps. */
    internal fun failedStepRanges(lines: List<String>, job: JsonObject?): List<IntRange> {
        val steps = (job?.get("steps") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        fun instant(value: String?) = value?.let { runCatching { Instant.parse(it) }.getOrNull() }
        val failures = steps.filter { (it["conclusion"] as? JsonPrimitive)?.content in setOf("failure", "timed_out") }.mapNotNull { step ->
            val start = instant((step["started_at"] as? JsonPrimitive)?.content) ?: return@mapNotNull null
            val end = instant((step["completed_at"] as? JsonPrimitive)?.content) ?: return@mapNotNull null
            if (end < start) null else start to end
        }
        if (failures.isEmpty()) return emptyList()
        val observed = lines.map { line -> instant(line.take(40).trimStart('\uFEFF').substringBefore(' ')) }
        return failures.mapNotNull { (start, end) ->
            val matching = observed.indices.filter { index -> observed[index]?.let { it >= start && it <= end } == true }
            val last = matching.lastOrNull() ?: return@mapNotNull stepWithinOneSecond(lines, observed, start, end)
            // Every step opens a "Run" group. An earlier step can end in the second this one starts.
            val opened = matching.takeWhile { it <= matching.first() + MAX_SECOND_LINES && requireNotNull(observed[it]) < start.plusSeconds(1) }
                .lastOrNull { stepStart.containsMatchIn(lines[it]) }
            (opened ?: matching.first()) + 1..closingLine(lines, observed, last, end) + 1
        }.distinct()
    }

    /**
     * A step that starts and ends in the same second has one whole-second time for both, and every line it
     * printed is later than that. Its error marker and the "Run" group before the marker bound it instead.
     */
    private fun stepWithinOneSecond(lines: List<String>, observed: List<Instant?>, start: Instant, end: Instant): IntRange? {
        if (start != end || end.nano != 0) return null
        val limit = end.plusSeconds(1)
        val second = observed.indices.asSequence().filter { index -> observed[index]?.let { it >= start && it < limit } == true }.take(MAX_SECOND_LINES).toList()
        val marker = second.firstOrNull { "##[error]" in lines[it] } ?: return null
        val opened = second.lastOrNull { it < marker && stepStart.containsMatchIn(lines[it]) } ?: return null
        return opened + 1..marker + 1
    }

    /**
     * Zero-based lines of the step headers. A header repeats the command, its inputs and its environment, so a
     * setting such as `if-no-files-found: error` in it is not output of the step and never a failure.
     */
    internal fun stepHeaders(lines: List<String>): Set<Int> = buildSet {
        var index = 0
        while (index < lines.size) {
            if (stepStart.containsMatchIn(lines[index])) {
                val close = (index + 1..minOf(lines.lastIndex, index + MAX_SECOND_LINES))
                    .firstOrNull { line -> listOf("##[endgroup]", "##[group]", "##[error]").any { it in lines[line] } }
                if (close != null && "##[endgroup]" in lines[close]) {
                    addAll(index..close)
                    index = close
                }
            }
            index++
        }
    }

    /**
     * GitHub reports step times in whole seconds and log lines in fractions of one. The lines that a step
     * printed in its last second, usually the ones that name the failure, are later than its reported end.
     */
    private fun closingLine(lines: List<String>, observed: List<Instant?>, last: Int, end: Instant): Int {
        if (end.nano != 0) return last
        val limit = end.plusSeconds(1)
        val rest = (last + 1..minOf(lines.lastIndex, last + MAX_SECOND_LINES)).takeWhile { index ->
            observed[index]?.let { it < limit } != false && !nextStep.containsMatchIn(lines[index])
        }
        return rest.lastOrNull { "##[error]" in lines[it] } ?: rest.lastOrNull() ?: last
    }

    /** What the failed step printed after its command and up to its error marker. The end carries the cause. */
    internal fun failureOutput(lines: List<String>, step: IntRange): IntRange? {
        val marker = step.lastOrNull { "##[error]" in lines[it - 1] } ?: return null
        val command = (marker - 1 downTo step.first).firstOrNull { "##[endgroup]" in lines[it - 1] || "##[group]" in lines[it - 1] } ?: (step.first - 1)
        val first = maxOf(command + 1, marker - FAILURE_OUTPUT_LINES)
        if (first == marker && GitHubCiException.find(listOf(marker to lines[marker - 1])) == null) return null
        return first..marker
    }

    internal fun failureOutputLocation(output: IntRange): JsonObject = buildJsonObject {
        put("start_line", output.first)
        put("end_line", output.last)
        put("basis", "LINES_PRINTED_BY_THE_FAILED_STEP_BEFORE_ITS_ERROR_MARKER")
    }

    internal data class StepEvidence(val output: IntRange, val exception: GitHubCiException.Named?)

    /** Keep the selected exception and output together, even when several steps failed. */
    internal fun stepEvidence(lines: List<String>, failedSteps: List<IntRange>, window: IntRange): StepEvidence? {
        if (window.isEmpty()) return null
        var fallback: StepEvidence? = null
        for (step in failedSteps) {
            if (step.last < window.first || step.first > window.last) continue
            val output = failureOutput(lines, step) ?: continue
            if (output.last < window.first || output.first > window.last) continue
            val named = GitHubCiException.find(output.map { it to lines[it - 1] })
            if (named != null && named.line in window) return StepEvidence(output, named)
            if (fallback == null) fallback = StepEvidence(output, null)
        }
        return fallback
    }

    /** Failed-step signals are admitted before headers, with exact original coordinates. */
    private fun diagnosticExcerpts(view: GitHubCiLogSanitizer.View, first: Int, last: Int, budget: Int, failedSteps: List<IntRange>, evidence: StepEvidence?): List<JsonObject> {
        if (budget < 256 || first > last) return emptyList()
        val lines = view.lines
        var remaining = minOf(4096, budget / 3)
        val selected = linkedSetOf<Int>()
        fun addSignals(range: IntRange) {
            for (marker in failureMarkers) {
                val index = range.firstOrNull { marker.containsMatchIn(lines[it - 1]) } ?: continue
                selected.add(index)
            }
        }
        // The exception that ended the step is the first thing to keep. The exit code after it names no cause.
        evidence?.exception?.let { selected.add(it.line) }
        for (range in failedSteps) {
            val eligible = maxOf(first, range.first)..minOf(last, range.last)
            addSignals(eligible)
            if (!eligible.isEmpty()) selected.add(eligible.last)
        }
        addSignals(first..last)
        // Newest first: when the budget ends, the lines next to the error marker are the ones to keep.
        for (range in failedSteps) failureOutput(lines, range)?.reversed()?.filterTo(selected) { it in first..last }
        return selected.mapNotNull { line ->
            val source = lines[line - 1]
            if (remaining < 4) return@mapNotNull null
            val marker = failureMarkers.mapNotNull { it.find(source)?.range?.first }.minOrNull() ?: 0
            var offset = if (source.encodeToByteArray().size <= remaining) 0 else (marker - 120).coerceAtLeast(0)
            if (offset > 0 && source[offset].isLowSurrogate()) offset--
            val text = GitHubRepositorySession.utf8Prefix(source.substring(offset), remaining - 1)
            if (text.isEmpty() || marker >= offset + text.length) return@mapNotNull null
            remaining -= text.encodeToByteArray().size + 1
            view.excerpt(line, offset, text)
        }.let { rows -> if (failedSteps.isEmpty()) rows.sortedBy { (it.getValue("line") as JsonPrimitive).content.toInt() } else rows }
    }

    fun render(log: GitHubCiLogReader.Log, args: JsonObject, byteBudget: Int = 24 * 1024, job: JsonObject? = null): JsonObject =
        render(GitHubCiLogSanitizer.sanitize(log), args, byteBudget, job)

    fun render(view: GitHubCiLogSanitizer.View, args: JsonObject, byteBudget: Int = 24 * 1024, job: JsonObject? = null): JsonObject {
        val log = view.source
        fun number(key: String, default: Int) = (args[key] as? JsonPrimitive)?.content?.toIntOrNull() ?: default
        val start = number("start_line", 1)
        val end = number("end_line", minOf(Int.MAX_VALUE.toLong(), start.toLong() + 199).toInt())
        val offset = number("start_offset", 0)
        require(start > 0 && end >= start && end.toLong() - start < 2000 && offset >= 0) { "Use positive ordered log lines (at most 2000), and a nonnegative start_offset." }
        require(byteBudget >= 4)
        val lines = view.lines
        require(offset == 0 || start <= lines.size && offset <= lines[start - 1].length) { "Log offset is outside the requested line." }
        var line = start
        var nextOffset = offset
        val failedSteps = failedStepRanges(lines, job)
        val bound = listOf("job_id", "run_id", "run_attempt").all { (args[it] as? JsonPrimitive)?.content?.toLongOrNull()?.let { id -> id > 0 } == true } &&
            (args["expected_head_sha"] as? JsonPrimitive)?.content?.matches(Regex("[a-fA-F0-9]{40}")) == true
        val diagnosticEnd = if (start == 1 && offset == 0 && "end_line" !in args && bound) lines.size else minOf(end, lines.size)
        val firstWholeLine = if (offset > 0) start + 1 else start
        val evidence = stepEvidence(lines, failedSteps, firstWholeLine..diagnosticEnd)
        val highlights = diagnosticExcerpts(view, firstWholeLine, diagnosticEnd, byteBudget, failedSteps, evidence)
        var remaining = byteBudget - highlights.sumOf { (it.getValue("text") as JsonPrimitive).content.encodeToByteArray().size + 1 }
        val rows = mutableListOf<JsonObject>()
        while (line <= minOf(end, lines.size)) {
            val source = lines[line - 1]
            require(nextOffset == 0 || nextOffset == source.length || !source[nextOffset].isLowSurrogate()) { "Log offset splits a Unicode character." }
            val text = GitHubRepositorySession.utf8Prefix(source.substring(nextOffset), remaining)
            if (text.isEmpty() && nextOffset < source.length) break
            rows += view.excerpt(line, nextOffset, text)
            remaining -= text.encodeToByteArray().size + 1
            nextOffset += text.length
            if (nextOffset < source.length) break
            line++
            nextOffset = 0
            if (remaining < 4) break
        }
        val hasMore = line <= lines.size && (line <= end || "end_line" !in args)
        val fullViewDelivered = start == 1 && offset == 0 && line > lines.size
        return buildJsonObject {
            view.coverage(rows + highlights, fullViewDelivered).forEach { (key, value) -> put(key, value) }
            put("excerpted", !fullViewDelivered)
            if (failedSteps.isNotEmpty()) {
                put(
                    "failed_step_ranges",
                    JsonArray(
                        failedSteps.map { range ->
                            buildJsonObject {
                                put("start_line", range.first)
                                put("end_line", range.last)
                            }
                        }
                    )
                )
                put("failed_step_range_basis", "OBSERVED_JOB_STEP_TIMESTAMPS")
                evidence?.output?.let { put("failure_output", failureOutputLocation(it)) }
                evidence?.exception?.takeIf { named -> highlights.any { it["line"] == JsonPrimitive(named.line) } }
                    ?.let { put("failed_step_exception", it.toJson()) }
            }
            put("status", if (rows.isEmpty()) "empty_range" else "available")
            args["job_id"]?.let { put("job_id", it) }
            args["run_id"]?.let { put("run_id", it) }
            args["run_attempt"]?.let { put("run_attempt", it) }
            args["expected_head_sha"]?.let { put("head_sha", it) }
            put("log_bytes", log.bytes)
            put("log_complete", log.complete)
            put("truncated", !log.complete)
            put("total_lines", lines.size)
            if (start == 1 &&
                offset == 0 &&
                bound
            ) {
                put("failure_signal_locations", signalLocations(lines))
                put("failure_signal_scope", "CAPTURED_LOG_ONLY")
                put("failure_cause_verified", false)
            }
            GitHubCiSizeGate.fromExcerpts(JsonArray(rows))?.let { put("apk_size_failure", it) }
            if (highlights.isNotEmpty()) put("diagnostic_excerpts", JsonArray(highlights))
            put("excerpts", JsonArray(rows))
            put("has_more", hasMore)
            if (hasMore) {
                put(
                    "continuation",
                    buildJsonObject {
                        listOf("owner", "repo", "job_id", "run_id", "run_attempt", "expected_head_sha", "end_line").forEach { key -> args[key]?.let { put(key, it) } }
                        put("action", "get_job_logs")
                        put("start_line", line)
                        put("start_offset", nextOffset)
                        put("expected_source_sha256", log.sourceSha256)
                    }
                )
            }
            if (!log.complete) put("limit_note", "The source log exceeds the 4 MiB ingestion limit. Continuations cover captured bytes only; open the job on GitHub for the complete log.")
        }
    }
}
