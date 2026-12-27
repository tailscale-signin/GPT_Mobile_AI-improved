package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.conversation.AnswerProjection
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.authorshipOrigin
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.diagnostics.redactChatDebugData
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechText
import kotlinx.serialization.json.JsonPrimitive

/** Select presentation only from the current reply. No generated words can grant a retry. */
internal object ResponseStatusPolicy {
    data class Setup(val title: String, val guidance: String)

    fun setup(category: String?): Setup? = when (category) {
        "REPOSITORY_TARGET_REQUIRED", "REPOSITORY_TARGET_UNVERIFIED", "GITHUB_REPOSITORY_UNAVAILABLE", "GITHUB_REPOSITORY_TARGET_AMBIGUOUS", "GITHUB_REPOSITORY_TARGET_REQUIRED" ->
            Setup("Check GitHub access", "Check the tools enabled for this profile and chat. Select the intended account and repository before starting another request.")
        "GITHUB_REF_UNAVAILABLE" ->
            Setup("Check the GitHub revision", "Refresh the selected branch or commit and confirm it belongs to this repository.")
        "REQUIRED_TOOL_EXECUTOR_UNAVAILABLE" ->
            Setup("Tool unavailable", "The profile has no active executor for this operation. Check its connection and load the chosen delegate model if the profile needs one.")
        "REQUIRED_TOOL_SCHEMA_UNAVAILABLE", "REQUIRED_TOOL_CAPABILITY_UNAVAILABLE", "GITHUB_TOOL_CONTRACT_UNSUPPORTED" ->
            Setup("Required tool missing", "Check this profile’s enabled tools and refresh the catalog on the selected connection.")
        "REQUIRED_TOOL_AUTHORIZATION_REQUIRED", "REQUIRED_TOOL_AMBIGUOUS_CONFIGURATION" ->
            Setup("Tool setup required", "Choose the intended connection and review its permissions for this profile.")
        else -> null
    }

    /** A paused job is already owned. The status action may look it up, never start another generation. */
    fun paused(status: String?) = when (status) {
        AgentRunStatus.WAITING_PROVIDER_LIMIT, AgentRunStatus.WAITING_MEMORY, AgentRunStatus.WAITING_REMOTE_JOB, AgentRunStatus.WAITING_FOR_APPROVAL -> true
        else -> false
    }

    fun hasQueuedJob(run: AgentRun) = run.status == AgentRunStatus.WAITING_REMOTE_JOB ||
        run.terminalError?.contains("QUEUE_JOB_PENDING") == true

    /** Some restored replies only have chronological text. Legacy order renders the aggregate instead. */
    fun hasTimelineAnswer(parts: List<AssistantTimelineItem>): Boolean =
        parts.none { it.type == AssistantTimelineItemType.LEGACY_ORDER } &&
            parts.any { part -> permitsHighlight(part) && AnswerProjection.hasAnswer(part.content) }

    /** A saved aggregate may repeat only control text. Legacy replies render the aggregate directly. */
    fun permitsAggregateHighlight(parts: List<AssistantTimelineItem>): Boolean =
        parts.none { it.type == AssistantTimelineItemType.TEXT && !permitsHighlight(it) } ||
            parts.any { it.type == AssistantTimelineItemType.LEGACY_ORDER } ||
            hasTimelineAnswer(parts)

    /** A progress entry can share a timeline with an answer without being part of that answer. */
    fun permitsHighlight(part: AssistantTimelineItem): Boolean =
        part.type == AssistantTimelineItemType.TEXT &&
            !part.delegatedTool &&
            !part.progressCheckpoint &&
            !part.statusSummary &&
            when (part.authorshipOrigin()) {
                OutputOrigin.SYSTEM_ERROR, OutputOrigin.PROGRESS_NOTICE -> false
                else -> true
            }

    /** Tags may span tool boundaries. Leave plain text in its original parts for saved offsets. */
    fun restoredMarkup(parts: List<AssistantTimelineItem>, voice: Boolean): String? {
        if (parts.none { permitsHighlight(it) && '<' in it.content }) return null
        val raw = parts.filter(::permitsHighlight).joinToString("") { it.content }
        val visible = if (voice) VoiceSpeechText.richDetails(raw) else VoiceSpeechText.withoutReasoning(raw)
        return visible.takeIf { it != raw }
    }

    /** Require byte-for-byte correspondence before treating an entire answer as a status.
     * A stale timeline or mixed answer must never hide the user's partial response.
     */
    fun statusOnly(text: String, timeline: List<AssistantTimelineItem>): Boolean {
        if (text.isBlank()) return false
        var offset = 0
        for (part in timeline) {
            if (part.type != AssistantTimelineItemType.TEXT || part.content.isEmpty()) continue
            if (part.authorshipOrigin() != OutputOrigin.SYSTEM_ERROR && part.authorshipOrigin() != OutputOrigin.PROGRESS_NOTICE) return false
            if (!text.startsWith(part.content, offset)) return false
            offset += part.content.length
        }
        return offset == text.length
    }

    /** A separate recovery panel or typed progress heading already owns that announcement. */
    fun emptyNotice(status: String?, last: Boolean, error: Boolean, recoveryPanel: Boolean): String? = when {
        recoveryPanel || paused(status) -> null
        status != null && status != AgentRunStatus.COMPLETED && (status in AgentRunStatus.terminal || status == AgentRunStatus.RUNNING || status == AgentRunStatus.QUEUED) -> null
        !last && status != AgentRunStatus.COMPLETED -> null
        error -> "The response failed before displayable content was returned."
        status == AgentRunStatus.COMPLETED -> "The run ended without a visible answer. Check the saved activity before sending another request."
        else -> "No answer is available for this turn. Check its activity for the last recorded step."
    }

    /** Failure text can contain credentials or private transport paths. Do not parse unbounded bodies on the UI thread. */
    fun failureDetail(raw: String, displayed: String): String? {
        if (raw == displayed) return null
        if (raw.length > 4096) return "Technical details are available in the saved activity."
        val clean = raw.trim()
        val shown = if (displayed.length <= 4096) displayed.trim() else null
        if (clean.isEmpty() || clean == shown) return null
        if (clean.startsWith("{") || clean.startsWith("[")) return "Technical details are available in the saved activity."
        val masked = (redactChatDebugData(JsonPrimitive(clean)) as JsonPrimitive).content
        return url.replace(masked, "[private address]").takeUnless { it == shown }
    }

    private val url = Regex("""(?i)\b(?:https?|wss?|content|file)://\S+""")
}
