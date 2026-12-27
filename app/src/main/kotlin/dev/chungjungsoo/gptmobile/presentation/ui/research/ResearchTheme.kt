package dev.chungjungsoo.gptmobile.presentation.ui.research

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R

private val researchSans = FontFamily(Font(R.font.research_dm), Font(R.font.research_dm_bold, FontWeight.Bold))
private val researchTitle = FontFamily(Font(R.font.research_lora))
private val night = darkColorScheme(
    primary = Color(0xFFB4AFFF),
    onPrimary = Color(0xFF191535),
    primaryContainer = Color(0xFF29274A),
    onPrimaryContainer = Color(0xFFDAD7FF),
    secondary = Color(0xFF6BE0C5),
    secondaryContainer = Color(0xFF143238),
    onSecondaryContainer = Color(0xFF8DF3DA),
    tertiary = Color(0xFFFFCA84),
    background = Color(0xFF0C0E1C),
    onBackground = Color(0xFFF6F6FF),
    surface = Color(0xFF0C0E1C),
    onSurface = Color(0xFFF6F6FF),
    surfaceContainerLowest = Color(0xFF0C0E1C),
    surfaceContainerLow = Color(0xFF141628),
    surfaceContainer = Color(0xFF191C32),
    surfaceContainerHigh = Color(0xFF202338),
    surfaceContainerHighest = Color(0xFF292C47),
    surfaceVariant = Color(0xFF202338),
    onSurfaceVariant = Color(0xFFB6BDD7),
    outline = Color(0xFF787CA6),
    outlineVariant = Color(0xFF30354D)
)
private val day = lightColorScheme(
    primary = Color(0xFF5549C7),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFECE9FF),
    onPrimaryContainer = Color(0xFF4036AB),
    secondary = Color(0xFF006956),
    secondaryContainer = Color(0xFFDDF8F2),
    onSecondaryContainer = Color(0xFF005447),
    tertiary = Color(0xFF894A00),
    background = Color(0xFFF8F9FF),
    onBackground = Color(0xFF161933),
    surface = Color(0xFFF8F9FF),
    onSurface = Color(0xFF161933),
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFF0F1FC),
    surfaceContainerHighest = Color(0xFFE6E8F6),
    surfaceVariant = Color(0xFFECEEF8),
    onSurfaceVariant = Color(0xFF525C7F),
    outline = Color(0xFF74799C),
    outlineVariant = Color(0xFFD7DAEB)
)

/** Follow the user's app appearance, even when it differs from Android's system mode. */
@Composable
internal fun ResearchTheme(content: @Composable () -> Unit) {
    val base = MaterialTheme.typography
    val type = remember(base) {
        base.copy(
            headlineLarge = base.headlineLarge.copy(fontFamily = researchTitle, fontWeight = FontWeight.Normal),
            headlineMedium = base.headlineMedium.copy(fontFamily = researchTitle, fontWeight = FontWeight.Normal),
            headlineSmall = base.headlineSmall.copy(fontFamily = researchTitle, fontWeight = FontWeight.Normal),
            titleLarge = base.titleLarge.copy(fontFamily = researchSans),
            titleMedium = base.titleMedium.copy(fontFamily = researchSans, fontWeight = FontWeight.Bold),
            titleSmall = base.titleSmall.copy(fontFamily = researchSans, fontWeight = FontWeight.Bold),
            bodyLarge = base.bodyLarge.copy(fontFamily = researchSans),
            bodyMedium = base.bodyMedium.copy(fontFamily = researchSans),
            bodySmall = base.bodySmall.copy(fontFamily = researchSans),
            labelLarge = base.labelLarge.copy(fontFamily = researchSans, fontWeight = FontWeight.Bold),
            labelMedium = base.labelMedium.copy(fontFamily = researchSans),
            labelSmall = base.labelSmall.copy(fontFamily = researchSans)
        )
    }
    MaterialTheme(
        colorScheme = if (MaterialTheme.colorScheme.surface.luminance() < 0.45f) night else day,
        typography = type,
        content = content
    )
}

@Composable
internal fun ResearchAction(onClick: () -> Unit, enabled: Boolean, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    val brush = Brush.horizontalGradient(listOf(Color(0xFF5954DA), Color(0xFF7952E6)))
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = shape,
        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, contentColor = Color.White),
        modifier = modifier.fillMaxWidth().heightIn(min = 52.dp).then(if (enabled) Modifier.background(brush, shape) else Modifier),
        content = content
    )
}
