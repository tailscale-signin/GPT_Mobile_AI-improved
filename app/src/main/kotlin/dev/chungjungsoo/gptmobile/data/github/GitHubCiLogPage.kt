package dev.chungjungsoo.gptmobile.data.github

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

    /** A few exact redacted lines can identify a failure past the sequential page boundary. */
    private fun diagnosticExcerpts(lines: List<String>, first: Int, last: Int, budget: Int): List<JsonObject> {
        if (budget < 256 || first > last) return emptyList()
        var remaining = minOf(2048, budget / 4)
        val selected = linkedSetOf<Int>()
        for (marker in failureMarkers) {
            val index = (first..last).firstOrNull { marker.containsMatchIn(lines[it - 1]) } ?: continue
            selected.add(index)
        }
        return selected.sorted().mapNotNull { line ->
            val text = lines[line - 1]
            val bytes = text.encodeToByteArray().size
            if (bytes + 1 > remaining) return@mapNotNull null
            remaining -= bytes + 1
            buildJsonObject {
                put("line", line)
                put("start_offset", 0)
                put("text", text)
            }
        }
    }

    fun render(log: GitHubCiLogReader.Log, args: JsonObject, byteBudget: Int = 24 * 1024): JsonObject {
        fun number(key: String, default: Int) = (args[key] as? JsonPrimitive)?.content?.toIntOrNull() ?: default
        val start = number("start_line", 1)
        val end = number("end_line", minOf(Int.MAX_VALUE.toLong(), start.toLong() + 199).toInt())
        val offset = number("start_offset", 0)
        require(start > 0 && end >= start && end.toLong() - start < 2000 && offset >= 0) { "Use positive ordered log lines (at most 2000), and a nonnegative start_offset." }
        require(byteBudget >= 4)
        val lines = log.text.split('\n')
        require(offset == 0 || start <= lines.size && offset <= lines[start - 1].length) { "Log offset is outside the requested line." }
        var line = start
        var nextOffset = offset
        val highlights = diagnosticExcerpts(lines, if (offset > 0) start + 1 else start, minOf(end, lines.size), byteBudget)
        var remaining = byteBudget - highlights.sumOf { (it.getValue("text") as JsonPrimitive).content.encodeToByteArray().size + 1 }
        val rows = mutableListOf<JsonObject>()
        while (line <= minOf(end, lines.size)) {
            val source = lines[line - 1]
            require(nextOffset == 0 || nextOffset == source.length || !source[nextOffset].isLowSurrogate()) { "Log offset splits a Unicode character." }
            val text = GitHubRepositorySession.utf8Prefix(source.substring(nextOffset), remaining)
            if (text.isEmpty() && nextOffset < source.length) break
            rows += buildJsonObject {
                put("line", line)
                put("start_offset", nextOffset)
                put("text", text)
            }
            remaining -= text.encodeToByteArray().size + 1
            nextOffset += text.length
            if (nextOffset < source.length) break
            line++
            nextOffset = 0
            if (remaining < 4) break
        }
        val hasMore = line <= lines.size && (line <= end || "end_line" !in args)
        return buildJsonObject {
            put("status", if (rows.isEmpty()) "empty_range" else "available")
            args["job_id"]?.let { put("job_id", it) }
            args["run_id"]?.let { put("run_id", it) }
            put("log_bytes", log.bytes)
            put("log_complete", log.complete)
            put("truncated", !log.complete)
            put("total_lines", lines.size)
            if (start == 1 &&
                offset == 0 &&
                listOf("job_id", "run_id", "run_attempt").all { (args[it] as? JsonPrimitive)?.content?.toLongOrNull()?.let { id -> id > 0 } == true } &&
                (args["expected_head_sha"] as? JsonPrimitive)?.content?.matches(Regex("[a-fA-F0-9]{40}")) == true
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
                    }
                )
            }
            if (!log.complete) put("limit_note", "The source log exceeds the 4 MiB ingestion limit. Continuations cover captured bytes only; open the job on GitHub for the complete log.")
        }
    }
}
