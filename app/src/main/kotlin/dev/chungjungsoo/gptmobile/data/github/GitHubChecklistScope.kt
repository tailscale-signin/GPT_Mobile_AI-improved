package dev.chungjungsoo.gptmobile.data.github

/** One scope contract for planning, reporting and completion. */
internal object GitHubChecklistScope {
    const val PRESET_SCOPE = "[github-integration-scope:v3 catalog=full pagination=complete]"

    private val negatedReadOnly = Regex("(?i)\\bnot\\s+read[ -]only\\b")
    private val readOnlyScope = Regex("(?i)\\bread[ -]only\\b|\\bno writes\\b|\\bwithout (?:writes|changes)\\b")
    private val writeRequest = Regex("(?i)\\b(?:include|allow|perform|test|with)\\s+(?:the\\s+)?(?:writes|mutations)\\b")
    private val negatedRequest = Regex("(?i)(?:\\b(?:not|never|without|no)|\\bdon['’]t)\\s*$")

    fun supportedFixturePlan(task: String): Boolean = PRESET_SCOPE !in task && "[github-workflow-preset:test_integration]" in task && "supported fixture test matrix" in task.lowercase()

    fun readOnly(task: String): Boolean = GitHubIntegrationTestMode.selected(task) == GitHubIntegrationTestMode.READ_ONLY ||
        !negatedReadOnly.containsMatchIn(task) &&
        readOnlyScope.containsMatchIn(task) &&
        writeRequest.findAll(task).none { request ->
            !negatedRequest.containsMatchIn(task.substring(0, request.range.first))
        }

    private val pendingReads = Regex("(?i)\\b(?:finish|complete|resume)\\s+(?:(?:all|the)\\s+)?(?:(?:pending|remaining|unread)\\s+)(?:read(?:s| pages)?|pages|pagination)\\b")

    fun exhaustive(task: String): Boolean {
        // An explicit limit on finishing pending pages outranks implied full
        // traversal and preset markers; unrelated negation does not change it.
        if (pendingReads.findAll(task).any { negatedRequest.containsMatchIn(task.substring(0, it.range.first)) }) return false
        if (requested(pendingReads, task) || requested(Regex("(?i)\\b(?:all|entire|complete|full)\\s+(?:(?:workflow|ci|run|issue)\\s+)?(?:branches|workflows|pull requests|issues|commits|runs|tags|releases|inventor(?:y|ies)|history)\\b"), task)) return true
        // Saved v2 tasks keep their accepted sample scope. A new complete suite
        // follows issued pages within its original call/deadline/cleanup limits.
        if ("[github-integration-scope:v2 catalog=full pagination=sample]" in task ||
            Regex("(?i)\\b(?:sample(?:d)?|smoke|spot[ -]check)\\b").containsMatchIn(task)
        ) {
            return false
        }
        return PRESET_SCOPE in task ||
            GitHubTestChecklist.integration(task) &&
            requested(Regex("(?i)\\b(?:all|every|complete|full|comprehensive)\\b"), task)
    }

    private fun requested(pattern: Regex, task: String): Boolean = pattern.findAll(task).any { match ->
        !negatedRequest.containsMatchIn(task.substring(0, match.range.first))
    }
}
