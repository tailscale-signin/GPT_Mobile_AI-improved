package dev.chungjungsoo.gptmobile.data.preview

import dev.chungjungsoo.gptmobile.data.agent.ToolResultCheckpoint
import dev.chungjungsoo.gptmobile.data.conversation.AnswerProjection
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventError
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.data.github.GitHubChatProgress
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressPresentation
import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily
import java.net.URI
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** What the grouper consumes. Only recorded events become signals; model reasoning is a phase, never text. */
internal sealed interface PreviewSignal {
    /** [work] tells a repeated attempt from new work. It is compared, never shown. */
    data class Step(val activity: MiniPreviewActivity, val work: String, val connection: String?) : PreviewSignal
    data class Finding(val activity: MiniPreviewActivity) : PreviewSignal
    data object Thinking : PreviewSignal
    data object Answer : PreviewSignal
}

/**
 * Normalizes one run's saved tool events and public notices into ordered, deduplicated signals.
 * A completed step is resolved once and reused, so a long history costs nothing on later updates.
 */
internal class PreviewEventCollector {
    private data class ToolKey(val eventId: String, val status: String, val isError: Boolean, val completedAt: Long?, val active: Boolean)

    private val steps = LinkedHashMap<ToolKey, PreviewSignal.Step>()
    private val findings = LinkedHashMap<String, PreviewSignal>()
    private val notices = LinkedHashMap<String, Notice>()

    /** The same text always resolves to the same visible line and operation. */
    private data class Notice(val visible: String, val operation: PreviewOperation)

    /** The first stated intention before any work. It is shown above the tasks, not as a step. */
    var opening: String? = null
        private set

    fun collect(input: PreviewTaskInput): List<PreviewSignal> {
        opening = null
        val introduced = input.timeline.any { it.progressId == PreviewNotes.OPENING_ID }
        val records = records(input)
        val events = records.values.distinctBy { it.id }
        val signals = ArrayList<PreviewSignal>(input.timeline.size + events.size)
        val placed = HashSet<String>()
        val slots = HashMap<String, Int>()
        val seenNotices = HashSet<String>()
        input.timeline.forEachIndexed { index, item ->
            when (item.type) {
                AssistantTimelineItemType.TOOL -> item.toolSequence?.let(records::get)?.takeIf { placed.add(it.id) }?.let { record ->
                    signals += step(record, input, delegated = item.delegatedTool)
                }
                AssistantTimelineItemType.THINKING -> signals += PreviewSignal.Thinking
                AssistantTimelineItemType.TEXT -> if (item.content.isNotEmpty()) signals += PreviewSignal.Answer
                AssistantTimelineItemType.NOTICE -> {
                    if (PreviewNotes.isNote(item.progressId)) return@forEachIndexed
                    if (ResearchAssignmentPreview.read(item) != null) return@forEachIndexed
                    if (!item.modelAuthored && !item.statusSummary && !input.stepNotices) return@forEachIndexed
                    val text = publicText(item) ?: return@forEachIndexed
                    val authored = item.modelAuthored || item.statusSummary
                    // Counters, and the start and result of one legacy operation, update a single step.
                    val slot = if ('\n' in text) {
                        null
                    } else {
                        GitHubProgressPresentation.liveKey(text) ?: if (authored) null else GitHubProgressPresentation.semanticActivityKey(text)
                    }
                    val key = when {
                        slot != null -> "slot:$slot"
                        item.progressId != null -> "notice:${item.progressId}"
                        else -> "text:" + GitHubProgressPresentation.lineKey(text)
                    }
                    if (slot == null && !seenNotices.add(key)) return@forEachIndexed
                    val signal = if (item.modelAuthored || item.statusSummary && slot == null) {
                        finding(text, key, item.modelAuthored, index, input)
                    } else {
                        notice(text, key, index, events.isNotEmpty(), input)
                    } ?: return@forEachIndexed
                    if (authored && slot == null && signal is PreviewSignal.Step && opening == null && !introduced && signals.none { it is PreviewSignal.Step }) {
                        opening = PreviewPrivacy.text(text, input.privateValues, input.privateChat)
                        return@forEachIndexed
                    }
                    val previous = slot?.let(slots::get)
                    if (previous != null) {
                        // The step keeps the place where it started and shows the latest measured value.
                        signals[previous] = signal
                    } else {
                        val position = signals.size
                        attachObservation(signals, signal, events.isNotEmpty())
                        if (slot != null && signals.size > position) slots[slot] = position
                    }
                }
                AssistantTimelineItemType.LEGACY_ORDER -> Unit
            }
        }
        // Events can be recorded before their timeline marker, or belong to an older message without one.
        events.filter { it.id !in placed }.forEach { signals += step(it, input, delegated = false) }
        trim()
        return signals
    }

    private data class Record(val id: String, val event: ToolEvent)

    /**
     * Every saved sequence number with the record that now stands for it. A replay or reconnect repeats
     * a call and the newest record wins. A settled call whose identifier is used again for other work,
     * or at another time, is a separate attempt.
     */
    private fun records(input: PreviewTaskInput): Map<Int, Record> {
        // Another queued request, revision or worker never contributes steps to this run.
        val owned = input.toolEvents.filter { it.runId == input.runId }.ifEmpty { input.toolEvents }
        val latest = LinkedHashMap<String, Record>()
        val identities = LinkedHashMap<Int, String>()
        val current = HashMap<String, String>()
        owned.sortedBy { it.sequence }.forEach { event ->
            val call = event.callId.ifBlank { event.eventId }
            val earlier = current[call]?.let(latest::get)
            val id = if (earlier == null) {
                call
            } else if (repeats(earlier.event, event)) {
                earlier.id
            } else {
                "$call#${event.sequence}"
            }
            current[call] = id
            latest[id] = Record(id, event)
            identities[event.sequence] = id
        }
        return identities.mapValues { latest.getValue(it.value) }
    }

    private fun repeats(earlier: ToolEvent, later: ToolEvent): Boolean {
        val open = earlier.status == ToolEventStatus.PENDING || earlier.status == ToolEventStatus.RUNNING || earlier.status == ToolEventStatus.WAITING_FOR_USER
        if (open) return true
        return earlier.toolName == later.toolName &&
            earlier.arguments == later.arguments &&
            (earlier.startedAt == null || later.startedAt == null || earlier.startedAt == later.startedAt)
    }

    private fun step(record: Record, input: PreviewTaskInput, delegated: Boolean): PreviewSignal.Step {
        val event = record.event
        return steps.getOrPut(ToolKey(event.eventId, event.status, event.isError, event.completedAt, input.active)) {
            val arguments = event.arguments.takeIf { it.length <= MAX_ARGUMENTS }
                ?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
            val operation = PreviewOperationResolver.tool(event.toolName, arguments)
            val state = state(event, input.active)
            val target = target(event.toolName, arguments)
            val label = label(event.toolName, operation, arguments, target)
            PreviewSignal.Step(
                MiniPreviewActivity(
                    id = "tool:${record.id}",
                    eventId = event.eventId,
                    text = PreviewPrivacy.text(label, input.privateValues, input.privateChat) ?: operation.active,
                    operation = operation,
                    state = state,
                    sequence = event.sequence,
                    startedAt = event.startedAt,
                    completedAt = event.completedAt,
                    detail = if (state == PreviewTaskState.FAILED) failure(event) else null,
                    toolName = event.toolName,
                    agent = if (delegated) "Delegated model" else null
                ),
                // Without a visible target only identical arguments are the same work.
                work = target.ifBlank { event.arguments.hashCode().toString(16) },
                connection = event.connectionUidSnapshot
            )
        }
    }

    private fun state(event: ToolEvent, active: Boolean): PreviewTaskState = when {
        ToolResultCheckpoint.waitingForUserChoice(event) || event.status == ToolEventStatus.WAITING_FOR_USER -> PreviewTaskState.PAUSED
        event.error == ToolEventError.INTERRUPTED_APP_STOPPED -> PreviewTaskState.INTERRUPTED
        event.status == ToolEventStatus.CANCELED -> PreviewTaskState.CANCELLED
        event.isError || event.status == ToolEventStatus.FAILED -> PreviewTaskState.FAILED
        event.status == ToolEventStatus.COMPLETED -> PreviewTaskState.COMPLETED
        // A saved running step without a running task has stopped. It did not complete.
        !active -> PreviewTaskState.INTERRUPTED
        event.status == ToolEventStatus.PENDING -> PreviewTaskState.PENDING
        event.status == ToolEventStatus.RUNNING -> PreviewTaskState.ACTIVE
        else -> PreviewTaskState.INTERRUPTED
    }

    private fun label(name: String, operation: PreviewOperation, arguments: JsonObject?, target: String): String {
        val family = name.githubOperationFamily()
        if (family.startsWith("github_") && operation != PreviewOperation.TOOL_USE) return GitHubChatProgress.operationSummary(name, arguments)
        if (operation == PreviewOperation.TOOL_USE) return "Using ${readableName(name)}"
        return if (target.isBlank()) operation.active else "${operation.active} · $target"
    }

    /** Only a web host is shown for ordinary tools. Queries, file names and recipients can be personal. */
    private fun target(name: String, arguments: JsonObject?): String {
        if (name.githubOperationFamily().startsWith("github_")) {
            return GitHubChatProgress.operationSummary(name, arguments).substringAfter(" · ", "")
        }
        val url = (arguments?.get("url") as? JsonPrimitive)?.contentOrNull?.take(2048) ?: return ""
        return runCatching { URI(url).host }.getOrNull().orEmpty().removePrefix("www.").take(60)
    }

    private fun readableName(name: String): String {
        val leaf = name.substringAfterLast("__").ifBlank { name }
        return leaf.replace(Regex("([a-z])([A-Z])"), "$1 $2").replace(Regex("[_:./-]+"), " ").trim().take(60).ifBlank { "a tool" }
    }

    private fun failure(event: ToolEvent): String {
        val code = (ToolResultCheckpoint.execution(event)?.get("error_code") as? JsonPrimitive)?.contentOrNull
            ?: event.error?.takeIf { it.matches(errorCode) }
        return PreviewFailureText.explain(code)
    }

    private fun publicText(item: AssistantTimelineItem): String? {
        val visible = item.progressCheckpoint &&
            item.content.isNotBlank() &&
            item.delegationInvocationId == null &&
            item.delegationProfile == null &&
            !item.delegatedTool &&
            !item.delegationRemote &&
            item.runError == null &&
            item.profileFailure == null &&
            item.taskVerificationFailure == null &&
            item.toolSequence == null &&
            item.toolMetrics == null &&
            item.recalledFacts.isEmpty() &&
            item.personalData.isEmpty()
        if (!visible) return null
        val text = (if (item.modelAuthored) AnswerProjection.text(item.content) else item.content).trim()
        return text.takeUnless {
            it.isBlank() ||
                it.startsWith("Context", ignoreCase = true) &&
                it.contains(':') &&
                it.substringBefore(':').lowercase(Locale.ROOT) in setOf("context", "context estimate") ||
                it.startsWith("[telemetry]", ignoreCase = true) ||
                GitHubProgressPresentation.isPresentationChrome(it)
        }
    }

    private fun finding(text: String, key: String, modelAuthored: Boolean, index: Int, input: PreviewTaskInput): PreviewSignal? {
        val identity = "$key|$modelAuthored|${input.privateChat}|${input.privateValues.hashCode()}|$text"
        findings[identity]?.let { return it }
        if (GitHubProgressPresentation.isGenericProgress(text) || GitHubProgressPresentation.isEmptySummary(text)) return null
        val visible = PreviewPrivacy.text(text, input.privateValues, input.privateChat) ?: return null
        val opening = PreviewSummaryEngine.isOpening(visible) || GitHubProgressPresentation.isLegacyIntroduction(text)
        val activity = MiniPreviewActivity(
            id = key,
            eventId = key,
            text = PreviewSummaryEngine.firstSentence(visible).ifBlank { PreviewOperation.ORGANIZING.active },
            operation = if (opening) PreviewOperation.PLANNING else PreviewOperation.ORGANIZING,
            state = PreviewTaskState.COMPLETED,
            sequence = index,
            detail = visible.takeUnless { opening },
            finding = !opening,
            modelAuthored = modelAuthored
        )
        // A stated intention is a planning step. Only an observation can end a task or feed a summary.
        val signal = if (opening) PreviewSignal.Step(activity, work = "", connection = null) else PreviewSignal.Finding(activity)
        return signal.also { findings[identity] = it }
    }

    /** An app notice is a step only when it reports something no tool event already records. */
    private fun notice(text: String, key: String, index: Int, toolsRecorded: Boolean, input: PreviewTaskInput): PreviewSignal.Step? {
        // Tool counts repeat what the timeline already lists one by one.
        if (GitHubProgressPresentation.isTransientActivity(text) || policyNotice.containsMatchIn(text) || toolCounter.containsMatchIn(text)) return null
        if (GitHubProgressPresentation.isGenericProgress(text)) return null
        val (visible, operation) = notices.getOrPut("${input.privateChat}|${input.privateValues.hashCode()}|$text") {
            val shown = PreviewPrivacy.text(GitHubProgressPresentation.legacyNarrative(text), input.privateValues, input.privateChat) ?: return null
            Notice(shown, PreviewOperationResolver.text(shown))
        }
        val signal = PreviewSignal.Step(
            MiniPreviewActivity(key, key, visible, operation, PreviewTaskState.COMPLETED, index),
            work = visible.substringAfter(" · ", ""),
            connection = null
        )
        return signal.takeIf { !toolsRecorded || operation.supporting || GitHubProgressPresentation.liveKey(text) != null || !receiptOnly.containsMatchIn(visible) }
    }

    /** A public observation about a recorded call explains that step. It is not another step. */
    private fun attachObservation(signals: MutableList<PreviewSignal>, signal: PreviewSignal, toolsRecorded: Boolean) {
        val notice = signal as? PreviewSignal.Step
        // An unrecognized statement resolves to THINKING. It still belongs to the call it follows.
        val explains = notice != null &&
            notice.activity.toolName == null &&
            (!notice.activity.operation.supporting || notice.activity.operation == PreviewOperation.THINKING) &&
            GitHubProgressPresentation.liveKey(notice.activity.text) == null
        val index = if (toolsRecorded && explains) {
            signals.indexOfLast { it is PreviewSignal.Step && it.activity.toolName != null }
        } else {
            -1
        }
        if (index < 0 || notice == null) {
            signals += signal
            return
        }
        val owner = signals[index] as PreviewSignal.Step
        val text = notice.activity.text
        val details = owner.activity.detail?.lines().orEmpty()
        val news = GitHubProgressPresentation.lineKey(text)
        if (details.size >= MAX_DETAILS || (details + owner.activity.text).any { GitHubProgressPresentation.lineKey(it) == news }) return
        signals[index] = owner.copy(activity = owner.activity.copy(detail = (details + text).joinToString("\n")))
    }

    private fun trim() {
        while (steps.size > MAX_CACHE) steps.remove(steps.keys.first())
        while (findings.size > MAX_CACHE) findings.remove(findings.keys.first())
        while (notices.size > MAX_CACHE) notices.remove(notices.keys.first())
    }

    private companion object {
        const val MAX_ARGUMENTS = 64 * 1024
        const val MAX_CACHE = 8192
        const val MAX_DETAILS = 4
        val errorCode = Regex("[A-Z][A-Z0-9_]{3,63}")
        val toolCounter = Regex("^(?:operations?|tools?|steps?)\\s*:?\\s*\\d+\\s*/\\s*\\d+", RegexOption.IGNORE_CASE)
        val receiptOnly = Regex("(?i)\\b(?:result received|ready to (?:review|inspect)|retrieved for (?:review|inspection)|available for comparison|needs attention|reused from saved results|verification pending)\\b")

        // Accepted-policy and accounting notices are diagnostics, not work.
        val policyNotice = Regex("(?i)\\b(?:tool allowance|output cap|draft model checks|tool-result allowance)\\b|^Preparing the response and checking the available context")
    }
}
