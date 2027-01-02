package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Scope both explicit and inherited Material colors to the question, including its dialog. */
internal fun ColorScheme.questionColors(tint: ReplyTint): ColorScheme {
    val dark = surface.luminance() < .35f
    val pro = tint == ReplyTint.Pro
    val ink = when {
        pro -> if (dark) Color(0xFF66BEFF) else Color(0xFF005BCB)
        else -> if (dark) Color(0xFFFF83D4) else Color(0xFFC00069)
    }
    val panel = when {
        pro -> if (dark) Color(0xFF0D192C) else Color(0xFFF5F9FF)
        else -> if (dark) Color(0xFF201329) else Color(0xFFFFF6FD)
    }
    val highlight = ink.copy(alpha = if (dark) .15f else .08f).compositeOver(panel)
    return copy(
        primary = ink, onPrimary = panel, primaryContainer = highlight, onPrimaryContainer = ink,
        surface = panel, surfaceContainerLow = panel, surfaceContainerHigh = panel,
        onSurface = ink, onSurfaceVariant = ink, outline = ink, outlineVariant = ink.copy(alpha = .58f),
        surfaceTint = ink, error = ink, onError = panel
    )
}

@Composable
internal fun QuestionTheme(tint: ReplyTint?, content: @Composable () -> Unit) {
    val host = MaterialTheme.colorScheme
    val colors = remember(tint, host) { tint?.let { host.questionColors(it) } ?: host }
    CompositionLocalProvider(LocalReplyTint provides tint) {
        if (tint == null) {
            content()
        } else {
            MaterialTheme(colorScheme = colors) {
                CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content)
            }
        }
    }
}

@Composable
internal fun questionButtonColors() = if (LocalReplyTint.current == null) {
    ButtonDefaults.buttonColors()
} else {
    val colors = MaterialTheme.colorScheme
    ButtonDefaults.buttonColors(
        containerColor = colors.primaryContainer,
        contentColor = colors.primary,
        disabledContainerColor = colors.primary.copy(alpha = .045f),
        disabledContentColor = colors.primary.copy(alpha = .6f)
    )
}

/** Animate only the border draw pass. No timers per choice, remeasurement or moving text. */
@Composable
internal fun Modifier.questionOutline(radius: Dp, active: Boolean = true): Modifier {
    val tint = LocalReplyTint.current ?: return this
    val clock = rememberPreviewClock(live = active, visible = true, frameIntervalMillis = 32L)
    val pro = tint == ReplyTint.Pro
    val dark = MaterialTheme.colorScheme.surface.luminance() < .35f
    return drawWithCache {
        val corner = CornerRadius(radius.toPx())
        val edge = Stroke(1.6.dp.toPx())
        val inner = Stroke(4.dp.toPx())
        val outer = Stroke(9.dp.toPx())
        val span = size.width.coerceAtLeast(1f)
        val violet = if (dark) Color(0xFFA75CFF) else Color(0xFF8431DE)
        val brush = if (pro) {
            SolidColor(if (dark) Color(0xFF409DFF) else Color(0xFF126CEA))
        } else {
            Brush.linearGradient(
                listOf(violet, Color(0xFF7752F8), Color(0xFFDA80FF), violet, Color(0xFF8055FD), violet),
                start = Offset.Zero,
                end = Offset(span, span * .36f),
                tileMode = TileMode.Repeated
            )
        }
        onDrawWithContent {
            drawContent()
            val time = clock.millis
            val pulse = if (clock.animated) proGlowStrength(time) else .55f
            // One whole diagonal shader period per cycle. Keep the geometry stationary.
            val x = if (pro) 0f else (time % 6800L) / 6800f * span
            val y = x * .36f
            translate(x, y) {
                val start = Offset(-x, -y)
                drawRoundRect(brush, start, size, corner, .045f + .055f * pulse, outer)
                drawRoundRect(brush, start, size, corner, .10f + .11f * pulse, inner)
                drawRoundRect(brush, start, size, corner, .78f + .22f * pulse, edge)
            }
        }
    }
}
