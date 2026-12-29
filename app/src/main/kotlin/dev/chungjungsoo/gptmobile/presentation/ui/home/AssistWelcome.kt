package dev.chungjungsoo.gptmobile.presentation.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.theme.contrastRatio

internal class AssistWelcomeCard(
    val key: String,
    val icon: ImageVector,
    val title: String,
    val subtitle: String,
    val action: String,
    val titleLines: Int = 1,
    val open: () -> Unit
)

@Composable
internal fun AssistWelcomeGreeting(greeting: AssistGreeting, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val muted = lerp(colors.background, colors.onBackground, .71f)
    Column(
        modifier.fillMaxWidth().testTag("assist_welcome_greeting"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)
    ) {
        Text(
            greeting.title,
            Modifier.semantics { heading() },
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Medium,
            color = colors.onBackground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            greeting.question,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            color = if (contrastRatio(muted, colors.background) >= 4.5) muted else colors.onBackground
        )
    }
}

/** The back of the stack is decorative. Only actual suggestions have text or actions. */
@Composable
internal fun AssistWelcomeStack(cards: List<AssistWelcomeCard>, modifier: Modifier = Modifier, enabled: Boolean = true) {
    if (cards.isEmpty()) return
    val pager = rememberPagerState { cards.size }
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(19.dp)
    val edge = BorderStroke(1.dp, colors.outlineVariant)
    val background = colors.surfaceContainerHigh.takeIf { contrastRatio(colors.onSurface, it) >= 4.5 } ?: colors.surface
    val subtitle = colors.onSurfaceVariant.takeIf { contrastRatio(it, background) >= 4.5 } ?: colors.onSurface
    val icon = colors.primary.takeIf { contrastRatio(it, background) >= 3.0 } ?: colors.onSurface
    val lines = if (LocalDensity.current.fontScale > 1.15f) 2 else 1
    Box(modifier.fillMaxWidth()) {
        if (cards.size > 1) {
            Box(
                Modifier.matchParentSize().padding(start = 10.dp, end = 10.dp, top = 14.dp)
                    .background(colors.surfaceContainer, shape).border(edge, shape)
            )
        }
        HorizontalPager(
            state = pager,
            key = { cards[it].key },
            modifier = Modifier.fillMaxWidth().padding(bottom = if (cards.size > 1) 7.dp else 0.dp).testTag("assist_welcome_stack"),
            pageSpacing = 12.dp,
            userScrollEnabled = enabled && cards.size > 1
        ) { page ->
            val card = cards[page]
            Surface(
                shape = shape,
                color = background,
                border = edge,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 62.dp)
                        .clickable(enabled = enabled, role = Role.Button, onClickLabel = card.action, onClick = card.open)
                        .semantics { if (cards.size > 1) stateDescription = "${page + 1} of ${cards.size}" }
                        .padding(horizontal = 15.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(card.icon, null, Modifier.size(28.dp), tint = icon)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(card.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.onSurface, maxLines = maxOf(card.titleLines, lines), overflow = TextOverflow.Ellipsis)
                        Text(card.subtitle, style = MaterialTheme.typography.bodySmall, color = subtitle, maxLines = lines, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
