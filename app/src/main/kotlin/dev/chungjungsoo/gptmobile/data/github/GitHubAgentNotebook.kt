package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Local copy for offline history. Never render server prose as a goal or a verification result. */
internal enum class GitHubAgentRole(val title: String, val goal: String, vararg steps: String) {
    LEAD("Lead", "Cover every requirement", "Map owners", "Order dependencies", "Record a plan"),
    SCOUT("Source Scout", "Find the relevant source", "Locate entry points", "Trace callers and tests", "Cite paths and gaps"),
    BUILDER("Builder", "Prepare a scoped change", "Read affected code", "Edit the candidate", "Hand off the diff"),
    REVIEWER("Reviewer", "Identify concrete regressions", "Compare the diff", "Trace failure paths", "Report issues by path"),
    DOCTOR("Doctor", "Resolve the observed failure", "Find the first failure", "Rule out failed hypotheses", "Propose a repair and retest"),
    DESIGNER("Designer", "Keep the interface consistent", "Compare both states", "Check themes, type, contrast and motion", "Flag gaps in visual evidence"),
    TEST("Test Engineer", "Protect changed behavior", "Locate a reproducer", "Identify regression checks", "Report coverage gaps"),
    PERFORMANCE("Performance Engineer", "Protect latency and memory", "Locate hot paths", "Compare work and allocations", "Specify a measurable check"),
    SECURITY("Security Reviewer", "Protect private data and access", "Trace permissions", "Check redaction and scope", "Report risks and mitigations"),
    VERIFIER("Verifier", "Account for acceptance evidence", "Match the revision", "Inspect native receipts", "Identify remaining gaps");

    val tasks = steps.toList()
    fun assignment() = goal + ". " + tasks.joinToString(". ") + "."
}

internal data class GitHubAgentNotebook(
    val role: GitHubAgentRole,
    val index: Int,
    val observations: Int,
    val failures: Int,
    val handoffs: List<String>,
    val focus: List<String> = emptyList()
) {
    val next get() = role.tasks.getOrNull(index)
    val memory get() = when {
        observations == 0 -> "No observations retained for this revision"
        failures > 0 -> "$observations observations · $failures unsuccessful. Recheck the cause before retrying."
        observations == 1 -> "1 observation on this revision"
        else -> "$observations observations on this revision"
    }

    companion object {
        private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun JsonObject.number(key: String, limit: Int) =
            (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in 0..limit }

        fun parse(row: JsonObject, handoffs: List<String>): GitHubAgentNotebook? {
            val role = GitHubAgentRole.entries.singleOrNull { it.name.lowercase() == row.text("role") } ?: return null
            val observations = row.number("observations", 8) ?: return null
            return GitHubAgentNotebook(
                role,
                row.number("index", role.tasks.size) ?: return null,
                observations,
                row.number("failures", observations) ?: return null,
                handoffs.distinct().filter { it.length in 1..64 && it.none(Char::isISOControl) }.take(8)
            )
        }

        private val titles = mapOf(
            "lead" to GitHubAgentRole.LEAD, "builder" to GitHubAgentRole.BUILDER, "reviewer" to GitHubAgentRole.REVIEWER,
            "source explorer" to GitHubAgentRole.SCOUT, "test investigator" to GitHubAgentRole.TEST,
            "CI debugger" to GitHubAgentRole.DOCTOR, "security reviewer" to GitHubAgentRole.SECURITY,
            "regression reviewer" to GitHubAgentRole.REVIEWER, "patch reviewer" to GitHubAgentRole.REVIEWER,
            "design reviewer" to GitHubAgentRole.DESIGNER, "performance reviewer" to GitHubAgentRole.PERFORMANCE,
            "verifier" to GitHubAgentRole.VERIFIER
        )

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
                    if (from == id || sender.text("head_sha") != head || sender.text("state") !in setOf("REPORTED", "REJECTED", "FAILED")) {
                        null
                    } else {
                        titles[from]?.takeIf { role -> role.name.lowercase() == sender.text("role") }?.title
                    }
                }
                val notebook = parse(row, inbox)?.takeIf { it.role == expected } ?: return@mapNotNull null
                val title = when (id) {
                    "regression reviewer" -> "Reviewer · Regression"
                    "patch reviewer" -> "Reviewer · Patch"
                    else -> expected.title
                }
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

    fun focus(excerpts: JsonArray): String {
        val paths = excerpts.mapNotNull { ((it as? JsonObject)?.get("path") as? JsonPrimitive)?.content }.joinToString(" ")
        val roles = buildList {
            add(GitHubAgentRole.REVIEWER)
            if (Regex("(?i)(/ui/|/res/|theme|screen|layout|\\.(css|tsx|swift))").containsMatchIn(paths)) add(GitHubAgentRole.DESIGNER)
            if (Regex("(?i)(render|queue|cache|scroll|stream|database|scheduler)").containsMatchIn(paths)) add(GitHubAgentRole.PERFORMANCE)
            if (Regex("(?i)(auth|permission|token|credential|privacy|secret)").containsMatchIn(paths)) add(GitHubAgentRole.SECURITY)
        }
        return roles.joinToString(" ") { it.assignment() }
    }
}
