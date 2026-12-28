package dev.chungjungsoo.gptmobile.presentation.ui.research

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** Colour supports the words beside it and never carries the meaning alone. */
internal enum class ResearchTone { GOOD, NEUTRAL, WARNING, ERROR }

@Composable
internal fun researchToneColor(tone: ResearchTone): Color = when (tone) {
    ResearchTone.GOOD -> MaterialTheme.colorScheme.primary
    ResearchTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
    ResearchTone.WARNING -> MaterialTheme.colorScheme.tertiary
    ResearchTone.ERROR -> MaterialTheme.colorScheme.error
}

@Composable
internal fun ResearchPill(text: String, tone: ResearchTone, modifier: Modifier = Modifier) {
    val color = researchToneColor(tone)
    Text(
        text,
        modifier.background(color.copy(alpha = 0.14f), CircleShape).padding(horizontal = 10.dp, vertical = 5.dp),
        color = color,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1
    )
}

/** Headline numbers in equal columns. Labels wrap at large font sizes instead of being cut. */
@Composable
internal fun ResearchFigures(figures: List<Pair<String, String>>, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().height(IntrinsicSize.Min).background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(18.dp)).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        figures.forEachIndexed { index, (value, label) ->
            if (index > 0) Box(Modifier.fillMaxHeight().padding(vertical = 4.dp).size(1.dp, 28.dp).background(MaterialTheme.colorScheme.outlineVariant))
            Column(Modifier.weight(1f).padding(horizontal = 6.dp).semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
        }
    }
}

/** One card. The outline keeps it visible in themes whose cards match the background. */
@Composable
internal fun ResearchPanel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        content = content
    )
}

internal data class ResearchCoverage(val read: Int, val partial: Int, val unread: Int) {
    val total get() = read + partial + unread
}

/** How much of the source list was actually read. The legend repeats every value as text. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ResearchCoverageBar(coverage: ResearchCoverage, modifier: Modifier = Modifier) {
    if (coverage.total == 0) return
    val colors = MaterialTheme.colorScheme
    val parts = listOf(
        Triple(coverage.read, "read", colors.primary),
        Triple(coverage.partial, "partly read", colors.primary.copy(alpha = 0.45f)),
        Triple(coverage.unread, "not read", colors.outlineVariant)
    ).filter { it.first > 0 }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            // A few read sources among many unread ones must stay visible.
            parts.forEach { (count, _, color) ->
                Box(Modifier.weight(maxOf(count.toFloat(), coverage.total * 0.03f)).fillMaxHeight().background(color))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            parts.forEach { (count, label, color) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(7.dp).background(color, CircleShape))
                    Text("$count $label", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
            }
        }
    }
}
