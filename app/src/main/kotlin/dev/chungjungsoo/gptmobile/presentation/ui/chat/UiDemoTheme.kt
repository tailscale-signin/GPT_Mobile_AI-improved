package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/** Keep the question preview in sync with the interactive result, including the current app theme. */
internal fun uiDemoColorScheme(theme: String, host: ColorScheme): ColorScheme = when (theme) {
    "paper" -> lightColorScheme(primary = Color(0xFFAA3812), surface = Color(0xFFF1EEE6))
    "ink" -> darkColorScheme(primary = Color(0xFFD1F893), surface = Color(0xFF15141B))
    "amber" -> darkColorScheme(primary = Color(0xFFFFBD82), surface = Color(0xFF181A1E))
    "lilac" -> darkColorScheme(primary = Color(0xFFC7ADFF), surface = Color(0xFF191628))
    else -> host
}
