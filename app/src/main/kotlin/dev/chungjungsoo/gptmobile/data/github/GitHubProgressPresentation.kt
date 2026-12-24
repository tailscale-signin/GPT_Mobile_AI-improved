package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore

/** Keep the activity separate from the header's single authoritative duration. */
internal object GitHubProgressPresentation {
    enum class PreviewKind { WEB, INSPECT, EDIT, CHECKS, BRANCH, WAIT, ATTENTION, REVIEW, ACTIVITY }

    private val previewKinds = listOf(
        PreviewKind.WAIT to "waiting|awaiting|queued|paused|approval|rate.limit|retry.after",
        PreviewKind.ATTENTION to "failed|failure|problem|error|attention|recovering|blocked",
        PreviewKind.WEB to "internet|web|webpages?|websites?|online|browsing",
        PreviewKind.EDIT to "editing|writing|patch(?:ing)?|implementing|change request|requested change|response together",
        PreviewKind.CHECKS to "builds?|tests?|testing|checks?|validation|verifying",
        PreviewKind.BRANCH to "branches|branch|commits?|pull requests?|merging",
        PreviewKind.INSPECT to "search(?:ing)?|files?|source|code|reading|examining|inspecting|tracing|retriev(?:ed|ing)|rechecking",
        PreviewKind.REVIEW to "review(?:ing)?|results?|comparing"
    ).map { (kind, words) -> kind to Regex("\\b(?:$words)\\b", RegexOption.IGNORE_CASE) }

    /** Decorative hint from public activity only; it never implies a successful result. */
    fun previewKind(text: String): PreviewKind = previewKinds.firstOrNull { it.second.containsMatchIn(text.take(4000)) }?.first ?: PreviewKind.ACTIVITY

    // Short-lived GitHub App sign-ins belong to the app or its relay and are never content.
    private val appSignIn = Regex("""\bgh[su]_[A-Za-z0-9_.-]{7,}""")

    /** Passwords and keys that belong to the content are hidden in a private chat only. */
    private fun visible(text: String, privateChat: Boolean): String = if (privateChat) {
        (dev.chungjungsoo.gptmobile.data.diagnostics.redactChatDebugData(kotlinx.serialization.json.JsonPrimitive(text)) as kotlinx.serialization.json.JsonPrimitive).content
    } else {
        appSignIn.replace(text, "[redacted]")
    }

    fun taskLabel(task: String): String {
        val firstLine = GitHubTaskContinuity.request(task).lineSequence().map(String::trim).firstOrNull(String::isNotBlank).orEmpty()
        return visible(firstLine, PrivacyModeStore.active()).replace(Regex("[\\p{Cntrl}<>`*#\\[\\]]"), " ").replace(Regex("\\s+"), " ")
            .trim().take(120).dropLastWhile(Char::isHighSurrogate).trimEnd().ifBlank { "your repository request" }
    }

    /** Keep the opening anchored to the user's actual request, not a stock GitHub-status script. */
    fun taskFocus(task: String): String {
        val request = taskLabel(task)
            .replace(Regex("""(?i)^(?:(?:please|can you|could you|would you)\s+)*"""), "")
            .replace(Regex("""(?i)^(?:fix|repair|debug|resolve|review|examine|exaine|inspect|investigate|analyze|audit|improve|enhance|redesign|design|change|update|make|implement|add|check|look at|merge)\s+"""), "")
            .substringBefore(',').substringBefore(';').trim().trimEnd('.', '?', '!', ':')
        val clipped = request.take(78).trim()
        return (if (request.length > 78) clipped.substringBeforeLast(' ', clipped) else clipped)
            .ifBlank { "your repository request" }
    }

    fun introduction(rawTask: String): String {
        val task = GitHubTaskContinuity.request(rawTask).take(6000)
        if (GitHubTaskContinuity.sessionAdvice(task)) return "I’ll review where this chat lost progress and use those findings to suggest changes to the GitHub integration."
        if (GitHubTaskContinuity.sessionAudit(task)) return "I’ll review earlier runs for the findings and blockers recorded in this conversation and explain what they prevented."
        if (GitHubTaskContinuity.analysisReport(task)) return "I’ll summarize the available findings and identify what still needs verification."
        if (Regex("""(?i)^\s*(?:what|which)\b.*\b(?:this session|this conversation|so far)\b""").containsMatchIn(task)) {
            return "I’ll review the findings and blockers recorded in this conversation and explain what they prevented."
        }
        when (GitHubWorkflowPreset.fromRequest(task)?.id) {
            "diagnose_ci" -> return "I’ll find the failed jobs on this revision and read their logs to see which step broke."
            "review_branch" -> return "I’ll compare the branch with its base, then follow the changed lines into the relevant tests."
            "test_integration" -> return "I’ll check which GitHub tools are available here, then exercise the reads and fixture actions this repository allows."
            "implement_issue" -> return "I’ll trace the reported behavior to its source and identify the change and tests it needs."
            "prepare_release" -> return "I’ll match the build and test results to the selected revision, then check the packages that would ship."
        }
        // Select a known purpose instead of inserting a clipped imperative from
        // the request. This opening describes inspection, never write authority.
        fun mentions(pattern: String) = Regex("(?i)\\b(?:$pattern)\\b").containsMatchIn(task)
        val pullRequest = Regex("""(?i)\b(?:pull request|pr)\s*#?\s*(\d{1,10})\b""").find(task)?.groupValues?.get(1)
        val issue = Regex("""(?i)\bissue\s*#?\s*(\d{1,10})\b""").find(task)?.groupValues?.get(1)
        return when {
            GitHubIssueRemediation.issueOnlyObligation(task, "") ->
                "I’ll check the complete open issue list to see which reports need action."
            GitHubStatusRequest.matches(task) ->
                "I’ll check the repository status, open pull requests and checks on the selected branch."
            mentions("summaries|summary (?:preview|text|format|style)|description previews?") ->
                "I’ll check how the summaries are written and where the same wording repeats."
            GitHubTaskCoverage.matches(task) ->
                "I’ll compare the available GitHub tools with the recorded tests to see what is covered and what remains untested."
            mentions("captions?|word timing|speech timing") ->
                "I’ll trace how captions follow the audio and check where their timing diverges."
            mentions("microphone|mic capture") ->
                "I’ll trace microphone capture through voice chat and check where it can stop working."
            mentions("voice|speech|audio|pronunciation") ->
                "I’ll follow the audio path from generation to playback and check the behavior you described."
            mentions("benchmarks?|benchmarking") ->
                "I’ll check how the benchmark starts, then follow any failure into its setup and execution."
            mentions("workflow runs?|recent runs?") ->
                "I’ll look up the recent workflow runs and check their current status."
            mentions("build|ci|checks?|tests?") && mentions("failed|failing|failure|broken|error") ->
                "I’ll find the affected build or test and read its output to understand what went wrong."
            pullRequest != null ->
                "I’ll read PR #$pullRequest and compare its changes with the relevant checks and review feedback."
            issue != null ->
                "I’ll read issue #$issue and trace the reported behavior into the relevant code."
            mentions("merge|release|publish|publishing") ->
                "I’ll check the current changes, review state and build results to see what is ready to ship."
            mentions("branch|pull requests?|commits?|changes") ->
                "I’ll compare the branch with its base and follow the relevant changes into the source."
            mentions("github|intelligence|integration") ->
                "I’ll follow the GitHub workflow through the current code and check where progress breaks down."
            mentions("fix|repair|debug|resolve|crash|failure") ->
                "I’ll trace the reported problem through the current code and check what causes it."
            mentions("summari[sz]e|summary") ->
                "I’ll read the relevant records and pull together the findings that matter for your question."
            mentions("explain|how|why") ->
                "I’ll follow the relevant code and explain how it produces the behavior you’re asking about."
            else ->
                "I’ll check the relevant source and repository records, then explain what they show."
        }
    }

    /** Match only the old application-owned opening, never arbitrary findings. */
    fun isLegacyIntroduction(text: String): Boolean = legacyIntroduction.matches(text.trim().replace(Regex("\\s+"), " "))

    private val legacyIntroduction = Regex("""^I[’']ll work through .{1,120} in the current branch and check the result against what you requested\.$""")

    /** Obsolete application templates carry no new finding and must not replace public model prose. */
    fun isGenericProgress(text: String): Boolean {
        val normalized = text.trim().replace(Regex("\\s+"), " ")
        return Regex("(?i)^I have completed \\d+ repository operations\\b|^Saved operation results:\\s*\\d+|^I have received (?:your|the) request\\b|^\\d+ tool calls finished\\. Recent work:").containsMatchIn(normalized) ||
            normalized.trimEnd('.', '…').lowercase(java.util.Locale.ROOT) in setOf(
                "reviewing the latest result and the next step",
                "reviewing the latest result",
                "result received",
                "looking through the repository information for the task"
            )
    }

    /** Known activity-only prose is not a finding, even when the model writes it. */
    fun isEmptySummary(text: String): Boolean {
        val sentences = summaryKey(text).split(Regex("""[.!?]+\s*""")).filter(String::isNotBlank)
        return sentences.isEmpty() ||
            sentences.all { sentence ->
                emptySummarySentence.matches(sentence.trim()) ||
                    emptySummaryNotice.matches(sentence.trim()) ||
                    sentence.trim() in setOf(
                        "work is in progress",
                        "the investigation is in progress",
                        "i will report back with the results",
                        "i will share an update when i have more information",
                        "reviewing the latest result and the next step",
                        "reviewing the latest result",
                        "result received",
                        "looking through the repository information for the task"
                    )
            }
    }

    private val emptySummarySentence = Regex(
        """^(?:i am |i will |i have been )?(?:still |continue |continuing to )?(?:review(?:ing)?|check(?:ing)?|inspect(?:ing)?|examin(?:e|ing)|investigat(?:e|ing)|look(?:ing)?)(?: at| through| into)? (?:the |your |this )?(?:latest |current |requested |repository |source |available |relevant )*(?:results?|request|task|code|files?|information|details|evidence|issue|work|repository)$"""
    )
    private val emptySummaryNotice = Regex("""^(?:i have completed \d+ repository operations|saved operation results:\s*\d+|i have received (?:your|the) request|\d+ tool calls finished)$""")

    private val liveCounter = Regex("""^(checks?|files?|steps?|pages?|jobs?|items?|records?|operations?|tools?)\s*:?\s*\d+\s*/\s*\d+\b""", RegexOption.IGNORE_CASE)

    /** Reuse the row when an observed collection advances. */
    fun liveKey(text: String): String? {
        val kind = liveCounter.find(text.trimStart())?.groupValues?.get(1)?.lowercase(java.util.Locale.ROOT)?.removeSuffix("s") ?: return null
        return "github-$kind-counts"
    }

    /** Stable rows for known mechanical activity, with case-sensitive targets. */
    fun semanticActivityKey(raw: String): String? {
        val visible = preview(raw).trim()
        val phrase = lineKey(visible.substringBefore(" · "))
        val family = when {
            phrase in commitActivity || commitPurpose.matches(phrase) -> "commit-history"
            phrase in reviewActivity -> "review-comparison"
            phrase in pullRequestActivity -> "pull-request-inspection"
            phrase in repositoryActivity -> "repository-inspection"
            else -> return null
        }
        return "github-$family:" + visible.substringAfter(" · ", "")
    }

    fun legacyNarrative(raw: String): String {
        val visible = preview(raw).trim()
        val replacement = when (lineKey(visible.substringBefore(" · "))) {
            "reading recent changes" -> "Tracing recent repository commits"
            "commit history result received" -> "Commit-history data retrieved for inspection"
            "resolving exact review comparison revisions" -> "Checking which revisions to compare"
            "inspecting pr changes" -> "Reading pull request details"
            "pull request inspection result received" -> "Pull request details are ready to review"
            "inspecting repository information" -> "Checking repository details"
            "repository operation result received" -> "Repository details are ready to review"
            else -> return raw
        }
        return replacement + if (" · " in visible) " · " + visible.substringAfter(" · ") else ""
    }

    private val commitActivity = setOf(
        "reading recent changes",
        "commit history result received",
        "tracing recent repository commits",
        "commit-history data retrieved for inspection",
        "rechecking recent commits for new evidence"
    )
    private val commitPurpose = Regex("""tracing recent commits relevant to (?:the integration audit|the pagination investigation|the preview redesign|the requested tests|the repository task)""")
    private val reviewActivity = setOf("resolving exact review comparison revisions", "checking which revisions to compare")
    private val pullRequestActivity = setOf(
        "inspecting pr changes",
        "pull request inspection result received",
        "reading pull request details",
        "pull request details are ready to review"
    )
    private val repositoryActivity = setOf(
        "inspecting repository information",
        "repository operation result received",
        "checking repository details",
        "repository details are ready to review"
    )

    /** Compare displayed lines, including whitespace and formatting differences. */
    fun lineKey(text: String): String = preview(text).replace(Regex("\\s+"), " ").trim().trimEnd('.', '…').lowercase(java.util.Locale.ROOT)

    /** Ignore presentation changes without erasing paths, identifiers, numbers or negation. */
    fun summaryKey(text: String): String = preview(text)
        .replace(Regex("""(?m)^\s{0,3}(?:#{1,6}|[-*+])\s+"""), "")
        .replace(Regex("""\*\*|`"""), "")
        .replace('’', '\'')
        .lowercase(java.util.Locale.ROOT)
        .replace(Regex("""\bi'll\b"""), "i will")
        .replace(Regex("""\bi'm\b"""), "i am")
        .replace(Regex("""\bi've\b"""), "i have")
        .replace(Regex("""\s+"""), " ")
        .trim().trimEnd('.', '…')

    /** Retained presentation-only controls are not evidence or activity. Match whole labels,
     * never prose that discusses a control or a genuine Gateway rejection. */
    fun isPresentationChrome(text: String): Boolean {
        val normalized = text.trim()
            .replace(Regex("[\\s·]+"), " ")
            .lowercase(java.util.Locale.ROOT)
        return normalized in setOf(
            "show activity",
            "hide activity",
            "expand activity",
            "collapse activity",
            "show diagnostics",
            "hide diagnostics",
            "execution details",
            "hide execution details",
            "client execution gateway unsupported for this profile",
            "client execution gateway unsupported for this profile execution details",
            "client execution gateway unsupported for this profile hide execution details"
        )
    }

    /** Exact application staging notices expire when a visible response or terminal result arrives. */
    fun isTransientActivity(text: String): Boolean = lineKey(text) in setOf(
        "putting the response together",
        "preparing the requested repository checks",
        "locating the relevant repository evidence"
    )

    private val duration = Regex("""\b\d{1,4}:\d{2}(?::\d{2})?\b|\b\d+\s*(?:ms|s|seconds?|minutes?|hours?)\s+elapsed\b|\belapsed\s*[:=]\s*\d+\s*(?:ms|s|seconds?|minutes?|hours?)?""", RegexOption.IGNORE_CASE)
    private val prefix = Regex("""^status\b\s*(?:[:·|—-]\s*)?""", RegexOption.IGNORE_CASE)

    // Technical words inside source paths and identifiers must retain their exact spelling.
    private fun publicWord(pattern: String) = Regex("(?<![A-Za-z0-9_./\\\\`-])(?:$pattern)(?![A-Za-z0-9_./\\\\`-])", RegexOption.IGNORE_CASE)
    private val internalOperation = publicWord("(?:github_|tool_)[A-Za-z0-9_]+")
    private val publicWords = mapOf("receipts" to "recorded results", "receipt" to "recorded result", "dispatch" to "request", "schema" to "tool definition", "checkpoint" to "saved progress", "prefill" to "model preparation", "provenance" to "source evidence").map { (internal, public) -> publicWord(internal) to public }

    /** A running request knows its own privacy. The interface has no request and must pass the chat's setting. */
    fun preview(raw: String, privateChat: Boolean = PrivacyModeStore.active()): String {
        val text = raw.trim()
        if (text.isBlank()) return ""
        var visible = internalOperation.replace(visible(text, privateChat)) { it.value.removePrefix("github_").removePrefix("tool_").replace('_', ' ') }
        publicWords.forEach { (internal, public) -> visible = visible.replace(internal, public) }
        return visible
    }

    fun activity(raw: String): String {
        val lines = raw.lineSequence().map(String::trim).filter(String::isNotBlank).toList()
        // The retained GitHub heartbeat has a task title followed by current activity.
        val line = lines.firstOrNull { it.contains("elapsed", ignoreCase = true) }
            ?: lines.firstOrNull { !it.equals("status", ignoreCase = true) }.orEmpty()
        return duration.replace(prefix.replace(line, ""), "")
            .replace(Regex("""\s+"""), " ")
            .trim(' ', '·', '|', '—', '-', ':', '.')
            .ifBlank { "Preparing the requested repository checks" }
    }
}

/** A typed, token-free representation of real public tool progress. */
internal enum class GitHubPreviewPhase { STARTED, RESULT }

internal data class GitHubPreviewEvent(
    val family: String,
    val action: String,
    val target: String,
    val phase: GitHubPreviewPhase,
    val fallback: String
)

/** Never infer a successful fix, test, approval or merge from an ordinary API reply. */
internal class GitHubPreviewSequence(task: String) {
    private val focus = when {
        task.contains("integration", ignoreCase = true) -> "the integration audit"
        task.contains("pagination", ignoreCase = true) -> "the pagination investigation"
        task.contains("preview", ignoreCase = true) -> "the preview redesign"
        task.contains("test", ignoreCase = true) -> "the requested tests"
        else -> "the repository task"
    }
    private data class Identity(val family: String, val action: String, val target: String, val phase: GitHubPreviewPhase)
    private val observed = linkedMapOf<Identity, Int>()

    fun offer(event: GitHubPreviewEvent): String? {
        val identity = Identity(event.family, event.action, event.target, event.phase)
        val occurrences = observed[identity] ?: 0
        observed[identity] = occurrences + 1
        while (observed.size > 256) observed.remove(observed.keys.first())
        val suffix = event.target.takeIf(String::isNotBlank)?.let { " · $it" }.orEmpty()
        if (occurrences > 0) {
            // Only the second observed start is narrated as a recheck. Repeated
            // result receipts stay in the detailed execution trace.
            return if (occurrences == 1 && event.phase == GitHubPreviewPhase.STARTED) {
                when (event.family to event.action) {
                    "github_context" to "commits" -> "Rechecking recent commits for new evidence$suffix"
                    "github_read" to "" -> "Rechecking the requested source$suffix"
                    "github_search" to "" -> "Refining the repository source search$suffix"
                    else -> null
                }
            } else {
                null
            }
        }
        val started = event.phase == GitHubPreviewPhase.STARTED
        val description = when (event.family to event.action) {
            "github_context" to "commits" ->
                if (started) "Tracing recent commits relevant to $focus" else "Commit-history data retrieved for inspection"
            "github_context" to "checks" ->
                if (started) "Examining recorded CI checks" else "Recorded CI check statuses retrieved for review"
            "github_context" to "changes" ->
                if (started) "Comparing the selected revisions" else "Revision comparison retrieved for inspection"
            "github_context" to "capabilities" ->
                if (started) "Mapping authorized GitHub operations" else "Authorized tool inventory retrieved for review"
            "github_context" to "", "github_context" to "status" ->
                if (started) "Checking repository status" else "Repository status is ready to review"
            "github_context" to "repository" ->
                if (started) "Checking repository details" else "Repository details are ready to review"
            "github_context" to "resolve", "github_context" to "branch" ->
                if (started) "Checking the branch revision" else "Branch revision is available for comparison"
            "github_read" to "" ->
                if (started) "Examining the requested source" else "Source content retrieved for inspection"
            "github_search" to "" ->
                if (started) "Locating relevant implementation files" else "Repository matches retrieved for inspection"
            "github_ci" to "logs", "github_watch_checks" to "logs" ->
                if (started) "Inspecting the CI job log" else "CI job log retrieved for inspection"
            "github_ci" to "jobs", "github_watch_checks" to "jobs" ->
                if (started) "Examining the workflow jobs" else "Workflow job statuses retrieved for review"
            "github_ci" to "runs", "github_watch_checks" to "runs" ->
                if (started) "Looking up recent workflow runs" else "Workflow runs are ready to review"
            "github_ci" to "run", "github_ci" to "status", "github_watch_checks" to "run", "github_watch_checks" to "status" ->
                if (started) "Checking the workflow run" else "Workflow run details are ready to review"
            "github_ci" to "workflows", "github_watch_checks" to "workflows" ->
                if (started) "Looking up workflow definitions" else "Workflow definitions are ready to inspect"
            "github_ci" to "definitions", "github_watch_checks" to "definitions" ->
                if (started) "Reading the workflow configuration" else "Workflow configuration is ready to inspect"
            "github_ci" to "artifacts", "github_watch_checks" to "artifacts" ->
                if (started) "Looking up the run’s build artifacts" else "Build artifact details are ready to review"
            "github_ci" to "", "github_watch_checks" to "" ->
                if (started) "Checking build and test results" else "Build and test results are ready to review"
            "github_pr" to "reviews" ->
                if (started) "Reviewing pull-request feedback" else "Pull-request feedback retrieved for inspection"
            "github_pr" to "list" ->
                if (started) "Locating the relevant pull requests" else "Pull-request inventory retrieved for review"
            "github_pr" to "", "github_pr" to "get", "github_pr" to "context" ->
                if (started) "Reading pull request details" else "Pull request details are ready to review"
            "github_pr" to "comments" ->
                if (started) "Reading the pull request discussion" else "Pull request discussion is ready to review"
            "github_issue" to "", "github_issue" to "get" ->
                if (started) "Reading the issue report" else "Issue details are ready to review"
            "github_issue" to "list" ->
                if (started) "Looking up issue reports" else "Issue reports are ready to review"
            "github_issue" to "comments" ->
                if (started) "Reading the issue discussion" else "Issue discussion is ready to review"
            "github_commit" to "", "github_write" to "", "github_stage_patch" to "" ->
                if (started) {
                    "Preparing an authorized change request"
                } else {
                    "Change request returned; remote outcome needs verification"
                }
            "web_search" to "" ->
                if (started) "Searching web sources relevant to the task" else "Web search results retrieved for review"
            else -> return event.fallback
        }
        return description + suffix
    }
}
