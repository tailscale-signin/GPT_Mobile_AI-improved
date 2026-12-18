package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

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
    modifier: Modifier = Modifier
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Combined activity", style = MaterialTheme.typography.titleMedium)
        Text(
            if (synthesizing) {
                "The combined writer is organizing the available findings."
            } else {
                "Profiles are preparing their replies. Findings appear here as they arrive."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        profiles.forEach { profile ->
            key(profile.uid) {
                val content = profile.message?.content.orEmpty()
                val excerpt = remember(content, profile.status) {
                    if (profile.status == CombinedResponseStatus.FAILED) {
                        ""
                    } else {
                        val streaming = profile.status == CombinedResponseStatus.GENERATING
                        val bounded = if (streaming) content.takeLast(3500) else content.take(3500)
                        combinedPreviewExcerpt(
                            dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject.withoutMetadata(bounded),
                            streaming = streaming
                        )
                    }
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (profile.status == CombinedResponseStatus.GENERATING) {
                                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                            }
                            Text(profile.name, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                            Text(
                                when (profile.status) {
                                    CombinedResponseStatus.GENERATING -> "Writing"
                                    CombinedResponseStatus.PAUSED -> "Waiting"
                                    CombinedResponseStatus.COMPLETED -> "Reply ready"
                                    CombinedResponseStatus.FAILED -> "Couldn't respond"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        AnimatedVisibility(visible = excerpt.isNotBlank(), enter = fadeIn() + expandVertically()) {
                            Text(excerpt, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        }
                        if (excerpt.isBlank()) {
                            Text(
                                when (profile.status) {
                                    CombinedResponseStatus.FAILED -> "This profile could not provide a usable reply."
                                    CombinedResponseStatus.PAUSED -> "This profile is waiting before it can continue."
                                    CombinedResponseStatus.COMPLETED -> "Reply saved."
                                    CombinedResponseStatus.GENERATING -> "Waiting for the first finding…"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}
