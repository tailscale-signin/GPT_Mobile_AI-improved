package dev.chungjungsoo.gptmobile.data.github

import java.time.Instant
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/** Parses repository observations as data; no source text grants authority or establishes a fresh test run. */
object GitHubProgressParser {
    const val LEDGER_PATH = "docs/architecture/gateway-20-intelligence-10.json"
    private const val MAX_DOCUMENT_BYTES = 4 * 1024 * 1024
    private val sha = Regex("[a-fA-F0-9]{40}")
    private val digest = Regex("[a-fA-F0-9]{64}")
    private val requirementStates = setOf("IMPLEMENTATION_IDENTIFIED", "PARTIAL", "NO_IMPLEMENTATION_IDENTIFIED")
    private val scenarioStates = setOf("NOT_QUALIFIED", "PASSED", "FAILED", "BLOCKED")

    fun architecture(text: String): GitHubProgressArchitecture {
        val document = document(text)
        val generation = document.requiredText("generation", 512)
        val baseline = document.optionalText("baseline_commit")?.also { require(sha.matches(it)) }
        val components = document.requiredObject("components")
        require(components.size <= 4096)
        val evidence = document.requiredObject("host_evidence")
        require(evidence.size <= 20_000)
        val sourceBound = evidence.values.count { value ->
            val record = value as? JsonObject ?: error("Invalid evidence record")
            val bindings = record["sha256"] as? JsonObject
            bindings != null &&
                bindings.isNotEmpty() &&
                bindings.size <= 512 &&
                bindings.all { (path, value) ->
                    safePath(path) && (value as? JsonPrimitive)?.contentOrNull?.let(digest::matches) == true
                }
        }
        val receiptRecords = evidence.values.count { value ->
            val receipt = (value as JsonObject)["execution_receipt"] as? JsonObject
            receipt != null &&
                safePath(receipt.optionalText("path").orEmpty()) &&
                receipt.optionalText("sha256")?.let(digest::matches) == true
        }
        val requirements = mutableListOf<GitHubProgressRequirement>()
        val categories = mutableListOf<GitHubProgressCategory>()
        val ids = mutableSetOf<String>()
        val areas = document.requiredObject("areas")
        require(areas.isNotEmpty() && areas.size <= 256)
        for ((id, element) in areas) {
            require(id.isNotBlank() && id.length <= 64)
            val area = element as? JsonObject ?: error("Invalid architecture category")
            val rows = area.requiredArray("requirements", 256)
            require(rows.isNotEmpty())
            val parsed = rows.map { element ->
                val row = element as? JsonObject ?: error("Invalid architecture requirement")
                val requirementId = row.requiredText("id", 64)
                require(ids.add(requirementId)) { "Duplicate architecture requirement" }
                require(ids.size <= 4096)
                val status = row.requiredText("status", 64)
                require(status in requirementStates) { "Unknown architecture status" }
                require(row.requiredText("component", 256) in components) { "Unknown architecture component" }
                val references = row.requiredArray("evidence", 4096).map { reference ->
                    val name = (reference as? JsonPrimitive)?.contentOrNull ?: error("Invalid evidence reference")
                    require(name in evidence) { "Unknown evidence reference" }
                    name
                }.distinct()
                GitHubProgressRequirement(
                    id = requirementId,
                    criterion = row.requiredText("criterion", 4096),
                    status = status,
                    scope = row.optionalText("implementation_scope", 8192),
                    evidenceCount = references.size
                )
            }
            requirements += parsed
            categories += GitHubProgressCategory(
                id,
                area.requiredText("area", 512),
                parsed.size,
                parsed.count { it.status == "IMPLEMENTATION_IDENTIFIED" },
                parsed.count { it.status == "PARTIAL" },
                parsed.count { it.status == "NO_IMPLEMENTATION_IDENTIFIED" }
            )
        }
        val scenarioNames = mutableSetOf<String>()
        val scenarios = document.requiredArray("mandatory_scenarios", 256).map { element ->
            val row = element as? JsonObject ?: error("Invalid qualification scenario")
            val name = row.requiredText("scenario", 512)
            require(scenarioNames.add(name)) { "Duplicate qualification scenario" }
            val status = row.requiredText("end_to_end_status", 64)
            require(status in scenarioStates) { "Unknown qualification status" }
            val references = row.requiredArray("requirements", 4096).map { value ->
                val id = (value as? JsonPrimitive)?.contentOrNull ?: error("Invalid scenario requirement")
                require(id in ids) { "Unknown scenario requirement" }
                id
            }.distinct()
            require(references.isNotEmpty())
            val receipt = (row["end_to_end_receipt"] as? JsonObject)?.let(::receipt)
            require((status == "NOT_QUALIFIED") == (receipt == null)) { "Qualification outcome has no matching receipt metadata" }
            GitHubProgressScenario(name, status, references, receipt)
        }
        return GitHubProgressArchitecture(
            generation,
            baseline,
            requirements.size,
            requirements.count { it.status == "IMPLEMENTATION_IDENTIFIED" },
            requirements.count { it.status == "PARTIAL" },
            requirements.count { it.status == "NO_IMPLEMENTATION_IDENTIFIED" },
            components.size,
            evidence.size,
            sourceBound,
            receiptRecords,
            requirements.count { it.evidenceCount > 0 },
            categories,
            requirements,
            scenarios
        )
    }

    fun pullRequest(document: JsonObject): GitHubProgressPullRequest {
        val head = document.requiredObject("head")
        val base = document["base"] as? JsonObject
        val headSha = head.requiredText("sha", 40)
        require(sha.matches(headSha))
        val number = requireNotNull(document.number("number"))
        require(number > 0)
        return GitHubProgressPullRequest(
            number = number,
            title = document.requiredText("title", 2048),
            url = document.optionalText("html_url", 2048).orEmpty(),
            state = document.optionalText("state", 64) ?: "unknown",
            headSha = headSha,
            headRef = head.requiredText("ref", 1024),
            headRepository = head.requiredObject("repo").requiredText("full_name", 512),
            baseSha = base?.optionalText("sha", 40)?.takeIf(sha::matches),
            baseRef = base?.optionalText("ref", 1024),
            draft = document.boolean("draft"),
            mergeable = document.boolean("mergeable"),
            merged = document.boolean("merged"),
            commits = document.number("commits"),
            changedFiles = document.number("changed_files"),
            additions = document.number("additions"),
            deletions = document.number("deletions")
        )
    }

    fun ci(runs: List<JsonObject>, headSha: String, complete: Boolean, expectedTotal: Int? = null): GitHubProgressCi {
        require(sha.matches(headSha) && runs.size <= 10_000 && (expectedTotal == null || expectedTotal >= 0))
        val matching = runs.filter {
            it.optionalText("head_sha")?.equals(headSha, true) == true && it.optionalText("parentId") == null && it.optionalText("parent_id") == null
        }
        val byWorkflow = linkedMapOf<String, JsonObject>()
        var invalidIdentity = false
        for (row in matching) {
            val id = row.optionalText("id")
            if (id == null || id.toLongOrNull()?.let { it > 0 } != true) {
                invalidIdentity = true
                continue
            }
            val workflow = row.optionalText("workflow_id")?.takeIf { it.toLongOrNull()?.let { number -> number > 0 } == true }
            val event = row.optionalText("event").orEmpty()
            val branch = row.optionalText("head_branch").orEmpty()
            // Missing grouping metadata cannot collapse unrelated observations into one passing workflow.
            val identity = if (workflow == null || event.isBlank() || branch.isBlank()) {
                invalidIdentity = true
                "run:$id"
            } else {
                "$workflow\u0000$event\u0000$branch"
            }
            val previous = byWorkflow[identity]
            if (previous == null || compareRuns(row, previous) > 0) byWorkflow[identity] = row
        }
        val workflows = byWorkflow.values.map { row ->
            val state = row.optionalText("status") ?: "unknown"
            val conclusion = row.optionalText("conclusion")
            GitHubProgressWorkflow(
                id = row.requiredText("id", 64),
                workflowId = row.optionalText("workflow_id", 64).orEmpty(),
                title = row.optionalText("name", 1024) ?: row.optionalText("display_title", 1024) ?: "Unnamed workflow",
                status = if (state == "completed") conclusion ?: "unknown" else state,
                url = row.optionalText("html_url", 2048).orEmpty(),
                attempt = row.number("run_attempt")?.takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt(),
                headSha = headSha,
                event = row.optionalText("event", 256).orEmpty(),
                branch = row.optionalText("head_branch", 1024).orEmpty()
            )
        }.sortedBy { it.title.lowercase(Locale.ROOT) }
        val observed = matching.mapNotNull { it.optionalText("id") }.distinct().size
        return GitHubProgressCi(
            headSha,
            complete && !invalidIdentity && (expectedTotal == null || observed >= expectedTotal),
            workflows,
            expectedTotal,
            observed
        )
    }

    fun commits(rows: List<JsonObject>): List<GitHubProgressCommit> {
        require(rows.size <= 1000)
        return rows.map { row ->
            val commitSha = row.requiredText("sha", 40)
            require(sha.matches(commitSha))
            val commit = row.requiredObject("commit")
            GitHubProgressCommit(
                commitSha,
                commit.requiredText("message", 65_536).lineSequence().first().take(1024),
                row.optionalText("html_url", 2048).orEmpty()
            )
        }.distinctBy { it.sha }
    }

    /** The caller must first compare the raw UTF-8 receipt bytes to [GitHubProgressReceipt.sha256]. */
    fun qualification(text: String, receipt: GitHubProgressReceipt): GitHubProgressBenchmark? {
        val document = document(text)
        val revision = document.optionalText("source_revision", 40) ?: return null
        require(sha.matches(revision) && revision.equals(receipt.revision, true)) { "Qualification source revision changed" }
        val title = document.optionalText("scenario", 512) ?: "Recorded performance evidence"
        val status = document.optionalText("end_to_end_status", 64) ?: "NOT_RECORDED"
        require(status in scenarioStates || status == "NOT_RECORDED")
        val metrics = mutableListOf<GitHubProgressMetric>()
        val limitations = mutableListOf<String>()
        val cold = document["cold_index"] as? JsonObject ?: document["cold"] as? JsonObject
        val incremental = document["incremental_index"] as? JsonObject ?: document["incremental"] as? JsonObject
        val job = document["job"] as? JsonObject
        val indexMetrics = incremental?.get("metrics") as? JsonObject
        val coldMetrics = cold?.get("metrics") as? JsonObject
        val coldSeconds = coldMetrics?.measurement("index_ms")?.div(1000) ?: cold?.measurement("seconds")
        val incrementalSeconds = indexMetrics?.measurement("index_ms")?.div(1000) ?: incremental?.measurement("seconds")
        fun count(label: String, value: Long?) {
            value?.let { metrics += GitHubProgressMetric(label, it.toString()) }
        }
        fun time(label: String, value: Double?) {
            value?.let { metrics += GitHubProgressMetric(label, decimal(it), "seconds") }
        }
        count("Repository files processed", incremental?.number("files") ?: job?.number("completed_files") ?: document.number("processed"))
        time("Cold indexing", coldSeconds)
        time("Incremental indexing", incrementalSeconds)
        if (coldSeconds != null && incrementalSeconds != null && coldSeconds > 0 && incrementalSeconds > 0) {
            val speedup = coldSeconds / incrementalSeconds
            if (speedup.isFinite()) metrics += GitHubProgressMetric("Incremental indexing speedup", decimal(speedup), "×")
        }
        count("Cached files reused", indexMetrics?.number("cache_hits"))
        count("Files requiring parsing", indexMetrics?.number("parsed_files"))
        val states = incremental?.get("states") as? JsonObject ?: incremental?.get("file_states") as? JsonObject ?: document["file_statuses"] as? JsonObject
        val partial = states?.number("partial") ?: job?.number("partial_files")
        val unsupported = states?.number("unsupported") ?: job?.number("unsupported_files")
        if (partial != null && partial > 0) limitations += "$partial files remained partially indexed."
        if (unsupported != null && unsupported > 0) limitations += "$unsupported files were unsupported."
        if (incremental?.boolean("coverage_complete") == false || job?.boolean("coverage_complete") == false) {
            limitations += "Processing completion does not establish complete source coverage."
        }
        val coverage = document["coverage"] as? JsonObject
        if (coverage != null) {
            val observed = coverage.number("observed_unique")
            val expected = coverage.number("expected")
            if (observed != null && expected != null) {
                require(coverage.boolean("complete") != true || observed == expected) { "Inconsistent complete inventory" }
                metrics += GitHubProgressMetric("Changed-file inventory verified", "$observed/$expected")
            } else {
                count("Changed files observed", observed)
                count("Changed files expected", expected)
            }
            if (coverage.boolean("complete") != true) limitations += "The changed-file inventory is not recorded as complete."
            coverage.number("missing")?.takeIf { it > 0 }?.let { limitations += "$it changed files were missing from the inventory." }
        }
        time(if (coverage != null) "Inventory inspection time" else "Recorded elapsed time", document.measurement("elapsed_seconds"))
        if (metrics.isEmpty()) return null
        val revisions = (document["input_revisions"] as? JsonArray).orEmpty().map { element ->
            val input = (element as? JsonPrimitive)?.contentOrNull ?: error("Invalid benchmark input revision")
            require(sha.matches(input))
            input
        }
        require(revisions.size <= 64)
        return GitHubProgressBenchmark(
            title,
            receipt.path,
            revision,
            document.optionalText("environment", 2048) ?: receipt.environment ?: "Environment not recorded",
            document.optionalText("scope", 8192),
            status,
            metrics,
            limitations,
            revisions
        )
    }

    private fun receipt(value: JsonObject): GitHubProgressReceipt {
        val path = value.requiredText("path", 1024)
        val revision = value.requiredText("revision", 40)
        val checksum = value.requiredText("sha256", 64)
        require(safePath(path) && sha.matches(revision) && digest.matches(checksum)) { "Invalid qualification receipt metadata" }
        return GitHubProgressReceipt(path, revision, checksum, value.optionalText("environment", 2048))
    }

    private fun document(text: String): JsonObject {
        require(text.isNotBlank() && text.length <= MAX_DOCUMENT_BYTES && text.toByteArray(Charsets.UTF_8).size <= MAX_DOCUMENT_BYTES)
        var depth = 0
        var quoted = false
        var escaped = false
        for (character in text) {
            if (quoted) {
                if (escaped) {
                    escaped = false
                } else if (character == '\\') {
                    escaped = true
                } else if (character == '"') {
                    quoted = false
                }
            } else {
                when (character) {
                    '"' -> quoted = true
                    '{', '[' -> {
                        depth++
                        require(depth <= 64) { "Progress document exceeds nesting budget" }
                    }
                    '}', ']' -> depth--
                }
            }
        }
        return Json.parseToJsonElement(text) as? JsonObject ?: error("Expected a progress document")
    }

    private fun safePath(path: String): Boolean = path.isNotBlank() &&
        path.length <= 1024 &&
        path.matches(Regex("[A-Za-z0-9_./-]+")) &&
        path.split('/').all { it.isNotBlank() && it != "." && it != ".." }

    private fun compareRuns(left: JsonObject, right: JsonObject): Int {
        val id = (left.number("id") ?: 0).compareTo(right.number("id") ?: 0)
        if (id != 0) return id
        val attempt = (left.number("run_attempt") ?: 0).compareTo(right.number("run_attempt") ?: 0)
        if (attempt != 0) return attempt
        fun updated(value: JsonObject) = value.optionalText("updated_at")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0
        return updated(left).compareTo(updated(right))
    }

    private fun JsonObject.requiredObject(key: String): JsonObject = get(key) as? JsonObject ?: error("Missing progress object: $key")

    private fun JsonObject.requiredArray(key: String, limit: Int): JsonArray {
        val values = get(key) as? JsonArray ?: error("Missing progress list: $key")
        require(values.size <= limit)
        return values
    }

    private fun JsonObject.requiredText(key: String, limit: Int): String = requireNotNull(optionalText(key, limit)) { "Missing progress value: $key" }

    private fun JsonObject.optionalText(key: String, limit: Int = 2048): String? {
        val value = (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        require(value.length <= limit) { "Progress value exceeds display budget" }
        return value
    }

    private fun JsonObject.number(key: String): Long? = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0 }

    private fun JsonObject.measurement(key: String): Double? = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull?.takeIf { it.isFinite() && it >= 0 }

    private fun JsonObject.boolean(key: String): Boolean? = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

    private fun decimal(value: Double): String = String.format(Locale.ROOT, "%.2f", value)
}
