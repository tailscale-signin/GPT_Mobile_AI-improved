package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Evidence-only terminal fallback. It never performs work or claims request acceptance. */
internal object GitHubPartialReport {
    fun observe(call: ProviderEvent.ToolCall, result: AgentToolResult): JsonObject? {
        val operation = GitHubOperationTool.operationName(call.name) ?: return null
        if (result.isError || "view_cursor" in call.arguments) return null
        val source = ((result.retainedContent ?: result.content) as? ToolResultContent.Json)?.value as? JsonObject ?: return null
        val summary = (result.executionReceipt?.get("semantic_summary") as? JsonObject) ?: GitHubSemanticSummary.from(operation, call.arguments, source)
        return observation(summary, JsonPrimitive(call.callId), GitHubEvidenceOrigin.classify(result.dispatched, result.sharedResult, result.executionReceipt) == "CACHED" || source["schema"] == JsonPrimitive("github.repeat.v1"))
    }

    fun fromReceipts(receipts: Map<String, JsonObject>): String = render(
        receipts.values.filter { it["trusted"] == JsonPrimitive(true) && it["verification_eligible"] != JsonPrimitive(false) && it["success"] == JsonPrimitive(true) }
            .mapNotNull { receipt ->
                val source = receipt["result"] as? JsonObject
                val args = receipt["arguments"] as? JsonObject ?: return@mapNotNull null
                if ("view_cursor" in args) return@mapNotNull null
                val previous = receipt["semantic_summary"] as? JsonObject
                val log = receipt.text("tool").githubOperationFamily() == "github_ci" && args.text("action") in setOf("logs", "failure")
                val summary = if (source == null) {
                    // A compact receipt is an observation, not the original source.
                    // Only a digest-bound exact CI log survives missing source bytes.
                    previous?.takeIf { retainedCiLogMatches(receipt, args, it) } ?: return@mapNotNull null
                } else {
                    val refreshed = if (previous == null || log && "ci_log_observation" !in previous) GitHubSemanticSummary.from(receipt.text("tool"), args, source) else null
                    if (previous == null || refreshed != null && ("ci_log_observation" in refreshed || "apk_size_failure" in refreshed || "diagnostic_excerpts" in refreshed)) refreshed ?: return@mapNotNull null else previous
                }
                observation(summary, receipt["receipt_id"] ?: JsonPrimitive("unknown"), GitHubEvidenceOrigin.of(receipt) == "CACHED" || source?.get("schema") == JsonPrimitive("github.repeat.v1"), receipt["observed_at_ms"])
            }
    )

    fun render(observations: Collection<JsonObject>): String {
        val seen = mutableSetOf<Triple<String, String, String>>()
        val facts = observations.filter { row ->
            val digest = row.text("source_result_sha256")
            if (digest.isBlank()) return@filter true
            val firstObservation = seen.add(Triple(row.text("operation"), row.text("action"), digest))
            firstObservation || row["reused_observation"] != JsonPrimitive(true)
        }
        fun cite(row: JsonObject): String {
            val timestamp = row.text("observed_at_ms").toLongOrNull()?.takeIf { it > 0 }
            val captured = timestamp?.let { runCatching { java.time.Instant.ofEpochMilli(it).toString() }.getOrNull() }
            return " (receipt `${safe(row.text("receipt_id"))}`" + captured?.let { "; observed $it" }.orEmpty() + ")."
        }
        val lines = mutableListOf<String>()
        val exactLogs = facts.filter { it["ci_log_observation"] is JsonObject }
            .groupBy { fact ->
                val log = fact.getValue("ci_log_observation") as JsonObject
                listOf("head_sha", "run_id", "run_attempt", "job_id").map { log.text(it) }
            }.values.toList().takeLast(4)
        for (observed in exactLogs) {
            val row = observed.last()
            val log = row.getValue("ci_log_observation") as JsonObject
            val identity = "run ${log.text("run_id")}, attempt ${log.text("run_attempt")}, job ${log.text("job_id")}, commit `${log.text("head_sha")}`"
            lines += "Captured CI log: $identity. Root cause and repair remain unverified" + cite(row)
            val raised = observed.firstNotNullOfOrNull { fact ->
                val details = fact.getValue("ci_log_observation") as JsonObject
                GitHubCiException.from(details["failed_step_exception"] as? JsonObject, details.text("captured_total_lines").toIntOrNull() ?: 0)?.let { it to fact }
            }
            raised?.let { (exception, fact) ->
                val place = exception.path?.let { ", in `${safe(it)}` line ${exception.sourceLine}" }.orEmpty()
                lines += "The failed step stopped with ${safe(exception.type)} at line ${exception.line}$place ($identity; captured log only, not a proven cause)" + cite(fact)
            }
            observed.flatMap { fact ->
                val details = fact.getValue("ci_log_observation") as JsonObject
                (details["failure_signal_locations"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().map { it to fact }
            }.filter { (signal, _) -> raised == null || signal.text("category") != "UNKNOWN" }.distinctBy { it.first }.take(GitHubCiLogPage.signalCategories.size).forEach { (signal, fact) ->
                val kind = signal.text("category").let { if (it == "UNKNOWN") "Unclassified error line" else "Diagnostic signal ${safe(it)}" }
                lines += "$kind at line ${safe(signal.text("line"))} ($identity; captured log only, not a proven cause)" + cite(fact)
            }
            observed.flatMap { fact ->
                (fact["diagnostic_excerpts"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().map { it to fact }
            }.filter { (excerpt, _) -> raised == null || !GitHubCiException.namesOnlyTheExitCode(excerpt.text("text")) }.distinctBy { it.first }.take(4).forEach { (excerpt, fact) ->
                val line = excerpt.text("line").toIntOrNull()?.takeIf { it > 0 } ?: return@forEach
                lines += "Job log line $line: ${safe(GitHubCiException.withoutTimestamp(excerpt.text("text")))} ($identity)" + cite(fact)
            }
        }
        facts.lastOrNull { it["diagnostic_excerpts"] is JsonArray && "ci_log_observation" !in it }?.let { row ->
            (row["diagnostic_excerpts"] as JsonArray).filterIsInstance<JsonObject>().take(4).forEach { excerpt ->
                val line = excerpt.text("line").toIntOrNull()?.takeIf { it > 0 } ?: return@forEach
                lines += "Historical job log line $line: ${safe(excerpt.text("text"))} (exact attempt identity not retained)" + cite(row)
            }
        }
        facts.filter { it["failed_job_step"] is JsonObject }.distinctBy { it["failed_job_step"] }.takeLast(4).forEach { row ->
            val failure = row.getValue("failed_job_step") as JsonObject
            val exact = failure["attempt_identity_verified"] == JsonPrimitive(true)
            val scope = if (exact) "run ${failure.text("run_id")}, attempt ${failure.text("run_attempt")}, " else "attempt identity incomplete, "
            lines += "Failed step ${safe(failure.text("step"))} ($scope job ${safe(failure.text("job_id"))}, commit `${safe(failure.text("head_sha"))}`); cause not established" + cite(row)
        }
        facts.flatMap { row -> (row[GitHubStoppedJobs.KEY] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().map { it to row } }
            .distinctBy { (job, _) -> job["job_id"] to job["run_attempt"] }.takeLast(6).forEach { (job, row) ->
                lines += GitHubStoppedJobs.describe(job, ::safe) + cite(row)
            }
        facts.filter { it["apk_size_failure"] is JsonObject }
            .distinctBy { it["apk_size_failure"] }.takeLast(3).forEach { row ->
                lines += GitHubCiSizeGate.describe(row.getValue("apk_size_failure") as JsonObject) + cite(row)
            }
        facts.lastOrNull { it.text("commit_sha").isNotBlank() }?.let { row ->
            lines += "Observed revision: `${row.text("commit_sha")}`" + row.text("branch").takeIf(String::isNotBlank)?.let { " on `${safe(it)}`" }.orEmpty() + cite(row)
        }
        facts.lastOrNull { "open_pull_requests_observed" in it }?.let { row ->
            val coverage = if (row["open_pull_request_inventory_complete"] == JsonPrimitive(true)) "complete captured list" else "captured page; inventory is incomplete"
            lines += "Open pull requests observed: ${row["open_pull_requests_observed"]} ($coverage)" + cite(row)
        }
        facts.lastOrNull { "open_issue_count" in it || "open_pull_request_count" in it }?.let { row ->
            val counts = listOfNotNull(
                row["open_issue_count"]?.let { "$it open issues" },
                row["open_pull_request_count"]?.let { "$it open pull requests" }
            ).joinToString(" and ")
            lines += "Repository counts at observation: $counts. Counts do not establish code or test health" + cite(row)
        }
        facts.lastOrNull { "latest_workflow" in it }?.let { row ->
            val run = row["latest_workflow"] as JsonObject
            lines += "Latest observed workflow: ${safe(run.text("name").ifBlank { "unnamed workflow" })}, status ${safe(run.text("status").ifBlank { "unknown" })}, conclusion ${safe(run.text("conclusion").ifBlank { "not available" })}. This is one workflow observation; skipped is not a passed test suite" + cite(row)
        }
        facts.lastOrNull { "workflow_definitions_observed" in it }?.let { row ->
            val coverage = if (row["workflow_inventory_complete"] == JsonPrimitive(true)) "complete captured inventory" else "incomplete captured inventory"
            lines += "Workflow definitions observed: ${row["workflow_definitions_observed"]} ($coverage). Listing definitions does not run or verify those workflows" + cite(row)
        }
        facts.lastOrNull { it["failure_query_complete"] == JsonPrimitive(true) && it["failed_runs_observed"] == JsonPrimitive(0) }?.let { row ->
            lines += "No failed workflow runs were returned by the complete failure query for `${row.text("commit_sha")}`. Required checks and newly executed tests remain separate observations" + cite(row)
        }
        facts.lastOrNull { "check_counts" in it }?.let { row ->
            val counts = row["check_counts"] as JsonObject
            val coverage = if (row["check_inventory_complete"] == JsonPrimitive(true)) "complete captured check list" else "partial captured check list"
            lines += "Checks: ${counts["successful"]} successful, ${counts["skipped"]} skipped, ${counts["in_progress"]} in progress, ${counts["failed"]} failed and ${counts["other_completed"]} other completed ($coverage)" + row.text("commit_sha").takeIf(String::isNotBlank)?.let { " at `$it`" }.orEmpty() + cite(row)
        }
        facts.lastOrNull { "required_checks_state" in it }?.takeIf { it["required_checks_state"] == JsonPrimitive("UNKNOWN") }?.let { row ->
            val recovery = when (row.text("status_policy_recovery_hint")) {
                "CHECK_AUTHENTICATION" -> " Check the selected connection's authentication."
                "CHECK_PROTECTION_READ_PERMISSION" -> " Check authorized branch protection read access."
                "CHECK_RULES_READ_PERMISSION" -> " Check authorized branch rules read access."
                "CHECK_POLICY_READ_PERMISSIONS" -> " Check authorized branch protection and rules read access."
                "WAIT_RATE_LIMIT" -> " Wait for the recorded rate limit to reset."
                else -> " Refresh both policy observations at the selected head."
            }
            lines += "Required-check policy is unknown because protection or rules details were unavailable.$recovery Merge readiness remains unverified" + cite(row)
        }
        facts.lastOrNull { it["comparison_observed"] == JsonPrimitive(true) }?.let { row ->
            lines += "Comparison captured: `${row.text("base_sha")}` → `${row.text("head_sha")}`. Source-review completion remains unverified" + cite(row)
        }
        val sourceRows = facts.flatMap { fact ->
            (fact["source_ranges"] as? kotlinx.serialization.json.JsonArray).orEmpty().filterIsInstance<JsonObject>().map { it to fact }
        }.associateBy { (row, _) -> row.text("commit_sha") to row.text("path") }.values
        sourceRows.toList().takeLast(12).forEach { (row, fact) ->
            val unread = row["first_unread"] as? JsonObject
            val coverage = if (unread != null) "First unread lines ${unread.text("start_line")}–${unread.text("end_line")}" else "All recorded lines captured"
            lines += "${safe(row.text("path"))}: ${row.text("captured_lines")} lines captured. $coverage" + cite(fact)
        }
        return if (lines.isEmpty()) "" else "**Established observations**\n\n" + lines.joinToString("\n") { "- $it" } + "\n\nThese retained observations do not establish completion of the requested task."
    }

    /** Explicitly disclose source spans omitted by the bounded automatic queue. */
    fun clippedSourceScope(review: JsonObject): String? {
        val queue = review["source_work_queue"] as? JsonObject ?: return null
        val clipped = queue.text("truncated_hunk_spans").toIntOrNull()?.takeIf { it > 0 } ?: return null
        return "$clipped diff hunk side(s) exceed the automatic source-window limit. Additional targeted reads are required; changed-source coverage remains incomplete."
    }

    /** The comparison checkpoint owns these counts. A captured file is still open for correctness review. */
    fun reviewProgress(review: JsonObject, receipts: Map<String, JsonObject>, now: Long, epoch: Long): String? {
        val coverage = review["comparison_coverage"] as? JsonObject ?: return null
        val head = review.text("head_sha")
        val base = review.text("base_sha")
        val revision = Regex("[a-fA-F0-9]{40}")
        if (!revision.matches(head) || !revision.matches(base) || review.text("repository").isBlank() || review.text("binding").isBlank()) return null
        val complete = review["comparison_verified"] == JsonPrimitive(true)
        val checks = GitHubStatusEvidence.checks(
            receipts.filterValues { it["repository"] == review["repository"] && it["binding"] == review["binding"] },
            head,
            now,
            epoch
        )
        return buildString {
            append("**Branch comparison** · ").append(if (complete) "Compared" else "Reviewing")
            append(" `").append(base).append("` with `").append(head).append("`. ")
            append("The review captured source for ").append(coverage.text("changed_files_with_source_observation"))
            append(" of ").append(coverage.text("changed_files_observed"))
            append(if (complete) " changed files." else " observed changed files; the changed-file inventory is incomplete, so this is not the full review scope.")
            append(" Correctness findings still need verification.")
            val comparisonReceipts = (review["comparison_receipt_ids"] as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>()
                .map { it.content }.filter(receipts::containsKey).take(2)
            if (comparisonReceipts.isNotEmpty()) append(" Comparison receipts: ").append(comparisonReceipts.joinToString(", ") { "`${safe(it)}`" }).append('.')
            if (!complete) {
                review.text("detail").takeIf { it.length in 16..600 }?.let {
                    append("\n\n**Remaining comparison** · ").append(safe(it))
                }
            }
            val pending = (coverage["pending_source_paths"] as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>().take(3)
            if (pending.isNotEmpty()) {
                append("\n\n**Files still to inspect** · ").append(pending.joinToString(", ") { "`${safe(it.content)}`" })
                if (coverage.text("changed_files_without_source_observation").toIntOrNull()?.let { it > pending.size } == true) append(" and others")
                append('.')
            }
            clippedSourceScope(review)?.let { append("\n\n**Source scope** · ").append(it) }
            append("\n\n**Validation** · ")
            if (checks.receiptIds.isEmpty()) {
                append("Check results for this head remain unverified.")
            } else {
                append("The ").append(if (checks.complete) "complete" else "partial").append(" check snapshot recorded ")
                append(checks.observedChecks).append(" checks and ").append(checks.observedStatuses).append(" commit statuses")
                if (checks.outcomes.isNotEmpty()) append(" (").append(checks.outcomes.entries.joinToString(", ") { "${it.value} ${it.key}" }).append(')')
                append("; receipts ").append(checks.receiptIds.take(2).joinToString(", ") { "`${safe(it)}`" })
                if (checks.receiptIds.size > 2) append(" and others in the saved ledger")
                append('.')
            }
            compareCiFailures(review, receipts, now, epoch)?.let { append("\n\n").append(it) }
        }
    }

    private data class FailedLocation(
        val signature: List<String>,
        val workflow: String,
        val job: String,
        val step: String,
        val runId: String,
        val attempt: String,
        val jobId: String,
        val runReceipt: String,
        val jobReceipt: String
    )

    /** Positive matched failure locations are observations, never proof of equal root causes. */
    internal fun compareCiFailures(review: JsonObject, receipts: Map<String, JsonObject>, now: Long, epoch: Long): String? {
        val base = review.text("base_sha")
        val head = review.text("head_sha")
        val repository = review.text("repository")
        val binding = review.text("binding")
        val sha = Regex("[a-fA-F0-9]{40}")
        if (!sha.matches(base) || !sha.matches(head) || base.equals(head, true) || repository.isBlank() || binding.isBlank()) return null
        val scoped = receipts.filterValues {
            it.text("repository").equals(repository, true) &&
                it.text("binding") == binding &&
                it["success"] == JsonPrimitive(true) &&
                GitHubStatusEvidence.fresh(it, now, epoch) &&
                it.text("tool").githubOperationFamily() == "github_ci" &&
                (it["arguments"] as? JsonObject)?.containsKey("view_cursor") == false
        }
        fun failures(revision: String): List<FailedLocation> {
            val current = GitHubObservedWorkflowRuns.current(scoped.values, JsonPrimitive(revision))
                .filter { it.text("status") == "completed" && it.text("conclusion") == "failure" }
                .associateBy { it.text("id") }
            val observed = linkedMapOf<String, Pair<String, JsonObject>>()
            for ((id, receipt) in scoped) {
                val args = receipt["arguments"] as? JsonObject ?: continue
                val data = GitHubStatusEvidence.data(receipt) ?: continue
                val rows = when (args.text("action")) {
                    "runs" -> {
                        val requested = listOfNotNull(args["commit_sha"], args["head_sha"])
                        if (requested.isEmpty() || requested.any { it != JsonPrimitive(revision) }) continue
                        (data["workflow_runs"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                    }
                    "run", "status" -> {
                        if (args.text("run_id") != data.text("id") || args.text("expected_head_sha") != revision) continue
                        listOf(data)
                    }
                    else -> continue
                }
                for (run in rows) {
                    val latest = current[run.text("id")] ?: continue
                    if (run.text("head_sha") != revision ||
                        run.text("status") != "completed" ||
                        run.text("conclusion") != "failure" ||
                        run.text("run_attempt").toIntOrNull()?.let { it > 0 && it.toString() == latest.text("run_attempt") } != true
                    ) {
                        continue
                    }
                    observed[run.text("id")] = id to run
                }
            }
            val locations = mutableListOf<FailedLocation>()
            for ((id, receipt) in scoped) {
                val args = receipt["arguments"] as? JsonObject ?: continue
                if (args.text("action") !in setOf("jobs", "job") || args.text("expected_head_sha") != revision) continue
                val runId = args.text("run_id").takeIf { it.toLongOrNull()?.let { number -> number > 0 } == true } ?: continue
                val (runReceipt, run) = observed[runId] ?: continue
                val attempt = args.text("run_attempt").takeIf { it == run.text("run_attempt") } ?: continue
                val workflow = run.text("workflow_id").takeIf { it.toLongOrNull()?.let { number -> number > 0 } == true } ?: continue
                val event = run.text("event").takeIf { it.isNotBlank() && it.length <= 80 } ?: continue
                val data = GitHubStatusEvidence.data(receipt) ?: continue
                val jobs = if (args.text("action") == "jobs") {
                    if (data.text("run_id") != runId || data.text("run_attempt") != attempt || data.text("head_sha") != revision) continue
                    (data["jobs"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                } else {
                    if (args.text("job_id") != data.text("id")) continue
                    listOf(data)
                }
                for (job in jobs) {
                    if (job.text("run_id") != runId ||
                        job.text("head_sha") != revision ||
                        job.text("status") != "completed" ||
                        job.text("conclusion") != "failure" ||
                        job.text("run_attempt").ifBlank { data.text("run_attempt") } != attempt
                    ) {
                        continue
                    }
                    val jobId = job.text("id").takeIf { it.toLongOrNull()?.let { number -> number > 0 } == true } ?: continue
                    val jobName = job.text("name").takeIf { it.isNotBlank() && it.length <= 160 } ?: continue
                    for (step in (job["steps"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
                        if (step.text("status") != "completed" || step.text("conclusion") != "failure") continue
                        val name = step.text("name").takeIf { it.isNotBlank() && it.length <= 160 } ?: continue
                        locations += FailedLocation(listOf(workflow, event, jobName, name), run.text("name").ifBlank { workflow }, jobName, name, runId, attempt, jobId, runReceipt, id)
                    }
                }
            }
            return locations.distinctBy { listOf(it.runId, it.attempt, it.jobId) + it.signature }
        }
        val diagnosticReceipts = scoped.mapNotNull { (id, receipt) ->
            GitHubCiDiagnosticEvidence.observe(receipt)?.let { id to it }
        }
        fun diagnostics(revision: String, location: FailedLocation): List<Pair<String, JsonObject>> =
            diagnosticReceipts.filter { (_, log) ->
                log.text("head_sha") == revision &&
                    log.text("run_id") == location.runId &&
                    log.text("run_attempt") == location.attempt &&
                    log.text("job_id") == location.jobId
            }.flatMap { (id, log) ->
                (log["signatures"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().map { id to it }
            }

        val baseFailures = failures(base)
        val headFailures = failures(head)
        if (baseFailures.isEmpty() && headFailures.isEmpty()) return null
        val shared = headFailures.mapNotNull { candidate ->
            baseFailures.firstOrNull { it.signature == candidate.signature }?.let { it to candidate }
        }.distinctBy { it.second.signature }
        val baseOnly = baseFailures.map { it.signature }.distinct().count { signature -> headFailures.none { it.signature == signature } }
        val headOnly = headFailures.map { it.signature }.distinct().count { signature -> baseFailures.none { it.signature == signature } }
        return buildString {
            append("**CI failure-location comparison** · Base `").append(base).append("` and head `").append(head).append("`. ")
            append(shared.size).append(" matching failed workflow/event/job/step location(s); ")
            append(baseOnly).append(" unmatched observed base location(s), ").append(headOnly).append(" unmatched observed head location(s). ")
            append("Unmatched observations do not establish absence on the other revision, and matching locations do not establish a common cause.")
            for ((before, after) in shared.take(4)) {
                append("\n- ").append(safe(after.workflow)).append(" / ").append(safe(after.job)).append(" / ").append(safe(after.step))
                append(": base run ").append(before.runId).append(" attempt ").append(before.attempt).append(" job ").append(before.jobId)
                append(" (receipts `").append(safe(before.runReceipt)).append("`, `").append(safe(before.jobReceipt)).append("`); head run ")
                append(after.runId).append(" attempt ").append(after.attempt).append(" job ").append(after.jobId)
                append(" (receipts `").append(safe(after.runReceipt)).append("`, `").append(safe(after.jobReceipt)).append("`).")
                val beforeSignals = diagnostics(base, before)
                val afterSignals = diagnostics(head, after)
                val common = afterSignals.mapNotNull { (headId, signal) ->
                    beforeSignals.firstOrNull { (_, old) -> old.text("signature") == signal.text("signature") }?.let { (baseId, old) ->
                        Triple(signal.text("signature"), baseId to old.text("line"), headId to signal.text("line"))
                    }
                }.distinctBy { it.first }
                if (beforeSignals.isEmpty() || afterSignals.isEmpty()) {
                    append(" Diagnostic signature comparison unavailable: exact log excerpts are missing on one or both sides.")
                } else if (common.isEmpty()) {
                    append(" No matching diagnostic signatures in the captured job excerpts; unobserved log ranges remain unknown.")
                } else {
                    append(" Matching job-level diagnostic signatures (not proof of a shared cause or step attribution):")
                    for ((signature, beforeLine, afterLine) in common.take(4)) {
                        append(" ").append(safe(signature)).append(" [base line ").append(safe(beforeLine.second))
                        append(", receipt `").append(safe(beforeLine.first)).append("`; head line ").append(safe(afterLine.second))
                        append(", receipt `").append(safe(afterLine.first)).append("`].")
                    }
                }
            }
        }
    }

    private fun retainedCiLogMatches(receipt: JsonObject, args: JsonObject, summary: JsonObject): Boolean {
        if (receipt.text("tool").githubOperationFamily() != "github_ci" ||
            args.text("action") != "logs" ||
            summary.text("schema") != "github.semantic-summary.v1" ||
            summary.text("operation") != "github_ci" ||
            summary.text("action") != "logs"
        ) {
            return false
        }
        val digest = summary.text("source_result_sha256").takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: return false
        if (receipt.text("source_result_sha256") != digest) return false
        val log = summary["ci_log_observation"] as? JsonObject ?: return false
        val head = args.text("expected_head_sha").takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) } ?: return false
        return log.text("head_sha").equals(head, true) &&
            log.text("scope") == "CAPTURED_LOG_ONLY" &&
            log["failure_cause_verified"] == JsonPrimitive(false) &&
            listOf("run_id", "run_attempt", "job_id").all { key ->
                val id = args.text(key).toLongOrNull()?.takeIf { it > 0 }
                id != null && log.text(key).toLongOrNull() == id
            }
    }

    private fun observation(summary: JsonObject, receiptId: kotlinx.serialization.json.JsonElement, reused: Boolean, observedAt: kotlinx.serialization.json.JsonElement? = null): JsonObject {
        val time = (observedAt as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toLongOrNull()?.takeIf { it > 0 }
        return JsonObject(summary + mapOf("receipt_id" to receiptId, "reused_observation" to JsonPrimitive(reused)) + if (time != null) mapOf("observed_at_ms" to JsonPrimitive(time)) else emptyMap())
    }

    private fun safe(value: String) = value.replace(Regex("[\\p{Cntrl}`<>\\[\\]|]"), " ").take(180)
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
