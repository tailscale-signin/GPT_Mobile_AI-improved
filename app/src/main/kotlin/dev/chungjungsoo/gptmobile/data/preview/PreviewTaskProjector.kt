package dev.chungjungsoo.gptmobile.data.preview

import dev.chungjungsoo.gptmobile.data.agent.ProviderWaitKind
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent

/** Everything saved about one run, already limited to that run. The same input always gives the same tasks. */
data class PreviewTaskInput(
    val runId: String,
    val timeline: List<AssistantTimelineItem>,
    val toolEvents: List<ToolEvent>,
    val runStatus: String? = null,
    val active: Boolean = false,
    /** True when streamed answer text is on screen, so no row has to announce it. */
    val answerVisible: Boolean = false,
    val answer: String? = null,
    val wait: PreviewWait? = null,
    val privateValues: List<String> = emptyList(),
    /** Passwords are hidden unless the caller knows that this is not a private chat. */
    val privateChat: Boolean = true,
    /** Repository runs publish their own step notices. Elsewhere such notices are diagnostics. */
    val stepNotices: Boolean = false
)

/**
 * Projects saved execution records into parent tasks for every chat mode.
 *
 * There is no second history: tool events and the message timeline already persist, follow retention
 * and deletion, and survive restarts. Keep one instance per visible run so settled steps stay resolved.
 */
class PreviewTaskProjector {
    private data class SummaryKey(val groupId: String, val state: PreviewTaskState, val evidence: List<MiniPreviewActivity>, val failures: Int, val said: List<String>)

    private val collector = PreviewEventCollector()
    private val summaries = LinkedHashMap<SummaryKey, PreviewSummary?>()
    private var parsedAnswer: Pair<String, CommunicatedText>? = null

    @Synchronized
    fun project(input: PreviewTaskInput): PreviewTaskFeed {
        val signals = collector.collect(input)
        val notes = PreviewNotes.read(input.timeline)
        val drafts = PreviewTaskGrouper.group(signals).toMutableList()
        val phase = if (input.active) phase(input, signals, drafts.any { it.running.isNotEmpty() }) else input.wait
        // Work continues after the last milestone, so its next step already has a task to belong to.
        // A saved wait after a milestone is a task of its own too, so the finished work keeps its result.
        val milestone = drafts.lastOrNull { it.agent == null }?.atMilestone
        if (phase != null && (if (input.active) milestone != false else milestone == true)) drafts += PreviewTaskDraft(drafts.size, null)
        val lastIndex = drafts.indexOfLast { it.agent == null }
        val openIndex = if (input.active && phase != null) lastIndex else -1
        val answer = input.answer?.takeUnless { input.active || it.isBlank() }
        val communicated = communicated(answer).branch()
        val said = ArrayList<String>().apply { answer?.let { add(it) } }
        val titles = HashMap<String, Int>()
        val groups = drafts.mapIndexedNotNull { index, draft ->
            val state = state(draft, open = index == openIndex, last = index == lastIndex, phase, input)
            val live = input.active && state.live
            // Preparation without a tool or a finding is not worth a row once it is over.
            val announced = state == PreviewTaskState.PENDING || state == PreviewTaskState.WAITING && phase != null
            if (!live && !announced && !draft.hasTools && !draft.hasFindings) return@mapIndexedNotNull null
            val id = "${input.runId}:task:${draft.ordinal}"
            val operation = operation(draft)
            val base = title(draft, operation)
            val repeats = titles[base] ?: 0
            titles[base] = repeats + 1
            val headline = headline(draft, state, live, phase)
            val summary = summary(id, draft, state, communicated, said) ?: note(id, draft, notes, communicated, input)
            PreviewTaskGroup(
                id = id,
                runId = input.runId,
                title = outcome(if (repeats == 0) base else "$base$PART${repeats + 1}", state),
                activeText = headline?.text?.let(::withoutTrailingDots),
                operation = operation,
                activeOperation = headline?.operation,
                state = state,
                activities = draft.activities.toList(),
                summary = summary,
                startedAt = draft.activities.firstNotNullOfOrNull { it.startedAt },
                completedAt = if (state.settled) draft.activities.asReversed().firstNotNullOfOrNull { it.completedAt } else null,
                live = live
            )
        }
        if (groups.isEmpty()) return PreviewTaskFeed.EMPTY
        // A reply without any task needs no introduction once it is on screen.
        val opening = (notes.opening ?: collector.opening?.let { PreviewSummaryEngine.fitted(it) ?: it })
            ?.takeIf { input.active && !input.answerVisible || groups.any { group -> group.activities.any { it.toolName != null } } }
            ?.let { PreviewPrivacy.text(it, input.privateValues, input.privateChat) }
            ?.let { PreviewSummary("${input.runId}:opening", "", it, emptyList(), PreviewSummaryEngine.normalized(it)) }
        return PreviewTaskFeed(groups, opening)
    }

    /** What the run itself is doing between recorded steps. Null means a step or the answer already shows it. */
    private fun phase(input: PreviewTaskInput, signals: List<PreviewSignal>, running: Boolean): PreviewWait? = when {
        input.wait != null -> input.wait
        running -> null
        input.runStatus == AgentRunStatus.QUEUED -> PreviewWait(PreviewOperation.QUEUE_MANAGEMENT.active, PreviewOperation.QUEUE_MANAGEMENT)
        signals.lastOrNull() == PreviewSignal.Answer -> if (input.answerVisible) null else PreviewWait(PreviewOperation.FINAL_ANSWER.active, PreviewOperation.FINAL_ANSWER)
        input.answerVisible && signals.none { it is PreviewSignal.Step } -> null
        else -> PreviewWait(PreviewOperation.THINKING.active, PreviewOperation.THINKING)
    }

    private fun headline(draft: PreviewTaskDraft, state: PreviewTaskState, live: Boolean, phase: PreviewWait?): PreviewWait? {
        if (state == PreviewTaskState.WAITING) return phase
        if (state == PreviewTaskState.PENDING) return phase
        if (!live) return null
        val current = draft.running.lastOrNull() ?: return phase
        return PreviewWait(if (current.state == PreviewTaskState.RETRYING) "Retrying · ${current.text}" else current.text, current.operation)
    }

    /** A saved summary belongs to the task that holds the step it was written after. */
    private fun note(id: String, draft: PreviewTaskDraft, notes: PreviewNotes, communicated: CommunicatedText, input: PreviewTaskInput): PreviewSummary? {
        if (notes.summaries.isEmpty()) return null
        val step = draft.activities.lastOrNull { it.toolName != null && it.sequence in notes.summaries } ?: return null
        val visible = PreviewPrivacy.text(notes.summaries.getValue(step.sequence), input.privateValues, input.privateChat) ?: return null
        val text = PreviewSummaryEngine.fitted(visible, communicated) ?: return null
        communicated.add(text)
        return PreviewSummary("$id:note", id, text, listOf(step.id), PreviewSummaryEngine.normalized(text))
    }

    /** A settled task is summarized once. Replayed events reuse the saved paragraph. */
    private fun summary(id: String, draft: PreviewTaskDraft, state: PreviewTaskState, communicated: CommunicatedText, said: MutableList<String>): PreviewSummary? {
        if (!draft.hasFindings || !state.settled) return null
        val key = SummaryKey(id, state, draft.activities.filter { it.finding }, draft.activities.count { it.state == PreviewTaskState.FAILED && !it.recovered }, said.toList())
        val summary = if (key in summaries) summaries[key] else PreviewSummaryEngine.summarize(id, draft.activities, state, communicated).also { summaries[key] = it }
        while (summaries.size > MAX_SUMMARIES) summaries.remove(summaries.keys.first())
        if (summary != null) {
            communicated.add(summary.text)
            said += summary.text
        }
        return summary
    }

    private fun communicated(answer: String?): CommunicatedText {
        if (answer == null) return CommunicatedText()
        parsedAnswer?.takeIf { it.first == answer }?.let { return it.second }
        return CommunicatedText(answer).also { parsedAnswer = answer to it }
    }

    private fun state(draft: PreviewTaskDraft, open: Boolean, last: Boolean, phase: PreviewWait?, input: PreviewTaskInput): PreviewTaskState {
        val steps = draft.activities.filterNot { it.finding }
        if (steps.any { it.state == PreviewTaskState.PAUSED }) return PreviewTaskState.PAUSED
        if (open && input.wait != null) return PreviewTaskState.WAITING
        if (steps.any { it.state == PreviewTaskState.RETRYING }) return PreviewTaskState.RETRYING
        if (steps.any { it.state == PreviewTaskState.ACTIVE || it.state == PreviewTaskState.PENDING }) return PreviewTaskState.ACTIVE
        if (open) return if (phase?.operation == PreviewOperation.QUEUE_MANAGEMENT) PreviewTaskState.PENDING else PreviewTaskState.ACTIVE
        // The run's own outcome belongs to the task it was working on, never to finished ones.
        if (last && !input.active) {
            when (input.runStatus) {
                AgentRunStatus.INTERRUPTED, AgentRunStatus.RUNNING, AgentRunStatus.QUEUED -> return PreviewTaskState.INTERRUPTED
                AgentRunStatus.CANCELED -> return PreviewTaskState.CANCELLED
                AgentRunStatus.WAITING_FOR_APPROVAL -> return PreviewTaskState.PAUSED
                AgentRunStatus.WAITING_PROVIDER_LIMIT, AgentRunStatus.WAITING_MEMORY, AgentRunStatus.WAITING_REMOTE_JOB -> return PreviewTaskState.WAITING
                AgentRunStatus.FAILED -> return if (steps.any { it.state == PreviewTaskState.COMPLETED }) PreviewTaskState.PARTIALLY_COMPLETED else PreviewTaskState.FAILED
                AgentRunStatus.PARTIAL, AgentRunStatus.EVIDENCE_MISSING, AgentRunStatus.BLOCKED -> return PreviewTaskState.PARTIALLY_COMPLETED
            }
        }
        val unresolved = steps.filter { !it.recovered && it.state != PreviewTaskState.COMPLETED }
        return when {
            unresolved.isEmpty() -> PreviewTaskState.COMPLETED
            steps.any { it.state == PreviewTaskState.COMPLETED } -> PreviewTaskState.PARTIALLY_COMPLETED
            unresolved.any { it.state == PreviewTaskState.INTERRUPTED } -> PreviewTaskState.INTERRUPTED
            unresolved.all { it.state == PreviewTaskState.CANCELLED } -> PreviewTaskState.CANCELLED
            else -> PreviewTaskState.FAILED
        }
    }

    /** The operation most of the task's own work was about, with the newest winning a tie. */
    private fun operation(draft: PreviewTaskDraft): PreviewOperation {
        val objective = draft.dominantObjective()
        val steps = draft.activities.filterNot { it.finding }
        val relevant = steps.filter { it.operation.objective == objective }.ifEmpty { steps }
        val counts = relevant.groupingBy { it.operation }.eachCount()
        val most = counts.values.maxOrNull() ?: return PreviewOperation.ORGANIZING
        return relevant.last { counts[it.operation] == most }.operation
    }

    private fun title(draft: PreviewTaskDraft, operation: PreviewOperation): String {
        val steps = draft.activities.count { !it.finding && !it.operation.supporting }
        val same = draft.activities.count { it.operation == operation }
        val objective = draft.dominantObjective()
        return when {
            draft.agent != null && objective != PreviewObjective.DELEGATION -> "${draft.agent}: ${lowerFirst(operation.settled)}"
            operation == PreviewOperation.TOOL_USE -> draft.activities.lastOrNull { it.operation == operation }?.text?.removePrefix("Using ")?.replaceFirstChar(Char::uppercase) ?: operation.settled
            // Name the exact operation when it was most of the work, otherwise the shared objective.
            objective == null || same * 2 > steps -> operation.settled
            else -> objective.title
        }
    }

    private fun outcome(title: String, state: PreviewTaskState): String = when (state) {
        PreviewTaskState.FAILED -> "$title did not finish"
        PreviewTaskState.INTERRUPTED -> "$title was interrupted"
        PreviewTaskState.CANCELLED -> "$title was stopped"
        else -> title
    }

    /** Keeps acronyms such as PDF intact. */
    private fun lowerFirst(text: String): String = if (text.getOrNull(1)?.isUpperCase() == true) text else text.replaceFirstChar(Char::lowercase)

    private fun withoutTrailingDots(text: String): String = text.trimEnd().trimEnd('.', '…').trimEnd()

    companion object {
        private const val MAX_SUMMARIES = 256

        /** Searching and reading take turns, so the same kind of task can return several times. */
        internal const val PART = ", part "

        /** Typed waits only. An elapsed timer is never presented as a reason. */
        fun wait(status: String?, kind: ProviderWaitKind?, retryAt: String? = null): PreviewWait? = when (status) {
            AgentRunStatus.WAITING_MEMORY -> PreviewWait("Waiting for available memory", PreviewOperation.MEMORY_MANAGEMENT)
            AgentRunStatus.WAITING_REMOTE_JOB -> PreviewWait("Waiting for the remote job", PreviewOperation.BACKGROUND_EXECUTION)
            AgentRunStatus.WAITING_PROVIDER_LIMIT -> {
                val schedule = retryAt?.let { " · next try at $it" }.orEmpty()
                when (kind) {
                    ProviderWaitKind.GITHUB_TRANSPORT -> PreviewWait("Waiting for the GitHub connection to recover$schedule", PreviewOperation.CONNECTION_RESTORATION)
                    ProviderWaitKind.GATEWAY_CAPABILITY -> PreviewWait("Reconnecting to Gateway$schedule", PreviewOperation.GATEWAY_CONNECTION)
                    ProviderWaitKind.PROVIDER -> PreviewWait("Waiting for provider$schedule", PreviewOperation.PROVIDER_WAIT)
                    ProviderWaitKind.LOCAL_MEMORY -> PreviewWait("Waiting for available memory", PreviewOperation.MEMORY_MANAGEMENT)
                    else -> PreviewWait("Recovering saved work$schedule", PreviewOperation.ERROR_RECOVERY)
                }
            }
            else -> null
        }
    }
}
