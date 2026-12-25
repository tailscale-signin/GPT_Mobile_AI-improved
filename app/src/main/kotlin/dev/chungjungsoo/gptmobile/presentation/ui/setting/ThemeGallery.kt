package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.dto.SavedThemeProfile
import dev.chungjungsoo.gptmobile.data.model.DynamicTheme
import dev.chungjungsoo.gptmobile.data.model.ThemeMode
import dev.chungjungsoo.gptmobile.presentation.theme.resolveThemeColorScheme
import dev.chungjungsoo.gptmobile.presentation.ui.chat.composerColors
import dev.chungjungsoo.gptmobile.util.getThemeModeTitle

@Composable
internal fun ThemeProfileRow(profile: SavedThemeProfile, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val dark = profile.mode == ThemeMode.DARK || (profile.mode == ThemeMode.SYSTEM && isSystemInDarkTheme())
    val scheme = remember(profile, dark) { resolveThemeColorScheme(DynamicTheme.OFF, dark, null, profile.palette) }
    val shape = RoundedCornerShape(18.dp)
    val stroke by animateColorAsState(
        if (selected) scheme.primary else MaterialTheme.colorScheme.outlineVariant,
        animationSpec = tween(180),
        label = "Theme selection"
    )
    Column(
        modifier
            .clip(shape)
            .background(scheme.background)
            .border(if (selected) 2.dp else 1.dp, stroke, shape)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val mode = getThemeModeTitle(profile.mode)
            Text(
                profile.name,
                Modifier.weight(1f).clearAndSetSemantics { contentDescription = "${profile.name}, $mode" },
                color = scheme.onBackground,
                style = MaterialTheme.typography.titleSmall
            )
            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                if (selected) {
                    Icon(
                        Icons.Rounded.Check,
                        contentDescription = null,
                        modifier = Modifier.background(scheme.primary, CircleShape).padding(2.dp),
                        tint = scheme.onPrimary
                    )
                } else {
                    Box(Modifier.size(10.dp).background(scheme.primary, CircleShape))
                }
            }
        }
        // Decorative chat miniatures share the preview colours and have no placeholder text to read aloud.
        Canvas(Modifier.fillMaxWidth().height(64.dp)) {
            val radius = CornerRadius(10.dp.toPx())
            val width = size.width
            val height = size.height
            fun line(x: Float, y: Float, length: Float, color: Color) {
                drawRoundRect(color, Offset(width * x, height * y), Size(width * length, 4.dp.toPx()), radius)
            }
            drawRoundRect(scheme.primaryContainer, Offset(width * 0.34f, 0f), Size(width * 0.66f, height * 0.36f), radius)
            line(0.44f, 0.15f, 0.46f, scheme.onPrimaryContainer.copy(alpha = 0.8f))
            drawCircle(scheme.secondary, 5.dp.toPx(), Offset(width * 0.055f, height * 0.61f))
            line(0.16f, 0.58f, 0.78f, scheme.onBackground.copy(alpha = 0.84f))
            line(0.16f, 0.74f, 0.62f, scheme.onSurfaceVariant)
            line(0.16f, 0.9f, 0.35f, scheme.primary)
        }
    }
}

@Composable
internal fun AppearancePreview(scheme: ColorScheme) {
    Crossfade(targetState = scheme, animationSpec = tween(180), label = "Chat preview") { colors ->
        val composer = remember(colors) { composerColors(colors) }
        Surface(color = colors.background, shape = RoundedCornerShape(22.dp), border = BorderStroke(1.dp, colors.outlineVariant)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    modifier = Modifier.align(Alignment.End),
                    shape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp),
                    color = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer
                ) {
                    Text(
                        stringResource(R.string.nexus_themes_sample_prompt),
                        Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.labelLarge, color = colors.secondary)
                Text(stringResource(R.string.nexus_themes_sample_answer), style = MaterialTheme.typography.bodyMedium, color = colors.onBackground)
                Row(
                    Modifier.fillMaxWidth().background(composer.surface, CircleShape)
                        .border(1.dp, composer.outline, CircleShape).padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.nexus_themes_sample_input),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = composer.placeholder
                    )
                    Icon(
                        Icons.Rounded.ArrowUpward,
                        contentDescription = null,
                        tint = composer.onButton,
                        modifier = Modifier.size(28.dp).background(composer.button, CircleShape).padding(5.dp)
                    )
                }
            }
        }
    }
}
