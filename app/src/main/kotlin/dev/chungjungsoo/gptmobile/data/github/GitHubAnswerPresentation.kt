package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.GitHubAssistantPresentation
import dev.chungjungsoo.gptmobile.data.diagnostics.redactChatDebugData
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
        if (remaining == Int.MAX_VALUE && limit == Int.MAX_VALUE) {
            append("\n\nNo fixed tool call limit. Time and verification limits still apply.")
        } else if (remaining != null) {
            append("\n\nTool calls remaining: ").append(remaining)
            if (limit != null && limit != Int.MAX_VALUE) append(" of ").append(limit)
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
                GitHubDesignRequest.matchesIntent(request) -> "Design concept"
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

    private const val DRAFT_LIMIT = 32_768
    private val internalMarkup = Regex("""(?i)</?(?:think(?:ing)?|reasoning|analysis|progress_update|tool_?(?:call|result)s?|function_call|system|assistant)\b|<\|(?:im_start|im_end|channel|start|end)\|>""")
    private const val WORK = """(?:issues?|pull requests?|PRs?|CI|pipelines?|tests?|checks?|builds?|work|changes?|fixes?|tasks?|everything)"""
    private const val FINISHED = """(?:done|complete|completed|passed|succeeded|fixed|resolved|closed|merged|pushed|published|green)"""

    /** Stays inside one clause, so that a caution cannot cover a claim that follows it. */
    private const val CLAUSE = """(?:(?!\b(?:and|but|however|so|when|while|since|after|because|as|where|which|with)\b)[^.!?,;:\n])"""

    /** A report that work is finished. A state before a noun, as in "a complete policy", describes that noun. */
    private val outcomeClaim = Regex(
        """(?i)\b(?:(?:i|we)(?:['’]ve| have)?\s+(?:successfully\s+)?(?:merged|pushed|committed|published|closed|fixed|resolved|implemented|deployed|tested|ran|wrote|updated)""" +
            """|$WORK\b[^.!?\n]{0,40}\b(?<!\b(?:a|an|the|its|their|any|each|every)\s)(?:completed|passed|succeeded|fixed|resolved|closed|merged|pushed|published)""" +
            """|$WORK\b[^.!?\n]{0,40}\b(?:is|are|was|were|be|been|now|all|both|fully|looks?|remains?|stays?)\s+(?:(?:now|all|both|already|also|[a-z]+ly)\s+){0,2}(?:done|complete|green)""" +
            """|$WORK\s*[:=—–-]?\s*(?:done|complete|green)(?=\s*(?:[^\w\s?]|$)|\s+(?:and|with|for|on|in|now)\b))(?!\w)"""
    )
    private val standaloneOutcome = Regex(
        """(?i)^[\s*#>•\-✓✅]*(?:\d+[.)]\s+)?(?:(?:done|completed|finished|all done|all fixed|all clear|ready to merge)\b|complete(?=\s*(?:[^\w\s]|$)|\s+(?:and|with|now)\b)|(?:successfully\s+)?(?:merged|closed|resolved|committed|pushed|published|deployed|implemented|fixed)\b(?:[.!,:]|\s+(?:PR|pull request|issue|#\d+|all|the|to|in)\b|$)|\d+\s+(?:(?:is|was|has been|now)\s+){0,2}(?:closed|resolved|fixed|merged)\b)"""
    )

    /** Proposals, conditions, instructions and cautions name an outcome without reporting it. */
    private val unreportedOutcomes = listOf(
        // "could be fixed", "must have passed"
        """\b(?:can|could|may|might|should|must|would|will|needs? to|has to|have to)\s+(?:be|(?<=(?:must|to)\s)have(?:\s+been)?)\s+(?:$FINISHED|repaired)\b""",
        // "has not passed", "were never merged"
        """\b(?:not|never|cannot|\w+n['’]t)\s+(?:(?:yet|been|be|have|all|[a-z]+ly)\s+){0,3}$FINISHED\b""",
        // "no required check passed", "not every test passed"
        """\b(?:no|none of|neither|not (?:all|any|every))\s+(?:$CLAUSE{0,30}?\b)?$WORK\b$CLAUSE{0,40}?\b$FINISHED\b""",
        // "does not establish that every check passed", "it is not evidence that the PR is merged"
        """\b(?:not|never|cannot|\w+n['’]t)\s+(?:yet\s+)?(?:establish|prove|show|mean|confirm|indicate|guarantee|imply|claim|say|state|assume|report|evidence|proof|known|clear)\b$CLAUSE{0,120}""",
        // "if the PR is merged", "until all checks have passed"
        """\b(?:if|unless|whether|until(?!\s+now))\s+$CLAUSE{0,60}?\b$FINISHED\b""",
        // "after all checks are green". The past tense, "after the tests passed", still reports a result.
        """\b(?:once|when|after|before|as soon as)\s+$CLAUSE{0,60}?\b(?:is|are|has|have)\s+(?:(?:been|all|[a-z]+ly)\s+){0,2}$FINISHED\b""",
        // "Verify that every required check has passed"
        """^[\s*#>•\-\d.)]*(?:please\s+)?(?:verify|confirm|ensure|make sure|check)\s+(?:that|whether|all|every|each|the)\b$CLAUSE{0,80}?\b$FINISHED\b""",
        // "the PR list is complete" describes the list, not the PR
        """\b(?:issue|pull request|PR|CI|pipeline|test|check|build|task|work)s?[ -](?:inventory|list(?:ing)?s?|names?|polic(?:y|ies)|numbers?|titles?|descriptions?|templates?|metadata|counts?)\b"""
    ).map { Regex("(?i)$it") }

    private fun reportsFinishedWork(sentence: String): Boolean {
        val plain = sentence.replace("`", "").replace("__", "")
        if (standaloneOutcome.containsMatchIn(plain)) return true
        return outcomeClaim.containsMatchIn(unreportedOutcomes.fold(plain) { text, pattern -> text.replace(pattern, "that") })
    }
    private val openingProgress = Regex("""(?i)^<progress_update>[^<]*</progress_update>\s*""")
    private val link = Regex("""!?\[([^\]\n]{0,256})]\([^\s)]*\)|(?:https?://|www\.)\S+""", RegexOption.IGNORE_CASE)
    private val credentialAssignment = Regex(
        """(?i)\b(?:authorization|proxy-authorization|password|passwd|secret|(?:access|refresh|session|auth|id)[_-]?token|token|api[_-]?key|client[_-]?secret|cookie|set-cookie)\b["']?\s*[:=]"""
    )

    /** A short label is only kept when it identifies something: an issue, a commit or a source file. */
    private val referenceLabel = Regex("""#\d+|[0-9a-f]{7,40}|[\w./-]+\.(?:kts?|java|xml|json|ya?ml|md|py|tsx?|jsx?|toml|gradle|sh|sql|html|css)(?::\d+)?""", RegexOption.IGNORE_CASE)
    private val sentenceBreak = Regex("""(?<=[.!?])\s+""")
    private val listItem = Regex("""^(?:[-*+•]|\d{1,3}[.)])\s""")
    private val blankLines = Regex("""\n{3,}""")

    /** Never surface a draft that could contain data from a revoked or foreign read. */
    fun canShowDraft(receipts: Collection<JsonObject>): Boolean =
        receipts.any { it["success"] == JsonPrimitive(true) } &&
            receipts.all { it["trusted"] == JsonPrimitive(true) && it["verification_eligible"] != JsonPrimitive(false) }

    /** Only finished answer prose is eligible. It is never fed back into claim extraction or acceptance. */
    fun unverifiedDraft(task: String, draft: String, excluded: Set<String> = emptySet()): String {
        val bounded = draft.take(DRAFT_LIMIT).dropLastWhile { it.isHighSurrogate() }
        // A provider can join its public progress block and final answer with a single newline.
        val text = GitHubAssistantPresentation.candidate(bounded, task).trim().replaceFirst(openingProgress, "")
        if (text.isBlank() || internalMarkup.containsMatchIn(text) || text.startsWith('{') || text.startsWith("[{")) return ""
        // Force free-text redaction even if the first paragraph happens to look like embedded JSON.
        val clean = (redactChatDebugData(JsonPrimitive("Draft\n$text")) as JsonPrimitive).content.substringAfter('\n')
        val shown = mutableListOf<String>()
        val leftOut = LeftOut()
        var plain = 0
        for (part in GitHubDraftCode.parts(clean)) {
            val block = part.code
            if (block == null) {
                val prose = draftProse(part.text, excluded, leftOut)
                plain += prose.length
                if (prose.isNotBlank()) shown += prose.lineSequence().joinToString("\n") { "> $it" }
            } else if (block.lineSequence().any(credentialAssignment::containsMatchIn)) {
                shown += "> A code block was left out because it contains something that looks like a password or key."
            } else {
                plain += block.length
                shown += part.text
            }
        }
        val readable = shown.joinToString("\n\n")
        if (readable.none(Char::isLetter) || plain < 24 && readable.none { it in ".!?" }) return ""
        val limit = if (draft.length > DRAFT_LIMIT) "\n\n*Draft shortened for display.*" else ""
        return "## Unverified AI draft\n\n$readable${leftOut.note()}$limit"
    }

    /** The person must be able to see that the shown text is not the whole answer. */
    private class LeftOut {
        var claims = 0
        var secrets = 0

        fun note(): String = buildString {
            if (claims == 1) append("\n\n*1 sentence was left out. It reports finished work or tool limits that the app has not confirmed.*")
            if (claims > 1) append("\n\n*$claims sentences were left out. They report finished work or tool limits that the app has not confirmed.*")
            if (secrets == 1) append("\n\n*1 line was left out because it looks like it contains a password or key.*")
            if (secrets > 1) append("\n\n*$secrets lines were left out because they look like they contain a password or key.*")
        }
    }

    /** Links and markup in unverified prose stay inactive. Unconfirmed reports of finished work are counted and left out. */
    private fun draftProse(text: String, excluded: Set<String>, leftOut: LeftOut): String = text.lineSequence().filterNot { line ->
        credentialAssignment.containsMatchIn(line).also { if (it) leftOut.secrets++ }
    }.map { line ->
        // Keep descriptive repair text inside Markdown links without activating any target.
        val plain = line.replace(link) { match ->
            val label = match.groupValues[1].trim()
            label.takeIf { (it.length >= 12 || referenceLabel.matches(it)) && !link.containsMatchIn(it) }.orEmpty()
        }.replace("**", "").trim()
        // A nested list item keeps its level; deeper indentation would become a code block.
        val indent = line.takeWhile { it == ' ' }.length.coerceAtMost(6).takeIf { listItem.containsMatchIn(plain) } ?: 0
        " ".repeat(indent) + plain.split(sentenceBreak).filterNot { sentence ->
            sentence.lowercase().replace('’', '\'') in excluded ||
                (reportsFinishedWork(sentence) || runtimeClaim(sentence) && !repositoryRuntimeDiscussion(sentence)).also { if (it) leftOut.claims++ }
        }.joinToString(" ")
    }.joinToString("\n") { it.trimEnd() }.replace(blankLines, "\n\n").trim()
        .replace(Regex("""[\p{Cntrl}&&[^\n]]|[\u202A-\u202E\u2066-\u2069]"""), " ")
        .replace('<', '‹').replace('>', '›').replace('[', '(').replace(']', ')')
        .replace("```", "'''").replace("~~~", "---")

    /** Compose only after verification and structured-output selection, keeping receipts distinct. */
    fun render(task: String, draft: String, observations: String): String {
        val section = unverifiedDraft(task, draft)
        if (section.isEmpty() || draft.length <= DRAFT_LIMIT && draft.trim() in observations) return observations
        val heading = observations.substringBefore('\n').takeIf { it.startsWith("# ") }
        val body = if (heading == null) "## Recorded observations\n\n$observations" else observations.substringAfter('\n', "").trimStart()
        val composed = heading?.let { "$it\n\n" }.orEmpty() + section + "\n\n" + body
        return if (composed.length <= 1_000_000) composed else observations
    }

    private const val SUPPORT = "\n  Supported by "

    /** The same advice from two observations is one recommendation with two sources. */
    private fun mergeSupport(notes: List<String>): List<String> = notes.distinct().groupBy { it.substringBefore(SUPPORT) }.map { (advice, rows) ->
        val sources = rows.mapNotNull { row -> row.substringAfter(SUPPORT, "").removeSuffix(".").takeIf(String::isNotBlank) }.distinct()
        if (sources.isEmpty()) advice else advice + SUPPORT + sources.joinToString("; ") + "."
    }

    private val reviewSections = listOf(
        "Repository and revision",
        "Pull request evidence",
        "Issue evidence",
        "CI and validation observations",
        "Source and change observations",
        "Other verified observations"
    )

    /** Group only existing verified table rows; never infer a successful change or test. */
    private fun reviewFactSection(row: String): String {
        val label = row.substringAfter("| ").substringBefore(" |")
        val field = label.substringAfterLast(" · ")
        return when {
            label.startsWith("PR #") || label.startsWith("Pull request ") -> reviewSections[1]
            label.startsWith("Issue #") || label.startsWith("Issue ") -> reviewSections[2]
            label.startsWith("Job #") ||
                label.startsWith("Workflow ") ||
                label.startsWith("Observed workflow") ||
                label.startsWith("Observed failed workflow") ||
                field.startsWith("Check ") ||
                field in setOf("Required check", "Failed or blocked check", "Latest workflow") -> reviewSections[3]
            field in setOf("Path", "Changed files", "Files total", "Additions", "Deletions", "Patch", "Diff") ||
                label.substringBefore(" · ").contains('/') &&
                label.contains(" · ") -> reviewSections[4]
            label.startsWith("Branch ") ||
                field in setOf(
                    "Repository",
                    "Default branch",
                    "Observed branch",
                    "Observed commit",
                    "Latest commit",
                    "Head branch",
                    "Base branch",
                    "Head commit",
                    "Base commit",
                    "Commit date",
                    "Object SHA"
                ) -> reviewSections[0]
            else -> reviewSections[5]
        }
    }

    fun render(
        task: String,
        facts: List<String>,
        notes: List<String>,
        excerpts: List<String>,
        questions: List<String>,
        implementationObserved: () -> Boolean = { false }
    ): String = buildString {
        val requested = title(task)
        val heading = if (requested == "Implementation update" && !implementationObserved()) "Investigation findings" else requested
        append("# ").append(heading).append("\n\n")
        // Explanations appear before supporting details. Do not turn the API's object structure into the answer.
        val interpretations = notes.filter { it.startsWith("- **Interpretation:") }.distinct()
        val recommendationNotes = notes.filter { it.startsWith("- **Recommendation (inference):") }
        val recommendations = mergeSupport(recommendationNotes)
        val limits = notes - interpretations.toSet() - recommendationNotes.toSet()
        if (interpretations.isNotEmpty()) {
            append(interpretations.first().removePrefix("- ")).append('\n')
            if (interpretations.size > 1) append("\n## Findings\n\n").append(interpretations.drop(1).joinToString("\n\n")).append('\n')
        }
        val usefulFacts = if (requested == "Investigation findings" && excerpts.isNotEmpty()) facts.filterNot { it.substringBefore(" |", "").endsWith(" · Path") || it.contains(" · Path |") } else facts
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
            } else if (heading in setOf("Repository review", "Investigation findings", "Implementation update")) {
                val grouped = usefulFacts.distinct().groupBy(::reviewFactSection)
                if (grouped.keys == setOf(reviewSections.last())) {
                    mapOf("Repository details" to usefulFacts.distinct())
                } else {
                    reviewSections.mapNotNull { section -> grouped[section]?.let { section to it } }.toMap()
                }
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
