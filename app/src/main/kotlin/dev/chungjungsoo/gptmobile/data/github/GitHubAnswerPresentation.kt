package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Presentation is selected from the user's task; factual values still come only from verified receipts. */
internal object GitHubAnswerPresentation {
    private val runtimeSubject = Regex("""(?i)\b(?:tool[- ]?(?:call[s]?|budget|allowance|limit|access|availability)|(?:call|execution|current|remaining|request) (?:budget|allowance)|(?:tool|write|branch|commit|test[- ]execution|pull[- ]request) (?:tools?|capabilit(?:y|ies)|permissions?|access)|(?:available|remaining|more|no) (?:tool )?calls|(?:tools?|capabilities|permissions?) (?:are |were |remain )?(?:unavailable|missing|disabled|exhausted)|(?:environment|session|workspace) (?:that |which )?(?:with|without|lacks?|has|supports?|cannot)|(?:cannot|can't|unable to) (?:write|run tests|create (?:a )?branch|open (?:a )?pull request))\b""")
    fun runtimeClaim(text: String): Boolean = runtimeSubject.containsMatchIn(text)

    private val repositoryRuntimeOwner = Regex("""(?i)\b(?:(?:app(?:lication)?|project|repository|codebase|workflow|pipeline)['’]s\s+(?:(?:configured|maximum|default|effective|remaining)\s+)*|(?:ci|workflow|pipeline|build|test)(?:\s+(?:runner|job|process|sandbox))?(?:['’]s)?\s+)$""")
    private val repositoryRuntimeRelation = Regex("""(?i)\b(?:app(?:lication)?|project|repository|codebase|ci|workflow|pipeline)(?:['’]s\s+(?:[\p{L}_][\p{L}\p{N}_-]*\s+){1,5}|\s+)(?:(?:should|could|can|must|will)\s+)?(?:derive|report|show|display|expose|provide|preserve|define|configure|track|limit|enforce|use|require|support)s?\s+(?:(?:the|its|a|an|configured|remaining|available|maximum|effective|allowed|default)\s+)*$""")
    private val currentExecutionSubject = Regex("""(?i)\b(?:(?:i|we) (?:(?:now|still|currently) )?(?:am|are|have|lack|need|cannot|can't|can|must|used|exhausted)|(?:can|could|should|may|must|will) (?:i|we)|(?:my|our) (?:tool[- ]?calls?|budget|allowance|permissions?|capabilities|environment|session|workspace)|(?:this|current|active) (?:agent|assistant|session|workspace|environment|run|round)(?:['’]s)?)\b""")
    private val permissionHandoff = Regex("""(?i)\b(?:changes?|work|task|implementation|fix(?:es)?)\b.*\b(?:performed|done|continued|resumed|moved|switched)\b.*\b(?:environment|workspace|session)\b""")

    /** Topic scope does not verify a claim; repository interpretations still need verified sources. */
    fun repositoryRuntimeDiscussion(text: String): Boolean {
        val clauses = text.split(Regex("""(?<=[.!?;])\s+|\r?\n"""))
            .filter(::runtimeClaim)
        return clauses.isNotEmpty() &&
            clauses.all { clause ->
                val runtimeStart = requireNotNull(runtimeSubject.find(clause)).range.first
                val subject = clause.substring(0, runtimeStart)
                (repositoryRuntimeOwner.containsMatchIn(subject) || repositoryRuntimeRelation.containsMatchIn(subject)) &&
                    !currentExecutionSubject.containsMatchIn(clause) &&
                    !permissionHandoff.containsMatchIn(clause)
            }
    }

    fun resources(budget: JsonObject, authorized: List<AgentToolDefinition>, advertised: List<AgentToolDefinition>): JsonObject = buildJsonObject {
        for (field in listOf("remaining_calls", "effective_call_limit", "used_calls", "remaining_source", "verification_reserve")) {
            budget[field]?.let { put(field, it) }
        }
        // A directory or decision card alone does not make the configured allowance usable.
        GitHubCapabilityReadiness.observe(advertised, authorized, null).filterKeys { it in GitHubCapabilityReadiness.countFields }
            .forEach { (key, value) -> put(key, value) }
        fun families(definitions: List<AgentToolDefinition>) = definitions.asSequence().filter { it.modelVisible }
            .map { it.name.substringBefore("__") }.filter { it.startsWith("github_") || it in setOf("github", "repository_workspace", "repository_graph", GitHubAuthorizedCatalog.TOOL) }
            .distinct().sorted().take(64).map(::JsonPrimitive).toList()
        put("authorized_tool_families", JsonArray(families(authorized)))
        put("advertised_tool_families", JsonArray(families(advertised)))
    }

    private val capabilityRequest = Regex("""(?i)\b(?:which|what|available|authorized|list|show) (?:github |repository |available |authorized )*(?:tools|operations|permissions|capabilities)\b""")

    fun resourceNotice(task: String, resources: JsonObject): String = buildString {
        val remaining = (resources["remaining_calls"] as? JsonPrimitive)?.intOrNull
        val limit = (resources["effective_call_limit"] as? JsonPrimitive)?.intOrNull
        val request = GitHubRequestCompletion.intentText(task)
        val showCatalog = capabilityRequest.containsMatchIn(request)
        val noExecutableOperations = resources["github_authorized_tool_count"] == JsonPrimitive(0) &&
            resources["github_advertised_tool_count"] == JsonPrimitive(0)
        if (noExecutableOperations) {
            if (showCatalog || runtimeClaim(request)) {
                append("\n\nNo executable GitHub operations are available. The configured tool allowance is not usable until access is restored.")
            }
            return@buildString
        }
        // The full catalog stays in the execution ledger for the details view.
        if (!showCatalog && !runtimeClaim(request) && remaining != 0) return@buildString
        if (remaining != null) {
            append("\n\nTool calls remaining: ").append(remaining)
            if (limit != null) append(" of ").append(limit)
            append('.')
        }
        if (!showCatalog) return@buildString
        val available = (resources["advertised_tool_families"] as? JsonArray).orEmpty()
        val catalog = (resources["authorized_tool_families"] as? JsonArray).orEmpty()
        fun names(values: List<kotlinx.serialization.json.JsonElement>) = values.joinToString(", ") { (it as JsonPrimitive).content }
        if (available.isNotEmpty()) append("\n\nTools offered in this round: ").append(names(available)).append('.')
        val discoverable = catalog.filterNot { it in available }
        if (discoverable.isNotEmpty()) append("\n\nOther tools in the authorized catalog: ").append(names(discoverable)).append('.')
    }

    private val reviewRequest = Regex("""(?i)\b(?:review|audit|compare)\b""")
    private val implementationReviewRequest = Regex("""(?i)\b(?:implemented|implementation|changes|completion|recommend(?:ed|ations?)?)\b""")
    private val investigationRequest = Regex("""(?i)\b(?:how|why|explain|investigate|diagnose|analy[sz]e|error|issue)\b""")

    /** A pasted report's workflow inventory is context, not a request to list every definition state. */
    fun workflowDefinitionDetailsRequested(task: String): Boolean = Regex("""(?i)\bworkflows?\b""").containsMatchIn(GitHubRequestCompletion.intentText(task))

    fun title(task: String): String {
        val request = GitHubRequestCompletion.intentText(task)
        return when (GitHubLookupRoute.from(request)) {
            GitHubLookupRoute.ISSUES -> "Issues"
            GitHubLookupRoute.ISSUE -> "Issue details"
            GitHubLookupRoute.PULL_REQUESTS -> "Pull requests"
            GitHubLookupRoute.PULL_REQUEST -> "Pull request details"
            GitHubLookupRoute.BRANCHES -> "Branches"
            GitHubLookupRoute.COMMITS -> "Commit history"
            GitHubLookupRoute.WORKFLOWS -> "Workflows"
            GitHubLookupRoute.RUNS -> "Workflow runs"
            GitHubLookupRoute.RELEASES -> "Releases"
            GitHubLookupRoute.TAGS -> "Tags"
            null -> when {
                GitHubStatusRequest.matches(request) -> "Repository status"
                GitHubTaskCoverage.matches(request) -> "GitHub verification report"
                !GitHubRequestCompletion.informational(request) && GitHubRequestCompletion.requiresRepositoryEvidence(request) -> "Implementation update"
                reviewRequest.containsMatchIn(request) || GitHubRequestCompletion.informational(task) && implementationReviewRequest.containsMatchIn(request) -> "Repository review"
                investigationRequest.containsMatchIn(request) -> "Investigation findings"
                else -> "Repository update"
            }
        }
    }

    /** The complete criterion ledger remains durable and expandable in Activity → Details. */
    fun remainingWork(completion: JsonObject): String {
        val remaining = (completion["remaining_requirements"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .filter { it["required"] != JsonPrimitive(false) }
        if (remaining.isEmpty()) return ""
        val requirements = (completion["requirements"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .filter { it["required"] != JsonPrimitive(false) }
        fun text(row: JsonObject, key: String) = (row[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        fun short(value: String, limit: Int) = value.replace(Regex("[\\p{Cntrl}`<>\\[\\]|]"), " ").replace(Regex("\\s+"), " ").trim().let {
            if (it.length > limit) it.take(limit - 1).trimEnd() + "…" else it
        }
        val verified = requirements.count { text(it, "status") == "PASSED" || text(it, "acceptance_state") == "PASS" || text(it, "state") == "PASS" }
        val selected = remaining.sortedBy { if (text(it, "acceptance_state") in setOf("BLOCKED", "FAIL")) 0 else 1 }.take(3)
        val answerCoverage = text(completion, "task_kind") in setOf("READ_ONLY", "STATUS_SNAPSHOT", "STATUS_HEALTH")
        return buildString {
            append(if (answerCoverage) "\n\n## Answer coverage\n\n" else "\n\n## Remaining work\n\n")
            if (requirements.isNotEmpty()) append("$verified of ${requirements.size} ${if (answerCoverage) "requested answer items" else "criteria"} verified. ")
            append(if (answerCoverage) "${remaining.size} still need supporting evidence.\n\n" else "${remaining.size} remain unfinished.\n\n")
            val phases = remaining.groupingBy(GitHubAcceptanceLedger::progress).eachCount()
            val breakdown = phases.entries.joinToString(" · ") { (phase, count) -> "$count ${phase.label.lowercase()}" }
            if (requirements.isNotEmpty()) {
                val attempted = requirements.count { GitHubAcceptanceLedger.attempted(it) }
                append("Attempted $attempted of ${requirements.size}. ")
            }
            append(breakdown).append("\n\n")
            for (row in selected) {
                val criterion = text(row, "requirement").ifBlank { text(row, "criterion") }
                val reason = text(row, "acceptance").ifBlank { text(row, "reason") }
                append("- **").append(GitHubAcceptanceLedger.progress(row).label).append("** · ").append(short(criterion.ifBlank { "Unverified criterion" }, 148))
                if (reason.isNotBlank()) append(" — ").append(short(reason, 180))
                append('\n')
            }
            if (remaining.size > selected.size) append("\n${remaining.size - selected.size} additional ${if (answerCoverage) "answer items" else "criteria"} remain in the saved ledger.\n")
            append("\nOpen Activity → Details for the full acceptance ledger and recovery controls.")
        }
    }

    fun render(task: String, facts: List<String>, notes: List<String>, excerpts: List<String>, questions: List<String>): String = buildString {
        val heading = title(task)
        append("# ").append(heading).append("\n\n")
        // Explanations appear before supporting details. Do not turn the API's object structure into the answer.
        val interpretations = notes.filter { it.startsWith("- **Interpretation:") }.distinct()
        val recommendations = notes.filter { it.startsWith("- **Recommendation (inference):") }.distinct()
        val limits = notes - interpretations.toSet() - recommendations.toSet()
        if (interpretations.isNotEmpty()) {
            append(interpretations.first().removePrefix("- ")).append('\n')
            if (interpretations.size > 1) append("\n## Findings\n\n").append(interpretations.drop(1).joinToString("\n\n")).append('\n')
        }
        val usefulFacts = if (heading == "Investigation findings" && excerpts.isNotEmpty()) facts.filterNot { it.substringBefore(" |", "").endsWith(" · Path") || it.contains(" · Path |") } else facts
        if (interpretations.isEmpty() && usefulFacts.isEmpty() && excerpts.isEmpty() && recommendations.isEmpty() && limits.isEmpty()) {
            append("The available evidence does not yet establish the requested result.\n")
        }
        if (usefulFacts.isNotEmpty()) {
            val sections = if (heading == "Repository status") {
                usefulFacts.distinct().groupBy { row ->
                    val label = row.substringAfter("| ").substringBefore(" |")
                    when {
                        label.startsWith("PR ") -> "Open pull requests"
                        label.startsWith("Observed failed workflow ·") -> "Observed workflow failures"
                        label.startsWith("Observed workflow ·") -> "Observed workflows"
                        label.startsWith("Workflow ") || label == "Latest workflow" -> "Latest workflow"
                        label in setOf("Check state", "Checks", "Statuses", "State") -> "Checks for this commit"
                        else -> "Repository details"
                    }
                }.toSortedMap(compareBy { listOf("Repository details", "Checks for this commit", "Open pull requests", "Latest workflow", "Observed workflows", "Observed workflow failures").indexOf(it) })
            } else {
                mapOf("Repository details" to usefulFacts.distinct())
            }
            sections.forEach { (heading, rows) ->
                append("\n## $heading\n\n| Detail | Result | As of (UTC) |\n| --- | --- | --- |\n")
                append(rows.joinToString("\n")).append('\n')
            }
        }
        if (excerpts.isNotEmpty()) append("\n## Source evidence\n\n").append(excerpts.distinct().joinToString("\n\n")).append('\n')
        if (recommendations.isNotEmpty()) append("\n## Recommendations\n\n").append(recommendations.joinToString("\n")).append('\n')
        if (limits.isNotEmpty()) {
            val distinct = limits.distinct()
            append("\n## Open items\n\n").append(distinct.take(3).joinToString("\n")).append('\n')
            if (distinct.size > 3) append("\n${distinct.size - 3} additional unverified observations are retained with the acceptance details.\n")
        }
        if (questions.isNotEmpty()) append("\n## Next steps\n\n").append(questions.distinct().joinToString("\n") { "- $it" })
    }
}
