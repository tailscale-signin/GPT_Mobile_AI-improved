package dev.chungjungsoo.gptmobile.presentation.ui.main

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
import dev.chungjungsoo.gptmobile.presentation.theme.palette
import dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalUltraEnabled
import dev.chungjungsoo.gptmobile.presentation.ui.voice.voiceMotionEnabled

@Composable
internal fun AppPresentationSettings(model: MainViewModel, content: @Composable () -> Unit) {
    val flow = remember(model) { model.observePresentationSettings() }
    val settings by flow.collectAsStateWithLifecycle(initialValue = AppFeatureSettings())
    val current = MaterialTheme.colorScheme
    val palette = remember(settings.readingComfort.colors, current) { settings.readingComfort.colors.palette(current) }
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(palette.background.toArgb()))
        window.isNavigationBarContrastEnforced = false
        WindowCompat.getInsetsController(window, view).apply {
            val darkIcons = palette.background.luminance() > 0.179f
            isAppearanceLightStatusBars = darkIcons
            isAppearanceLightNavigationBars = darkIcons
        }
    }
    CompositionLocalProvider(
        LocalUltraEnabled provides settings.ultraIntelligenceEnabled,
        LocalReadingComfort provides settings.readingComfort,
        LocalReadingMotionEnabled provides voiceMotionEnabled()
    ) {
        MaterialTheme(colorScheme = palette, content = content)
    }
}
