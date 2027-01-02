package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort

@Composable
internal fun IntelligenceSliderLabels(
    effort: IntelligenceEffort,
    surface: Color,
    enabled: Boolean,
    motionEnabled: Boolean,
    tagPrefix: String,
    onSelect: (IntelligenceEffort) -> Unit,
    compact: Boolean = false
) {
    val levels = IntelligenceEffort.availableLevels(LocalUltraEnabled.current)
    val dark = surface.luminance() < 0.35f
    Row(Modifier.fillMaxWidth()) {
        levels.forEach { level ->
            val active = level == effort
            val target = remember(surface, active, level) {
                val color = when {
                    !active -> if (dark) Color(0xFF91909E) else Color(0xFF555563)
                    level == IntelligenceEffort.PRO -> proSliderColor(surface)
                    level == IntelligenceEffort.ULTRA -> ultraPurple(surface)
                    else -> if (dark) Color(0xFF75DCFF) else Color(0xFF00436A)
                }
                composerContrast(color, surface, 4.5f)
            }
            val tint by animateColorAsState(target, tween(if (motionEnabled) 320 else 0), label = "Intelligence stop")
            val ink = if (level.isProOrUltra) effortInk(level, surface) else null
            Text(
                level.sliderTitle(),
                Modifier.weight(1f).effortTwinkles(active && level == IntelligenceEffort.ULTRA, motionEnabled && enabled).semantics { selected = active }
                    .effortShimmer(level, surface, active && enabled && motionEnabled)
                    .clickable(enabled = enabled) { if (enabled && !active) onSelect(level) }
                    .testTag(tagPrefix + level.name.lowercase())
                    .padding(top = if (compact) 3.dp else 4.dp),
                color = if (ink == null) tint else Color.Unspecified,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                style = if (ink != null) {
                    MaterialTheme.typography.labelSmall.copy(brush = ink, fontSize = if (compact) 10.sp else MaterialTheme.typography.labelSmall.fontSize)
                } else if (compact) {
                    MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 11.sp)
                } else {
                    MaterialTheme.typography.labelSmall
                },
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
