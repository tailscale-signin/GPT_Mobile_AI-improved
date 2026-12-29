package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** Colour belongs to an original row or series, never its screen position after sorting or filtering. */
internal enum class ChartPalette(val label: String, stops: List<Pair<Int, Int>>) {
    SPECTRUM(
        "Spectrum",
        listOf(
            0x38C6AE to 0x75F4D7,
            0x3989EF to 0x73C9FF,
            0x8C64EE to 0xC4A0FF,
            0xD750AE to 0xFF97D1,
            0xF5814E to 0xFFC07A,
            0xEB596C to 0xFF929B,
            0xE4A42C to 0xFFE186,
            0x86BD39 to 0xD2F584,
            0x26B789 to 0x7EE9A3,
            0x2CA5CF to 0x72E3FA
        )
    ),
    AURORA(
        "Aurora",
        listOf(
            0x29AD78 to 0x87EFAA,
            0x268BB7 to 0x66DDFD,
            0x7A73EE to 0xC0B6FF,
            0x1DB2A2 to 0x6BF4D9,
            0x5185EF to 0x92B2FF,
            0xB661ED to 0xECADFF,
            0x389AD4 to 0x79E3FF,
            0x5186AC to 0x9BDBED,
            0x7C5CDE to 0xA192FF,
            0x489B99 to 0x91F7D0
        )
    ),
    SUNSET(
        "Sunset",
        listOf(
            0xE8A12E to 0xFFE399,
            0xF27A36 to 0xFFBC7B,
            0xF0556B to 0xFFA0A3,
            0xCE4FA3 to 0xFF97DB,
            0x9E62E4 to 0xD9A9FF,
            0xE05F4F to 0xFFAD83,
            0xCE6E33 to 0xFFD597,
            0xDB65C1 to 0xF5ACCD,
            0x885FDE to 0xC0AAFF,
            0xD3932A to 0xFFE4A4
        )
    );

    private val darkStops = stops.map { (start, end) -> listOf(Color(start or 0xFF000000.toInt()), Color(end or 0xFF000000.toInt())) }
    private val lightStops = darkStops.map { colors -> listOf(colors.first().shade(.78f), colors.last().shade(.66f)) }

    fun colors(index: Int, dark: Boolean): List<Color> {
        val gradients = if (dark) darkStops else lightStops
        return gradients[Math.floorMod(index, gradients.size)]
    }

    companion object {
        fun from(name: String?): ChartPalette = entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: SPECTRUM
    }
}

private fun Color.shade(factor: Float): Color = Color(red * factor, green * factor, blue * factor)

internal val LocalChartPalette = staticCompositionLocalOf { ChartPalette.SPECTRUM }
