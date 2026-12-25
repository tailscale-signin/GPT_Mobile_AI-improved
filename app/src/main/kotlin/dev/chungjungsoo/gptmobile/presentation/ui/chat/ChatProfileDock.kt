package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.ProfileColorIdentity

/** Fixed under the shared composer. Choosing a response never changes broadcast recipients. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatProfileDock(
    profileUids: List<String>,
    names: Map<String, String>,
    selectedUid: String?,
    pausedUids: Set<String>,
    generatingUids: Set<String>,
    combined: Boolean,
    combinedGenerating: Boolean,
    onSelect: (String?) -> Unit,
    onPause: ((String) -> Unit)?,
    failedUids: Set<String> = emptySet(),
    combinedFailed: Boolean = false,
    profileColorIdentities: Map<String, ProfileColorIdentity> = emptyMap(),
    responseLabels: Map<String, String> = emptyMap(),
    combinedLabel: String? = null,
    combinedWaiting: Boolean = false,
    combinedProfilesReady: Boolean = true,
    showStatus: Boolean = true,
    showContainer: Boolean = true,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = if (showContainer) colors.surfaceContainerLow else androidx.compose.ui.graphics.Color.Transparent,
        contentColor = colors.onSurface,
        shape = if (showContainer) RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp) else androidx.compose.ui.graphics.RectangleShape,
        border = if (showContainer) BorderStroke(1.dp, colors.primary.copy(alpha = 0.3f)) else null,
        modifier = modifier.fillMaxWidth().testTag("chat_profile_dock")
    ) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val visibleProfiles = if (combined && !combinedProfilesReady) emptyList() else profileUids
            val orderedProfiles = if (combined) {
                combinedProfileTabOrder(visibleProfiles, failedUids)
            } else {
                visibleProfiles
            }
            val entries = (if (combined) listOf<String?>(null) else emptyList()) + orderedProfiles
            entries.forEach { uid ->
                key(uid) {
                    val visibility = remember { MutableTransitionState(!combined) }
                    LaunchedEffect(visibility) { visibility.targetState = true }
                    AnimatedVisibility(
                        visibleState = visibility,
                        enter = fadeIn() + expandHorizontally(expandFrom = Alignment.Start)
                    ) {
                        val active = selectedUid == uid
                        val paused = uid != null && uid in pausedUids
                        val running = if (uid == null) combinedGenerating else uid in generatingUids
                        val failed = if (uid == null) combinedFailed else uid in failedUids
                        val label = if (uid == null) "Combined" else names[uid] ?: "AI"
                        val itemColor = if (failed && combined && uid != null) {
                            lerp(Color(0xFF303030), colors.surfaceContainerHighest, 0.25f)
                        } else if (failed) {
                            colors.errorContainer
                        } else if (active) {
                            colors.primaryContainer
                        } else {
                            colors.secondaryContainer
                        }
                        val labelColor = if (failed && combined && uid != null) {
                            Color(0xFFF1F1F1)
                        } else {
                            uid?.let(profileColorIdentities::get)?.let { ProfileAttributionPalette.foreground(it, itemColor) }
                        } ?: if (failed) {
                            colors.onErrorContainer
                        } else if (active) {
                            colors.onPrimaryContainer
                        } else {
                            colors.onSecondaryContainer
                        }
                        val status = if (failed && combined && uid != null) {
                            "Couldn't respond"
                        } else if (paused) {
                            "Paused"
                        } else if (running) {
                            "Responding"
                        } else if (uid == null && combinedWaiting) {
                            "Waiting"
                        } else if (failed) {
                            "Needs attention"
                        } else {
                            (if (uid == null) combinedLabel else responseLabels[uid]) ?: "Ready"
                        }
                        val borderColor = when {
                            failed && combined && uid != null -> colors.outline
                            active -> colors.primary
                            else -> colors.secondary.copy(alpha = 0.4f)
                        }
                        Surface(
                            color = itemColor,
                            contentColor = if (failed && combined && uid != null) {
                                Color(0xFFF1F1F1)
                            } else if (failed) {
                                colors.onErrorContainer
                            } else if (active) {
                                colors.onPrimaryContainer
                            } else {
                                colors.onSecondaryContainer
                            },
                            shape = RoundedCornerShape(18.dp),
                            border = BorderStroke(
                                if (active) 2.dp else 1.dp,
                                borderColor
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("dock_profile_" + (uid ?: "combined"))
                                .semantics {
                                    selected = active
                                    stateDescription = status
                                }
                                .combinedClickable(enabled = enabled, role = Role.Tab, onLongClickLabel = "Pause or resume profile", onClick = { onSelect(uid) }, onLongClick = uid?.takeIf { onPause != null }?.let { { onPause?.invoke(it) } })
                        ) {
                            Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (running) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = colors.primary)
                                Text(label.take(120), modifier = Modifier.widthIn(max = 160.dp), style = MaterialTheme.typography.labelLarge, color = labelColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (showStatus) Text(status, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}
