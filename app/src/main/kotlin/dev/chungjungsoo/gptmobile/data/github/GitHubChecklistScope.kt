package dev.chungjungsoo.gptmobile.data.github

/** One scope contract for planning, reporting and completion. */
internal object GitHubChecklistScope {
    // The v3 marker remains a complete-inventory contract for already accepted tasks.
    const val PRESET_SCOPE = "[github-integration-scope:v3 catalog=full pagination=complete]"
    const val BOUNDED_SCOPE = "[github-integration-scope:v4 catalog=full pagination=bounded]"
    const val BOUNDED_CONFORMANCE = "BOUNDED_CONFORMANCE"
    const val COMPLETE_INVENTORY = "COMPLETE_INVENTORY"
    private const val PAGINATION_MARKER = "[github-integration-pagination:"
    private val paginationSelection = Regex("^\\[github-integration-pagination:([^]\\r\\n]+)]$")

    private val negatedReadOnly = Regex("(?i)\\bnot\\s+read[ -]only\\b")
    private val readOnlyScope = Regex("(?i)\\bread[ -]only\\b|\\bno writes\\b|\\bwithout (?:writes|changes)\\b")
    private val writeRequest = Regex("(?i)\\b(?:include|allow|perform|test|with)\\s+(?:the\\s+)?(?:writes|mutations)\\b")
    private val negatedRequest = Regex("(?i)(?:\\b(?:not|never|without|no)|\\bdon['’]t)\\s*$")

    fun supportedFixturePlan(task: String): Boolean = !readOnly(task) && PRESET_SCOPE !in task && "[github-workflow-preset:test_integration]" in task && "supported fixture test matrix" in task.lowercase()

    fun readOnly(task: String): Boolean = GitHubIntegrationTestMode.selected(task) == GitHubIntegrationTestMode.READ_ONLY ||
        !negatedReadOnly.containsMatchIn(task) &&
        readOnlyScope.containsMatchIn(task) &&
        writeRequest.findAll(task).none { request ->
            !negatedRequest.containsMatchIn(task.substring(0, request.range.first))
        }

    private val pendingReads = Regex("(?i)\\b(?:finish|complete|resume)\\s+(?:(?:all|the)\\s+)?(?:(?:pending|remaining|unread)\\s+)(?:read(?:s| pages)?|pages|pagination)\\b")
    private val completeInventory = Regex("(?i)\\b(?:all|entire|complete|full)\\s+(?:(?:workflow|ci|run|issue)\\s+)?(?:branches|workflows|pull requests|issues|commits|runs|tags|releases|inventor(?:y|ies)|history)\\b")

    /** Freeze new defaults once. Missing fields on saved tasks are never upgraded implicitly. */
    fun newlyAcceptedPagination(task: String): String? {
        val request = GitHubRequestMaterial.prose(GitHubTaskContinuity.request(task))
        if (!GitHubTestChecklist.integration(request)) return null
        selectedPagination(request)?.let { return it }
        return if (explicitInventory(request) || PRESET_SCOPE in request && exhaustive(request)) COMPLETE_INVENTORY else BOUNDED_CONFORMANCE
    }

    fun paginationMetadataLine(line: String): Boolean = paginationSelection.matches(line.trim())

    private fun selectedPagination(task: String): String? {
        val values = GitHubRequestMaterial.prose(task).lineSequence().mapNotNull { paginationSelection.matchEntire(it.trim())?.groupValues?.get(1) }.toSet()
        if (values.isEmpty()) return null
        return if (values == setOf(COMPLETE_INVENTORY)) COMPLETE_INVENTORY else BOUNDED_CONFORMANCE
    }

    fun effectivePagination(task: String, contract: kotlinx.serialization.json.JsonObject?): String {
        val value = (contract?.get("integration_pagination_mode") as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return task
        val mode = value.takeIf { it == COMPLETE_INVENTORY } ?: BOUNDED_CONFORMANCE
        val marker = "$PAGINATION_MARKER$mode]"
        if (selectedPagination(task) == mode) return task
        val prose = GitHubRequestMaterial.prose(task).lines()
        val projected = task.lines().filterIndexed { index, _ -> !paginationMetadataLine(prose.getOrElse(index) { "" }) }.joinToString("\n").trimEnd()
        return "$projected\n\n$marker"
    }

    fun boundedConformance(task: String): Boolean = !exhaustive(task) && (BOUNDED_SCOPE in GitHubRequestMaterial.prose(task) || selectedPagination(task) == BOUNDED_CONFORMANCE)

    private fun explicitInventory(task: String): Boolean =
        !pendingReads.findAll(task).any { negatedRequest.containsMatchIn(task.substring(0, it.range.first)) } &&
            (requested(pendingReads, task) || requested(completeInventory, task))

    /** The user asked for one complete collection, as opposed to a complete set of capability checks. */
    fun namesInventory(task: String): Boolean = explicitInventory(GitHubRequestMaterial.prose(task))

    fun exhaustive(task: String): Boolean {
        val scope = GitHubRequestMaterial.prose(task)
        // An explicit limit on finishing pending pages outranks implied full
        // traversal and preset markers; unrelated negation does not change it.
        if (pendingReads.findAll(scope).any { negatedRequest.containsMatchIn(scope.substring(0, it.range.first)) }) return false
        selectedPagination(scope)?.let { return it == COMPLETE_INVENTORY }
        if (explicitInventory(scope)) return true
        if (BOUNDED_SCOPE in scope) return false
        // Saved v2 tasks keep their accepted sample scope. A new complete suite
        // follows issued pages within its original call/deadline/cleanup limits.
        if ("[github-integration-scope:v2 catalog=full pagination=sample]" in scope ||
            Regex("(?i)\\b(?:sample(?:d)?|smoke|spot[ -]check)\\b").containsMatchIn(scope.lineSequence().filterNot { it.trim().startsWith("[github-integration-sample:") }.joinToString("\n"))
        ) {
            return false
        }
        return PRESET_SCOPE in scope ||
            GitHubTestChecklist.integration(scope) &&
            requested(Regex("(?i)\\b(?:all|every|complete|full|comprehensive)\\b"), scope)
    }

    private fun requested(pattern: Regex, task: String): Boolean = pattern.findAll(task).any { match ->
        !negatedRequest.containsMatchIn(task.substring(0, match.range.first))
    }
}
