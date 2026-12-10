package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FactCheck
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressPresentation
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressPresentation.PreviewKind
import java.util.Locale

@Composable
internal fun GitHubActivityPreview(raw: String, latest: Boolean, motion: State<Float>, search: GitHubSearchActivity? = null, animateEntry: Boolean = true, lineIdentity: Any = raw) {
    val incomingText = search?.label ?: remember(raw) { GitHubProgressPresentation.preview(raw) }
    if (incomingText.isBlank() || GitHubProgressPresentation.isPresentationChrome(incomingText)) return
    val activeTransition = rememberGitHubActivePreviewTransition(incomingText, active = latest, animate = animateEntry)
    val text = activeTransition.text.value
    val kind = remember(text) { GitHubProgressPresentation.previewKind(text) }
    val colors = MaterialTheme.colorScheme
    val previewColor = colors.onSurface.copy(alpha = 0.5f)
    val entryOpacity = rememberGitHubActivityEntry(animateEntry && !latest)
    val reportLayout = rememberGitHubTextLayout("preview" to lineIdentity, updatesAddLines = false, firstAppearanceAddsLines = animateEntry)
    Row(
        modifier = Modifier.fillMaxWidth().testTag("github_preview_row")
            .then(
                if (latest) {
                    Modifier.drawWithCache {
                        onDrawWithContent {
                            drawContent()
                            drawRect(githubProgressBrush(size.width, motion.value, previewColor.copy(alpha = 1f), colors.primary), blendMode = BlendMode.SrcIn)
                        }
                    }
                } else {
                    Modifier
                }
            )
            // Apply opacity after the panning gradient so text, icon, controls,
            // and the gradient rise and dip together during active updates.
            .graphicsLayer {
                alpha = if (latest) activeTransition.opacity.value else entryOpacity.value
                compositingStrategy = if (latest) CompositingStrategy.Offscreen else CompositingStrategy.Auto
            },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box {
            if (search != null) {
                GitHubSearchBrandStack(search)
            } else {
                Icon(
                    imageVector = kind.outlineIcon(),
                    contentDescription = null,
                    tint = previewColor,
                    modifier = Modifier.size(18.dp).testTag("github_preview_icon_${kind.name.lowercase(Locale.ROOT)}")
                )
            }
        }
        val counter = GitHubProgressPresentation.liveKey(text) != null
        // Counters update in their stable row, without replacing its accessibility node.
        GitHubActivityCrossfade(text, Modifier.weight(1f), animateChanges = !counter && !latest) { displayed, current ->
            Text(
                displayed,
                modifier = Modifier.fillMaxWidth().then(
                    if (current) {
                        Modifier.testTag(if (latest) "github_latest_preview" else "github_previous_preview")
                            // Rapid counters remain focus-readable without announcing every tick.
                            .semantics { if (latest && !counter) liveRegion = LiveRegionMode.Polite }
                    } else {
                        Modifier
                    }
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = if (latest) colors.onSurface.copy(alpha = 1f) else previewColor,
                maxLines = Int.MAX_VALUE,
                onTextLayout = { if (current) reportLayout(it) }
            )
        }
    }
}

private fun PreviewKind.outlineIcon(): ImageVector = when (this) {
    PreviewKind.WEB -> Icons.Outlined.Language
    PreviewKind.INSPECT -> Icons.Outlined.Search
    PreviewKind.EDIT -> Icons.Outlined.Edit
    PreviewKind.CHECKS -> Icons.Outlined.Science
    PreviewKind.BRANCH -> Icons.Outlined.AccountTree
    PreviewKind.WAIT -> Icons.Outlined.Schedule
    PreviewKind.ATTENTION -> Icons.Outlined.ErrorOutline
    PreviewKind.REVIEW -> Icons.Outlined.FactCheck
    PreviewKind.ACTIVITY -> Icons.Outlined.Settings
}
