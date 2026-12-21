package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** One policy is applied before binding tools and again before opening the model loop. */
internal object GitHubExecutionLimits {
    val deadlineSources = setOf("ACCEPTED_TASK_CONTRACT", "EXPLICIT_USER_REQUEST", "EXPLICIT_USER_CONTINUATION")

    enum class DeadlineCheck { ADMISSION, BEFORE_TOOL_RESTORE, BEFORE_MODEL_LOOP, MODEL_LOOP_TIMEOUT, VERIFIED_SESSION_ENTRY }

    data class Admission(val observation: String, val remainingMillis: Long?, val timing: JsonObject, val contractRequired: Boolean) {
        fun failure(check: DeadlineCheck = DeadlineCheck.ADMISSION): ProviderEvent.Failed? {
            val failure = when (observation) {
                "WINDOW_EXPIRED" -> expiredTaskFailure(check)
                "CONTRACT_UNAVAILABLE", "TIMING_UNAVAILABLE" -> if (contractRequired) {
                    admissionFailure("GITHUB_TASK_IDENTITY_CHANGED", "The saved task contract or its time allowance is unavailable. Restore the accepted task before starting more work.", "RESTORE_ACCEPTED_TASK_CONTRACT")
                } else {
                    null
                }
                else -> null
            } ?: return null
            val details = failure.failureDetails.orEmpty() + timing
            val clockDetails = if (observation == "WINDOW_EXPIRED" && timing["task_deadline_clock"] == JsonPrimitive("ACTIVE_EXCLUDING_USER_CHOICES")) {
                details + ("time_window_counts_waits" to JsonPrimitive(false))
            } else {
                details
            }
            return failure.copy(failureDetails = JsonObject(clockDetails))
        }
    }

    fun admission(contract: JsonObject?, observedAt: Long, contractRequired: Boolean = true): Admission {
        val timing = deadlineTiming(contract, observedAt)
        val observation = (timing["task_deadline_observation"] as JsonPrimitive).content
        val end = (contract?.get("deadline_at_ms") as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
        val remaining = when (observation) {
            "WINDOW_OPEN" -> requireNotNull(end) - observedAt
            "WINDOW_EXPIRED" -> 0L
            "TIMING_UNAVAILABLE", "CONTRACT_UNAVAILABLE" -> if (contractRequired) 0L else null
            else -> null
        }
        return Admission(observation, remaining, timing, contractRequired)
    }

    fun validDeadlineGrant(grant: JsonObject, contract: JsonObject, observed: Long): Boolean {
        fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
        val source = contract.number("source_message_id") ?: return false
        val start = grant.number("accepted_at_ms") ?: return false
        val end = grant.number("deadline_at_ms") ?: return false
        val originalEnd = contract.number("deadline_at_ms") ?: return false
        val previousEnd = grant.number("previous_deadline_at_ms") ?: return false
        val duration = grant.number("authorized_duration_ms") ?: return false
        return grant["schema"] == JsonPrimitive("github.deadline-grant.v1") &&
            grant["binding"] == contract["binding"] &&
            grant["source_message_id"] == contract["source_message_id"] &&
            (grant["repository"] == null || grant["repository"] == contract["repository"]) &&
            grant["authorization_source"] == JsonPrimitive("EXPLICIT_USER_MESSAGE") &&
            (grant.number("grant_message_id") ?: 0) > source &&
            start in 0..observed &&
            previousEnd >= originalEnd &&
            previousEnd - start <= 999 &&
            duration in 60_000L..86_400_000L &&
            end >= start &&
            end - start == duration
    }

    fun withDecisionWaits(contract: JsonObject?, grant: JsonObject?, observed: Long, contractRequired: Boolean): Admission {
        val effective = grant ?: contract

        val acceptedAt = (effective?.get("accepted_at_ms") as? JsonPrimitive)?.longOrNull
        val waits = (contract?.get("decision_waits") as? JsonObject)?.values.orEmpty().mapNotNull { value ->
            val row = value as? JsonObject ?: return@mapNotNull null
            val offered = (row["offered_at_ms"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
            offered to (row["answered_at_ms"] as? JsonPrimitive)?.longOrNull
        }
        val requestedTask = (contract?.get("requested_actions") as? JsonPrimitive)?.contentOrNull.orEmpty()
        val paused = if (GitHubDecisionWaitClock.allowsPause(requestedTask)) acceptedAt?.let { GitHubDecisionWaitClock.pausedMillis(it, observed, waits) } ?: 0 else 0
        val admission = admission(effective, observed - paused, contractRequired)
        return if (paused == 0L) {
            admission
        } else {
            admission.copy(
                timing = JsonObject(
                    admission.timing + buildJsonObject {
                        put("task_deadline_clock", "ACTIVE_EXCLUDING_USER_CHOICES")
                        put("task_user_choice_wait_ms", paused)
                    }
                )
            )
        }
    }

    fun admissionFailure(code: String, message: String, recovery: String): ProviderEvent.Failed = ProviderEvent.Failed(
        message,
        errorCode = code,
        taskOutcome = "BLOCKED",
        failureDetails = buildJsonObject {
            put("failed_stage", "admission")
            put("failure_origin", "APPLICATION")
            put("recovery_action", recovery)
            put("resume_allowed", false)
            put("request_replay_allowed", false)
            put("dispatched", false)
            put("retryable", false)
        }
    )

    fun deadlineTiming(contract: JsonObject?, observedAt: Long): JsonObject = buildJsonObject {
        val start = (contract?.get("accepted_at_ms") as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
        val end = (contract?.get("deadline_at_ms") as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
        val state = when {
            contract == null -> "CONTRACT_UNAVAILABLE"
            start == null || start < 0 || observedAt < start -> "TIMING_UNAVAILABLE"
            "deadline_at_ms" !in contract -> "NO_ACCEPTED_DEADLINE"
            end == null || end < start -> "TIMING_UNAVAILABLE"
            observedAt < end -> "WINDOW_OPEN"
            else -> "WINDOW_EXPIRED"
        }
        put("task_deadline_observation", state)
        if (start != null && end != null && end >= start && start >= 0) {
            put("task_deadline_clock", "WALL_CLOCK")
            val source = if (contract?.containsKey("deadline_source") == true) {
                (contract["deadline_source"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            } else {
                "ACCEPTED_TASK_CONTRACT"
            }
            source?.takeIf { it in deadlineSources }?.let { put("task_deadline_source", it) }
            put("task_deadline_renewed", (contract?.get("grant_message_id") as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.let { it > 0 } == true)
            ((end - start) / 1000).takeIf { it <= 16_000_000 }?.let { put("task_deadline_window_seconds", it) }
            if (observedAt >= start) {
                ((observedAt - start) / 1000).takeIf { it <= 16_000_000 }?.let { put("task_deadline_elapsed_seconds", it) }
                ((end - observedAt).coerceAtLeast(0) / 1000).takeIf { it <= 16_000_000 }?.let { put("task_deadline_remaining_seconds", it) }
            }
            if (observedAt >= end) {
                ((observedAt - end) / 1000).takeIf { it <= 16_000_000 }?.let { put("task_deadline_overdue_seconds", it) }
            }
        }
    }

    fun expiredCheckpointKey(contract: JsonObject, grant: JsonObject?): String {
        val window = grant ?: contract
        val components = listOf(contract["binding"], contract["request_digest"], contract["source_message_id"], window["grant_message_id"], window["deadline_at_ms"])
        return "deadline_progress_current_" + GitHubEvidenceBook.digest(components.joinToString("|")).take(24)
    }

    private val renewal = Regex("""(?i)(?:please )?(?:resume|continue) for (?:another )?([1-9][0-9]{0,4}) (seconds?|minutes?|hours?)[.!]?""")
    const val RENEWAL_EXAMPLE = "Continue for 10 minutes"
    fun renewedDuration(text: String): Long? {
        val match = renewal.matchEntire(GitHubTaskContinuity.request(text)) ?: return null
        val multiplier = when (match.groupValues[2].lowercase(java.util.Locale.ROOT).first()) {
            'h' -> 3_600_000L
            'm' -> 60_000L
            else -> 1_000L
        }
        return (match.groupValues[1].toLong() * multiplier).takeIf { it in 60_000L..86_400_000L }
    }

    fun isExpiredFailure(details: String?): Boolean = details != null &&
        ("ACCEPTED_TASK_DEADLINE_REACHED" in details || "The task's time limit has been reached" in details || EXPIRED_MESSAGE in details)

    private const val EXPIRED_MESSAGE = "The accepted task time window ended before every criterion was verified."

    fun expiredTaskFailure(check: DeadlineCheck? = null) = ProviderEvent.Failed(
        "$EXPIRED_MESSAGE The exact checkpoint, receipts and unused tool-call allowance are saved. Send “$RENEWAL_EXAMPLE” to resume this same task; completed or uncertain operations will not be replayed.",
        errorCode = "GITHUB_TASK_INCOMPLETE",
        taskOutcome = "BLOCKED",
        failureDetails = buildJsonObject {
            put("diagnostic_area", "ACCEPTANCE")
            put("diagnostic_capture_mode", "INCIDENT")
            check?.let { put("task_deadline_check", it.name) }
            put("failed_stage", "task_budget")
            put("failure_origin", "APPLICATION")
            put("failure_domain", "APPLICATION_VERIFICATION")
            put("stop_reason", "ACCEPTED_TASK_DEADLINE_REACHED")
            put("task_state", "PAUSED")
            put("recovery_action", "AUTHORIZE_NEW_TIME_WINDOW")
            put("time_window_counts_waits", true)
            put("resume_allowed", true)
            put("resume_requires_time_grant", true)
            put("resume_from_checkpoint", true)
            put("remaining_tool_calls_preserved", true)
            put("dispatched", false)
            put("retryable", false)
        }
    )

    /** An explicit task duration survives continuations; an ordinary run timeout does not grant a new task. */
    fun requestedDurationMillis(task: String): Long? = task.lineSequence()
        .flatMap { line ->
            budgetClause.findAll(line).flatMap { duration.findAll(it.groupValues[1]) } +
                constrainedDuration.findAll(line) +
                persistentDuration.findAll(line)
        }
        .mapNotNull { match ->
            val amount = match.groupValues[1].toLongOrNull() ?: return@mapNotNull null
            val unit = when (match.groupValues[2].lowercase(java.util.Locale.ROOT).first()) {
                'h' -> 3_600_000L
                'm' -> 60_000L
                else -> 1_000L
            }
            amount.coerceAtMost(Long.MAX_VALUE / unit) * unit
        }.minOrNull()

    data class CallLimit(val effective: Int, val configured: Int, val workflow: Int, val scope: Int, val requested: Int?, val sources: List<String>) {
        fun description(): String = "$effective tool calls · limited by ${sources.joinToString(", ")}"
    }

    fun toolCalls(task: String, configured: Int, preset: GitHubWorkflowPreset): Int = callLimit(task, configured, preset).effective

    fun callLimit(task: String, configured: Int, preset: GitHubWorkflowPreset): CallLimit {
        val selected = GitHubWorkflowPreset.fromRequest(task) ?: preset
        val scopeLimit = when {
            // Health includes paged checks, policy, failures and a revision-bound
            // review read for each open PR. The four-read snapshot cap cannot
            // cover that accepted plan; explicit/profile ceilings still apply.
            GitHubStatusRequest.health(task) -> minOf(32, selected.toolCalls)
            // A routine status plan has four base observations plus scoped
            // schema discovery and possibly many revision-pinned check pages.
            // Give it the same bounded ceiling as health; the deterministic
            // planner still stops as soon as its accepted observations finish.
            GitHubStatusRequest.matches(task) -> minOf(32, selected.toolCalls)
            GitHubTestChecklist.integration(task) -> minOf(256, selected.toolCalls)
            selected.id == "diagnose_ci" -> selected.toolCalls
            GitHubTaskCoverage.boundedDiagnostic(task) -> 32
            GitHubRequestCompletion.informational(task) -> 64
            else -> selected.toolCalls
        }
        // Older generated presets embedded a tool ceiling in their prompt. It
        // is a preset default, not an explicit user limit. Keep separately
        // authored limits in the same request authoritative.
        val limitText = if (GitHubWorkflowPreset.fromRequest(task) != null) {
            task.lineSequence().filterNot { it.trim() == "Budget: at most ${selected.toolCalls} tool calls and ${selected.minutes} minutes. Preserve a checkpoint and identify remaining work if the budget ends." }.joinToString("\n")
        } else {
            task
        }
        val labelledLimits = limitText.lineSequence().flatMap { budgetClause.findAll(it) }.flatMap { toolCallCount.findAll(it.groupValues[1]) }
        val explicitLimit = (requestLimit.findAll(limitText) + labelledLimits).mapNotNull { it.groupValues[1].toLongOrNull() }
            .minOrNull()?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt() ?: Int.MAX_VALUE
        val admittedScope = if (configured == Int.MAX_VALUE) Int.MAX_VALUE else scopeLimit
        val effective = minOf(configured.coerceAtLeast(0), admittedScope, explicitLimit)
        val sources = buildList {
            if (effective == configured.coerceAtLeast(0)) add("profile/chat allowance")
            if (configured != Int.MAX_VALUE && effective == scopeLimit) add(if (scopeLimit == selected.toolCalls) "workflow preset" else "task scope policy")
            if (effective == explicitLimit) add("request ceiling")
        }
        return CallLimit(effective, configured.coerceAtLeast(0), selected.toolCalls, admittedScope, explicitLimit.takeUnless { it == Int.MAX_VALUE }, sources)
    }

    private val requestLimit = Regex(
        "(?i)\\b(?:at most|no more than|up to|maximum|max|limit(?:ed)?(?: to)?|budget(?: of)?)\\s*:?\\s*(\\d{1,10})\\s+tool[ -]calls?\\b"
    )
    private val duration = Regex("(?i)\\b(\\d{1,10})\\s*(seconds?|minutes?|hours?)\\b")
    private val toolCallCount = Regex("(?i)\\b(\\d{1,10})\\s+tool[ -]calls?\\b")
    private val budgetClause = Regex("(?i)(?:^\\s*|[.!?;]\\s+)(?:budget|time limit|deadline)\\s*:\\s*([^.!?;\\r\\n]+)")
    private val constrainedDuration = Regex("(?i)\\b(?:at most|no more than|within)\\s+(?:\\d{1,10}\\s+tool[ -]calls?\\s*(?:and|,)\\s*)?(\\d{1,10})\\s*(seconds?|minutes?|hours?)\\b")
    private val persistentDuration = Regex("(?i)\\b(?:work|run|execute|continue|keep working)(?:\\s+[a-z]+){0,3}\\s+for\\s+(\\d{1,10})\\s*(seconds?|minutes?|hours?)\\b")
}
