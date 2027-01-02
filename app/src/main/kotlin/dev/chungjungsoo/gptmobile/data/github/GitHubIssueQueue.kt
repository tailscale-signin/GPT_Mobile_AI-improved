package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Rebuildable scheduling hints. Neither a read nor an attempt satisfies an acceptance criterion. */
internal class GitHubIssueQueue(
    cohort: JsonObject,
    previous: List<JsonObject>,
    receipts: Collection<JsonObject>
) {
    private val ids = (cohort["groups"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { it.number() }.toCollection(linkedSetOf())
    private val phases = previous.mapNotNull { row ->
        val id = row.number() ?: return@mapNotNull null
        val steps = (row["issue_phases"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        if (steps.isEmpty()) return@mapNotNull null
        val next = steps.firstOrNull { it["state"] != JsonPrimitive("PASS") }
        id to if (next == null) "DONE" else (next["stage"] as? JsonPrimitive)?.content.orEmpty()
    }.toMap()
    private val attempted = mutableSetOf<Int>()
    private val read = mutableSetOf<Int>()
    private val reports = mutableMapOf<Int, JsonObject>()

    init {
        for (receipt in receipts) {
            if (receipt["trusted"] != JsonPrimitive(true) ||
                receipt["binding"] != cohort["binding"] ||
                cohort["binding"] !is JsonPrimitive ||
                receipt["repository"] != cohort["repository"] ||
                cohort["repository"] !is JsonPrimitive ||
                receipt["repository_role"] == JsonPrimitive("READ_SOURCE")
            ) {
                continue
            }
            val tool = (receipt["tool"] as? JsonPrimitive)?.content?.substringBefore("__") ?: continue
            val args = receipt["arguments"] as? JsonObject ?: continue
            if (tool == "github_issue" &&
                args["action"] == JsonPrimitive("context") ||
                tool == "github" &&
                args["action"] == JsonPrimitive("issue_context")
            ) {
                val id = args.number()?.takeIf { it in ids } ?: continue
                attempted += id
                if (receipt["success"] != JsonPrimitive(true) || receipt["verification_eligible"] == JsonPrimitive(false)) continue
                val result = receipt["result"] as? JsonObject ?: continue
                val data = result["data"] as? JsonObject ?: result
                val report = data["issue"] as? JsonObject ?: continue
                val body = report["body"] as? JsonPrimitive ?: continue
                if (report["number"] != JsonPrimitive(id) || "pull_request" in report || !body.isString && body != JsonNull) continue
                if (listOf(result, data, report).any { it["observationTruncated"] == JsonPrimitive(true) || it["truncated"] == JsonPrimitive(true) || it["body_truncated"] == JsonPrimitive(true) }) continue
                read += id
                reports[id] = report
            }
        }
    }

    private fun JsonObject.number() = (get("issue_number") as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it > 0 }

    /**
     * Bound prefetch after cleanup, proof and same-round calls have been deducted.
     * Preserve room to inspect source, prepare, publish and check a change. Even a
     * short run can read its first report when it can still inspect source.
     */
    fun intakeCapacity(available: Int, width: Int): Int {
        val slots = available.coerceAtLeast(0)
        val held = if (attempted.isEmpty()) minOf(4, (slots - 1).coerceAtLeast(1)) else 4
        return (slots - held).coerceAtLeast(0).coerceAtMost(width.coerceIn(0, 8))
    }

    /** A failed read uses normal typed recovery, never an immediate unbounded retry. */
    fun pending(capacity: Int, alreadyRequested: Set<Int> = emptySet()): List<Int> =
        ids.filter { it !in attempted && it !in alreadyRequested && phases[it] != "DONE" }.take(capacity.coerceIn(0, 8))

    private fun step(id: Int) = when {
        phases[id] == "DONE" -> "DONE"
        id !in attempted -> "READ"
        id !in read -> "RECOVER_READ"
        else -> phases[id] ?: "DIAGNOSIS"
    }

    fun reportedCodes(id: Int): List<String> = reports[id]?.let(GitHubIssueIntelligence::investigationCodes).orEmpty()

    fun diagnosisCandidates(): List<Int> = ids.filter { step(it) == "DIAGNOSIS" }

    private fun next(): Int? = ids.firstOrNull { step(it) !in setOf("DONE", "RECOVER_READ") } ?: ids.firstOrNull { step(it) != "DONE" }

    fun progress(source: JsonObject?): JsonObject = buildJsonObject {
        put("issues", ids.size)
        put("complete_report_receipts", read.size)
        put("next_by_issue", buildJsonObject { ids.forEach { put(it.toString(), step(it)) } })
        next()?.let { put("focus_issue", it) }
        source?.let {
            put("target", JsonObject(it.filterKeys { key -> key in setOf("repository", "branch", "head_sha", "pull_number") }))
            put("target_settled", "The request names the latest PR branch and the app resolved it to this target. ${GitHubReviewComparison.latestSelectionReason()} Do not ask which branch or PR to use.")
        }
    }

    /** Keep the read-only outcome authoritative and place any draft diagnosis in its own quoted section. */
    fun stopped(draft: String): String {
        val supported = draft.take(800).replace("**", "").split(Regex("(?<=[.!?])\\s+"))
            .map(String::trim).filter { it.lowercase().replace('’', '\'') in negative }.distinct().take(2)
        val note = supported.joinToString(" ").ifBlank { "I didn’t publish a fix or close any issues." }
        val next = next()?.let { id ->
            if (id in read) "Inspect the pinned source for #$id next." else "Read the full report for #$id next."
        }.orEmpty()
        val status = "$note\n\n**Incomplete** · ${read.size}/${ids.size} issue reports on file. $next".trimEnd()
        val findings = GitHubAnswerPresentation.unverifiedDraft("", draft, negative)
        return if (findings.isBlank()) status else "$status\n\n$findings"
    }

    companion object {
        /**
         * A provider can echo the saved workspace ref after latest-PR resolution.
         * Only a status proposal in a placement-only issue task can inherit the
         * resolved branch. The caller retains the wire invocation and dispatch
         * still revalidates the live task, permissions, schema and repository.
         */
        fun statusForTarget(name: String, arguments: JsonObject, contract: JsonObject): JsonObject? {
            if (name.substringBefore("__") !in setOf("github_context", "github_context_inspect") ||
                arguments["action"] != JsonPrimitive("status") ||
                arguments.keys.any { it !in setOf("action", "owner", "repo", "ref", "verify_live", "refresh", "response_detail") }
            ) {
                return null
            }
            fun text(value: JsonObject, key: String) = (value[key] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content
            val target = contract["task_source_binding"] as? JsonObject ?: return null
            val branch = text(target, "branch") ?: return null
            val repository = text(contract, "repository") ?: return null
            val workspace = text(contract, "accepted_branch") ?: return null
            if (target["schema"] != JsonPrimitive("github.task-source-binding.v1") ||
                target["selector"] != JsonPrimitive("LATEST_OPEN_PR") ||
                target["repository"] != JsonPrimitive(repository) ||
                target["additional_read_sources"] != null ||
                (text(target, "tool_connection") ?: "") != name.substringAfter("__", "") ||
                text(target, "head_sha")?.matches(Regex("[0-9a-fA-F]{40}")) != true ||
                text(target, "head_observation_receipt_id") == null ||
                text(arguments, "ref") != workspace ||
                branch == workspace
            ) {
                return null
            }
            if ("owner" in arguments || "repo" in arguments) {
                val owner = text(arguments, "owner") ?: return null
                val repo = text(arguments, "repo") ?: return null
                if (!repository.equals("$owner/$repo", ignoreCase = true)) return null
            }
            return JsonObject(arguments + ("ref" to JsonPrimitive(branch)))
        }

        /** All producers and the adaptive runner share the accepted effort and the same native batch limit. */
        fun evaluateWidth(effort: IntelligenceEffort?, inputLimit: Int = Int.MAX_VALUE): Int =
            minOf((effort ?: IntelligenceEffort.BALANCED).budget.parallelism, 8, (inputLimit / 2048).coerceAtLeast(1))

        private val negative = setOf(
            "i couldn't complete the requested fixes or close any issues.",
            "no changes were successfully written, no tests were run, and no issues were closed.",
            "no changes were written, no issues were closed.",
            "no changes were written and no issues were closed.",
            "i didn't publish a fix or close any issues."
        )
    }
}
