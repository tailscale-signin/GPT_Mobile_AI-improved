package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveTimeline
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressPresentation

internal fun combinedFailureHelp(category: String?, details: String?): String = when {
    category == "ENDPOINT_RETIRED" -> "This model is no longer available. Choose another model in the profile settings."
    category == "BILLING_UNAVAILABLE" -> "The provider could not use the current allowance. Check the provider account or choose another profile."
    category == "RATE_LIMIT" -> "The provider received too many requests. Wait before trying this profile again."
    category == "PRIVACY_CONFIGURATION" -> "No available provider matched this profile's privacy settings. Review the profile settings."
    category == "TOOL_UNAVAILABLE" -> "A tool needed by this profile was unavailable. Check the profile's tool settings."
    details?.contains("410") == true -> "This provider endpoint is no longer available. Update the profile's model or endpoint."
    details?.contains("timeout", ignoreCase = true) == true || details?.contains("timed out", ignoreCase = true) == true ->
        "The provider took too long to respond. You can try again."
    details?.contains("DNS", ignoreCase = true) == true -> "The app could not find the provider on the network. Check your connection."
    else -> "This profile could not finish its reply. Other profiles can still contribute to the combined answer."
}

@Composable
internal fun CombinedGenerationPreview(
    profiles: List<CombinedResponseProfile>,
    synthesizing: Boolean,
    toolEventsByRun: Map<String, List<ToolEvent>>,
    animate: Boolean,
    modifier: Modifier = Modifier
) {
    val motion = rememberGitHubProgressMotion(animate && profiles.any { it.status == CombinedResponseStatus.GENERATING })
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        profiles.forEach { profile ->
            val message = profile.message
            val runId = message?.effectiveRunId()
            key(profile.uid, runId) {
                val timeline = message?.effectiveTimeline().orEmpty()
                val events = runId?.let(toolEventsByRun::get).orEmpty()
                val active = profile.status == CombinedResponseStatus.GENERATING
                val checkpoint = remember(timeline) { universalChatLatestSummary(timeline) }
                val summary = remember(checkpoint, message?.content, profile.status) {
                    if (profile.status == CombinedResponseStatus.FAILED) {
                        null
                    } else {
                        checkpoint?.let(::publicCheckpointLine) ?: combinedPreviewExcerpt(
                            ConversationSubject.withoutMetadata(message?.effectiveContent().orEmpty()),
                            streaming = active
                        ).takeIf { it.isNotBlank() }
                    }
                }
                val activity = when (profile.status) {
                    CombinedResponseStatus.GENERATING -> remember(events, timeline, summary) {
                        generationActivityLabel(events, timeline).takeUnless { it == summary?.lineSequence()?.firstOrNull() } ?: "Working"
                    }
                    CombinedResponseStatus.PAUSED -> "Waiting"
                    CombinedResponseStatus.COMPLETED -> "Reply ready"
                    CombinedResponseStatus.FAILED -> "Couldn't respond"
                }
                val identity = "combined:${profile.uid}:$runId"
                GitHubActivityPreview(
                    raw = "${profile.name} · $activity",
                    latest = active,
                    motion = motion,
                    animateEntry = animate,
                    lineIdentity = "$identity:$activity"
                )
                if (summary != null) {
                    PublicActivitySummary(
                        text = remember(summary) { GitHubProgressPresentation.preview(summary) },
                        animateEntry = animate && active,
                        lineIdentity = "$identity:summary",
                        sourceOwned = checkpoint != null && !checkpoint.modelAuthored
                    )
                }
            }
        }
        if (synthesizing) {
            Text(
                "Combining replies",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
