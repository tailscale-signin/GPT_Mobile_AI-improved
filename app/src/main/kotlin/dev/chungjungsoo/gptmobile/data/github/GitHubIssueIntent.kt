package dev.chungjungsoo.gptmobile.data.github

/** Accepted issue work only; issue report text never grants execution authority. */
internal object GitHubIssueIntent {
    private val bulk = Regex("(?i)(?:the\\s+)?(?:all|every|each|open|remaining|repository)\\s+(?:[a-z-]+\\s+){0,2}issues?\\b")
    private val command = Regex("(?im)(?:^|[.!?;\\n,]|\\band(?:\\s+then)?|\\bthen|\\balso)\\s*(?:please\\s+)?(?:(?:can|could|would|will) you (?:please )?|i (?:want|need|would like) you to )?((?:fix|repair|resolve|close)(?:\\s+(?:(?:and|then)\\s+)*(?:fix|repair|resolve|close))*)\\s+")
    private val pronoun = Regex("(?i)^(?:them(?:\\s+all)?|all(?:\\s+of\\s+them)?)\\b")
    private val quoted = Regex("(?s)```.*?(?:```|\\z)|~~~.*?(?:~~~|\\z)|`[^`\\r\\n]*`|\"[^\"\\r\\n]*\"|“[^”]*”|‘[^’]*’|(?<![\\p{L}\\p{N}])'[^'\\r\\n]*'|(?m)^\\s*>[^\\r\\n]*")
    private val repairVerb = Regex("(?i)\\b(?:fix|repair|resolve)\\b")
    private val conditionalRepair = Regex("(?i)^\\s*,?\\s*(?:only\\s+)?(?:once|after|when)\\s+(?:(?:(?:they|these(?:\\s+issues?)?|those(?:\\s+issues?)?|the\\s+issues?)\\s+(?:are|is|have\\s+been|has\\s+been)\\s+)?(?:fixed|repaired|resolved)|(?:(?:you|we)\\s+)?(?:fix(?:ing)?|repair(?:ing)?|resolv(?:e|ing))\\s+(?:them(?:\\s+all)?|all\\s+of\\s+them|(?:the\\s+)?(?:issues?|(?:all|every|each|open|remaining)\\s+(?:open\\s+)?issues?)))\\b(?=\\s*(?:$|[.!?,;]|and\\b|then\\b))")
    private const val REPOSITORY_QUALIFIER = "\\s+(?:in|on|for)\\s+(?:(?:repository\\s+)?([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)|(?:the|this|our|my|current|selected)\\s+(?:github\\s+)?repo(?:sitory)?\\b)"
    private val repositoryQualifier = Regex("(?i)^$REPOSITORY_QUALIFIER")
    private val issueClause = Regex("(?i)^\\s*(?:please\\s+)?(?:(?:can|could|would|will) you (?:please )?|i (?:want|need|would like) you to )?((?:review|inspect|examine|list|fix|repair|resolve|close)(?:\\s+(?:(?:and|then)\\s+)*(?:review|inspect|examine|list|fix|repair|resolve|close))*)\\s+((?:the\\s+)?(?:(?:all|every|each)(?:\\s+(?:open|remaining))?|open|remaining|repository)\\s+issues?\\b|them(?:\\s+all)?\\b|all(?:\\s+of\\s+them)?\\b)(?:$REPOSITORY_QUALIFIER)?")
    private val issueSeparator = Regex("(?i)^(?:\\s*[,;.]?\\s*(?:and(?:\\s+then)?|then|also)\\s+|\\s*[,;.\\n]\\s*)")
    private const val ISSUE_TARGET = "(?:them(?:\\s+all)?|(?:the\\s+)?(?:(?:all|every|each|these|those|remaining|open)\\s+)*issues?)"
    private val prohibition = Regex("(?im)(?:^|[.!?;,\\n]|\\b(?:and|but|also|then)\\b)\\s*(?:please\\s+)?(?:do\\s+not|don['’]t|never)\\s+((?:fix|repair|resolve|close)(?:\\s*(?:,|and|or)\\s*(?:fix|repair|resolve|close))*)(?:\\s+$ISSUE_TARGET)?\\s*(?=$|[.!?;,\\n])")
    private val keepOpen = Regex("(?im)(?:^|[.!?;,\\n]|\\b(?:and|but|also|then)\\b)\\s*(?:please\\s+)?(?:keep|leave)\\s+$ISSUE_TARGET\\s+open\\s*(?=$|[.!?;,\\n])")
    private val withoutClosing = Regex("(?i)\\bwithout\\s+closing(?:\\s+$ISSUE_TARGET)?\\s*(?=$|[.!?;,\\n])")

    enum class WorkKind { REPAIR_AND_CLOSE, CLOSURE_ONLY, REPAIR_ONLY }
    enum class ClosurePolicy { KEEP_OPEN, CLOSE_ONLY, VERIFIED_REPAIR, ACTION_TAKEN }

    // Only an explicit, complete user directive may change the default ordering.
    // A quoted example, issue body or extracted model assessment supplies no policy.
    private val actionTaken = Regex(
        """(?i)^(?:(?:examine|review) all (?:open )?issues[,.;] (?:please )?)?(?:please )?(?:fix|repair) (?:all (?:open )?issues|them all),? (?:and )?(?:then )?(?:close|start closing) (?:them|all issues)""" +
            """(?: (?:once|after|when) (?:an? )?action (?:is|has been|was) taken|[.;] as long as (?:there was action taken|action (?:is|was|has been) taken),? (?:it|the issue) should be considered resolved)[.!]?$"""
    )
    private val branchPlacement = Regex(
        """(?i)(?:base (?:it|the work|all changes) (?:on|off) the latest (?:pr|pull request) branch|""" +
            """all (?:new )?(?:changes(?: and implementations)?|fixes|implementations) (?:need to|must|should) be on the latest (?:(?:pr|pull request) )?branch)(?: if available)?[.!]?"""
    )

    // Only a complete, positive issue directive can turn a placement sentence
    // into a live source selector. Quoted reports and additional conditions stay inert.
    fun latestIssueBranch(task: String): Boolean {
        if (!task.contains("latest", ignoreCase = true)) return false
        val clauses = GitHubTaskContinuity.request(task).replace(Regex("\\s+"), " ").split(Regex("(?<=[.!?]) "))
        val work = clauses.dropLastWhile(branchPlacement::matches)
        if (work.size == clauses.size || work.isEmpty()) return false
        if (clauses.drop(work.size).none { Regex("(?i)\\b(?:pr|pull request) branch\\b").containsMatchIn(it) }) return false
        val objective = work.joinToString(" ")
        return kind(objective) != null && (actionTaken.matches(objective) || issueOnlyObligation(objective, ""))
    }

    fun allowsIntake(task: String, repository: String): Boolean =
        issueOnlyObligation(task, repository) ||
            latestIssueBranch(task) ||
            actionTaken.matches(GitHubTaskContinuity.request(task).replace(Regex("\\s+"), " "))

    fun closurePolicy(task: String): ClosurePolicy? = when (kind(task)) {
        null -> null
        WorkKind.REPAIR_ONLY -> ClosurePolicy.KEEP_OPEN
        WorkKind.CLOSURE_ONLY -> ClosurePolicy.CLOSE_ONLY
        WorkKind.REPAIR_AND_CLOSE -> {
            val accepted = GitHubTaskContinuity.request(task).trim().replace(Regex("\\s+"), " ")
            // Recognized placement sentences do not change the explicit issue
            // policy. Keep every other clause, including extra closure conditions,
            // in the whole-directive match. The accepted request and its branch
            // requirements remain unchanged in the task binding and planner.
            val policyRequest = accepted.split(Regex("(?<=[.!?]) "))
                .dropLastWhile(branchPlacement::matches).joinToString(" ")
            if (actionTaken.matches(policyRequest)) ClosurePolicy.ACTION_TAKEN else ClosurePolicy.VERIFIED_REPAIR
        }
    }

    private fun request(task: String): String = GitHubRequestMaterial.project(GitHubTaskContinuity.request(task)).intent.replace(quoted, " ")

    private fun prohibited(request: String): Set<String> = buildSet {
        prohibition.findAll(request).forEach { directive ->
            Regex("(?i)\\b(?:fix|repair|resolve|close)\\b").findAll(directive.groupValues[1]).forEach { add(it.value.lowercase(java.util.Locale.ROOT)) }
        }
        if (keepOpen.containsMatchIn(request) || withoutClosing.containsMatchIn(request)) add("close")
    }

    fun repairsProhibited(task: String): Boolean {
        val request = request(task)
        return bulk.containsMatchIn(request) && prohibited(request).any { it in setOf("fix", "repair", "resolve") }
    }

    fun kind(task: String): WorkKind? {
        val request = request(task)
        val directives = command.findAll(request).filter { found ->
            val objectText = request.substring(found.range.last + 1)
            bulk.find(objectText)?.range?.first == 0 ||
                pronoun.containsMatchIn(objectText) &&
                bulk.containsMatchIn(request.substring(0, found.range.first))
        }.toList()
        if (directives.isEmpty()) return null
        val repair = directives.any { directive ->
            if (repairVerb.containsMatchIn(directive.groupValues[1])) return@any true
            val objectText = request.substring(directive.range.last + 1)
            val target = bulk.find(objectText)?.takeIf { it.range.first == 0 } ?: pronoun.find(objectText) ?: return@any false
            val qualifiedTail = objectText.substring(target.range.last + 1)
            val tail = repositoryQualifier.find(qualifiedTail)?.let { qualifiedTail.substring(it.range.last + 1) } ?: qualifiedTail
            // The condition must immediately qualify these issues. A later fix
            // of an unrelated file, or quoted example text, is not repair intent.
            conditionalRepair.containsMatchIn(tail.take(512))
        }
        val forbidden = prohibited(request)
        if (repair && forbidden.any { it in setOf("fix", "repair", "resolve") } || !repair && "close" in forbidden) return null
        return if (repair) {
            if ("close" in forbidden) WorkKind.REPAIR_ONLY else WorkKind.REPAIR_AND_CLOSE
        } else {
            WorkKind.CLOSURE_ONLY
        }
    }

    /** Consume the whole obligation; extra criteria or conditions cannot inherit issue-only acceptance. */
    fun issueOnlyObligation(requirement: String, repository: String): Boolean {
        var remaining = GitHubTaskContinuity.request(requirement).trim().removePrefix("- ").trimEnd('.', '!', '?').trim()
        var issueTarget = false
        var action = false
        while (remaining.isNotBlank()) {
            val clause = issueClause.find(remaining) ?: return false
            val target = clause.groupValues[2]
            if (Regex("(?i)\\bissues?$").containsMatchIn(target)) {
                issueTarget = true
            } else if (!issueTarget) {
                return false
            }
            if (clause.groupValues[3].isNotBlank() && !repository.equals(clause.groupValues[3], true)) return false
            val clauseAction = Regex("(?i)\\b(?:fix|repair|resolve|close)\\b").containsMatchIn(clause.groupValues[1])
            action = action || clauseAction
            remaining = remaining.substring(clause.range.last + 1)
            if (clauseAction) conditionalRepair.find(remaining)?.let { remaining = remaining.substring(it.range.last + 1) }
            if (remaining.isBlank()) return issueTarget && action
            val separator = issueSeparator.find(remaining) ?: return false
            remaining = remaining.substring(separator.range.last + 1)
            if (remaining.isBlank()) return false
        }
        return false
    }
}
