package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** A saved team request must retain its negotiated version until first dispatch. */
internal object GitHubTeamProtocol {
    fun negotiate(requested: Boolean, enabled: Boolean, advertised: Int): Int? =
        1.takeIf { requested && enabled && advertised == 1 }

    fun permits(saved: Int?, enabled: Boolean, advertised: Int): Boolean =
        saved == null || saved == negotiate(true, enabled, advertised)
}

/** Local copy for offline history. Never render server prose as a goal or a verification result. */
internal enum class GitHubAgentRole(val title: String, val goal: String, vararg steps: String) {
    LEAD("Lead", "Cover the accepted requirements", "Map requirements to owners", "Order work by dependencies", "Record an actionable plan"),
    SCOUT("Source Scout", "Find the smallest relevant source set", "Locate entry points", "Trace production and test callers", "Return pinned paths and gaps"),
    BUILDER("Builder", "Prepare a scoped change", "Read the affected source", "Apply the smallest coherent edit", "Hand off a candidate for review"),
    REVIEWER("Reviewer", "Detect concrete regressions", "Compare the proposed diff", "Trace callers and failure paths", "Report issues by path and risk"),
    DOCTOR("Doctor", "Resolve a reproducible failure", "Identify the first failing step", "Rule out failed hypotheses", "Recommend a distinct repair and retest"),
    DESIGNER("Designer", "Keep the UI consistent across themes", "Compare before and after", "Check tokens, typography, contrast, spacing and motion", "Report visual risks and missing device evidence"),
    TEST("Test Engineer", "Protect changed behavior", "Locate a reproducer", "Find focused and regression checks", "Report coverage and untested cases"),
    PERFORMANCE("Performance Engineer", "Protect latency and resource use", "Locate hot paths", "Compare work, allocations and blocking calls", "Specify a measurable before and after check"),
    SECURITY("Security Reviewer", "Preserve access boundaries", "Trace data and permissions", "Check redaction and least privilege", "Report specific risks and mitigations"),
    VERIFIER("Verifier", "Account for every requirement", "Match the exact revision", "Check native receipts", "Identify remaining acceptance gaps");

    val tasks = steps.toList()
    fun assignment() = goal + ". " + tasks.joinToString(". ") + "."
}

internal enum class GitHubReviewFocus(val code: String, val goal: String, vararg steps: String) {
    REGRESSION("regression", "Protect existing behavior", "Identify affected callers", "Trace failures and recovery", "Specify a regression test and expected result"),
    PATCH("patch", "Match the patch to the request", "Map edits to requirements", "Check missing and unrelated changes", "Report uncovered requirements and exact paths");

    val agentId = "$code reviewer"
    val tasks = steps.toList()
}

internal data class GitHubAgentNotebook(
    val role: GitHubAgentRole,
    val index: Int,
    val observations: Int,
    val failures: Int,
    val handoffs: List<String>,
    val focus: List<String> = emptyList(),
    val recent: List<String> = emptyList(),
    val reviewFocus: GitHubReviewFocus? = null
) {
    val goal get() = reviewFocus?.goal ?: role.goal
    val tasks get() = reviewFocus?.tasks ?: role.tasks
    val next get() = tasks.getOrNull(index)
    val stepLabel get() = next?.let { "Step ${index + 1} of ${tasks.size}" }
    val memory get() = when {
        observations == 0 -> "No observations retained for this revision"
        failures > 0 && recent.lastOrNull() == "Reported" -> "$observations observations · Recovered after $failures unsuccessful"
        failures > 0 -> "$failures of $observations unsuccessful. Recheck the cause before retrying."
        observations == 1 -> "1 observation on this revision"
        else -> "$observations observations on this revision"
    }

    companion object {
        private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun JsonObject.number(key: String, limit: Int) =
            (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in 0..limit }

        private val outcomes = mapOf(
            "REPORTED" to "Reported",
            "OBSERVED" to "Observed",
            "WORKING" to "In progress",
            "WAITING" to "Waiting",
            "FAILED" to "Failed",
            "BLOCKED" to "Blocked",
            "REJECTED" to "Changes requested",
            "ACTION_REJECTED" to "Action rejected",
            "FORMAT_REJECTED" to "Invalid response",
            "LIMIT_REACHED" to "Limit reached"
        )

        fun parse(row: JsonObject, handoffs: List<String>): GitHubAgentNotebook? {
            val role = GitHubAgentRole.entries.singleOrNull { it.name.lowercase() == row.text("role") } ?: return null
            val reviewFocus = if ("review_focus" in row) {
                GitHubReviewFocus.entries.singleOrNull {
                    role == GitHubAgentRole.REVIEWER && it.agentId == row.text("id") && it.code == row.text("review_focus")
                } ?: return null
            } else {
                null
            }
            val observations = row.number("observations", 8) ?: return null
            val recent = (row["recent_states"] as? JsonArray)?.takeIf { it.size <= minOf(observations, 3) }
                ?.map { state ->
                    val key = (state as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
                    outcomes[key] ?: return null
                }.orEmpty()
            return GitHubAgentNotebook(
                role,
                row.number("index", role.tasks.size) ?: return null,
                observations,
                row.number("failures", observations) ?: return null,
                handoffs.distinct().filter { it.length in 1..64 && it.none(Char::isISOControl) }.take(8),
                recent = recent,
                reviewFocus = reviewFocus
            )
        }

        fun worker(row: JsonObject, specialty: String?, handoffs: List<String>): GitHubAgentNotebook? {
            val expected = when (specialty) {
                "planner" -> GitHubAgentRole.LEAD
                "investigator", "retrieval" -> GitHubAgentRole.SCOUT
                "editor", "implementation worker" -> GitHubAgentRole.BUILDER
                "reviewer" -> GitHubAgentRole.REVIEWER
                "test worker" -> GitHubAgentRole.TEST
                else -> return null
            }
            return parse(row, handoffs)?.takeIf { it.role == expected && it.reviewFocus == null }
        }

        private val titles = mapOf(
            "lead" to GitHubAgentRole.LEAD, "builder" to GitHubAgentRole.BUILDER, "reviewer" to GitHubAgentRole.REVIEWER,
            "source explorer" to GitHubAgentRole.SCOUT, "test investigator" to GitHubAgentRole.TEST,
            "CI debugger" to GitHubAgentRole.DOCTOR, "security reviewer" to GitHubAgentRole.SECURITY,
            "regression reviewer" to GitHubAgentRole.REVIEWER, "patch reviewer" to GitHubAgentRole.REVIEWER,
            "design reviewer" to GitHubAgentRole.DESIGNER, "performance reviewer" to GitHubAgentRole.PERFORMANCE,
            "verifier" to GitHubAgentRole.VERIFIER
        )

        private fun title(id: String, role: GitHubAgentRole) = when (id) {
            "regression reviewer" -> "Reviewer · Regression"
            "patch reviewer" -> "Reviewer · Patch"
            else -> role.title
        }

        fun records(rows: List<JsonObject>, head: String, current: Boolean, live: Boolean = false, accepted: Set<String> = emptySet()): List<AgentRecord> {
            if (rows.size > titles.size || !head.matches(Regex("[a-f0-9]{40}"))) return emptyList()
            val unique = rows.groupBy { it.text("id") }.mapValues { it.value.singleOrNull() }
            return unique.mapNotNull { (id, row) ->
                val expected = titles[id] ?: return@mapNotNull null
                if (row == null || id == null) return@mapNotNull null
                val state = row.text("state")
                val status = when {
                    !current || row.text("head_sha") != head || state in setOf("STALE", "PRIOR") -> "Earlier revision or task"
                    state == "DISPATCHED" -> if (live) "Active" else "Last observed"
                    state == "REPORTED" -> "Work reported complete"
                    state == "WAITING" -> "Awaiting evidence"
                    state == "WORKING" -> "Work in progress"
                    state in setOf("FAILED", "BLOCKED", "REJECTED", "FORMAT_REJECTED", "ACTION_REJECTED", "LIMIT_REACHED") -> "Needs recovery"
                    else -> return@mapNotNull null
                }
                val inbox = (row["handoffs"] as? JsonArray).orEmpty().mapNotNull inbox@{
                    val from = (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content
                    val sender = unique[from] ?: return@inbox null
                    val senderBook = parse(sender, emptyList()) ?: return@inbox null
                    if (senderBook.role != titles[from]) return@inbox null
                    if (from == id || sender.text("head_sha") != head || sender.text("state") !in setOf("REPORTED", "REJECTED", "FAILED")) {
                        null
                    } else {
                        title(from ?: return@inbox null, senderBook.role)
                    }
                }
                val notebook = parse(row, inbox)?.takeIf { it.role == expected } ?: return@mapNotNull null
                val title = title(id, expected)
                val focus = (row["focus_ids"] as? JsonArray).orEmpty().take(8).mapNotNull {
                    (it as? JsonPrimitive)?.takeIf { item -> item.isString && item.content in accepted }?.content
                }.distinct()
                AgentRecord(id, title, status, notebook.copy(focus = focus).takeUnless { status == "Earlier revision or task" })
            }
        }
    }
}

internal data class AgentRecord(val id: String, val title: String, val status: String, val notebook: GitHubAgentNotebook?)

/** A slot is permanently spent on reservation, including an interrupted provider request. */
internal object GitHubReviewStages {
    const val LIMIT = 3

    suspend fun available(key: String, stage: String, incremental: Boolean, read: suspend (String) -> JsonObject?): String? {
        for (index in 1..if (incremental) LIMIT else 1) {
            val slot = if (index == 1) key else "$key:revision:$index"
            val saved = read(slot) ?: return slot
            val prior = (saved["stage"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            if (prior == stage) return null
        }
        return null
    }

    private val design = Regex("""(?i)(^|/)(ui|presentation|res|views?|components?|styles?|themes?)/|theme|screen|layout|(dialog|view|composable)\.kt$|\.(css|tsx|jsx|vue|swift|xml)$""")
    private val performance = Regex("(?i)(render|queue|cache|scroll|stream|database|scheduler|paging|latency|memory|allocation|jank|startup|recompos)")
    private val security = Regex("(?i)(auth|permission|token|credential|privacy|secret)")

    fun focus(excerpts: JsonArray): String {
        val paths = excerpts.mapNotNull { ((it as? JsonObject)?.get("path") as? JsonPrimitive)?.takeIf { value -> value.isString }?.content }
        return buildList {
            add(GitHubAgentRole.REVIEWER.assignment())
            if (paths.any(design::containsMatchIn)) {
                add(GitHubAgentRole.DESIGNER.assignment())
                add("Compare nearby components, light/dark/AMOLED tokens, large text, RTL, touch targets and reduced motion. Separate source findings from device observations.")
            }
            if (paths.any(performance::containsMatchIn)) add(GitHubAgentRole.PERFORMANCE.assignment())
            if (paths.any(security::containsMatchIn)) add(GitHubAgentRole.SECURITY.assignment())
        }.joinToString(" ")
    }
}
