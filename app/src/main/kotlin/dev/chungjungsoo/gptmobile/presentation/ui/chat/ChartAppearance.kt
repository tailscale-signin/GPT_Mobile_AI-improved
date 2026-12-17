package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.animation.ValueAnimator
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import dev.chungjungsoo.gptmobile.data.model.VisualPreferences

@Composable
internal fun chartPreferences(): SharedPreferences {
    val context = LocalContext.current
    val store = remember(context) { VisualPreferences.store(context) }
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(store) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
        store.registerOnSharedPreferenceChangeListener(listener)
        onDispose { store.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    // Reading the revision subscribes the caller to preference changes.
    return remember(store, revision) { store }
}

internal object ChartAppearance {
    private val palettes = mapOf(
        "Vibrant" to listOf("60A5FA", "A78BFA", "34D399", "FBBF24", "FB7185", "22D3EE", "F472B6"),
        "Professional" to listOf("2563EB", "7C3AED", "059669", "B45309", "BE123C", "0E7490", "475569"),
        "Neon" to listOf("00D9FF", "C084FC", "4ADE80", "FACC15", "FF5CA8", "38BDF8", "FB923C"),
        "Pastel" to listOf("93C5FD", "C4B5FD", "6EE7B7", "FDE68A", "FDA4AF", "67E8F9", "F9A8D4"),
        "Monochrome" to listOf("CBD5E1", "94A3B8", "64748B", "E2E8F0", "475569", "A1A1AA", "71717A"),
        "Colourblind Accessible" to listOf("0072B2", "E69F00", "009E73", "CC79A7", "56B4E9", "D55E00", "F0E442"),
        "Adaptive" to listOf("60A5FA", "A78BFA", "34D399", "FBBF24", "FB7185", "22D3EE", "818CF8")
    )
    fun colors(theme: String, dark: Boolean): List<Color> {
        val palette = if (theme == "Adaptive" && !dark) {
            listOf("1D61B7", "7043BB", "087F5B", "9A5800", "B72D54", "087C92", "AB397D")
        } else {
            palettes[theme] ?: palettes.getValue("Adaptive")
        }
        return palette.map { Color(("FF" + it).toLong(16)) }
    }
    fun readable(color: Color, dark: Boolean): Color =
        if (dark && color.luminance() < 0.12f) {
            Color.White
        } else if (!dark && color.luminance() > 0.75f) {
            Color(0xFF334155)
        } else {
            color
        }

    fun animationsEnabled(store: SharedPreferences): Boolean =
        VisualPreferences.enabled(store, "animations") && ValueAnimator.areAnimatorsEnabled()
}
