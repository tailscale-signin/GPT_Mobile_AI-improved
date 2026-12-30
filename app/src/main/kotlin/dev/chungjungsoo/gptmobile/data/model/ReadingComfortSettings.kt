package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.Serializable

@Serializable
enum class ReadingTextSize(val label: String, val bodySp: Int, val lineSp: Int) {
    COMPACT("Compact", 15, 22),
    COMFORTABLE("Comfortable", 17, 26),
    RELAXED("Relaxed", 19, 30),
    LARGE("Large text", 22, 34)
}

@Serializable
enum class ReadingColors(val label: String) {
    THEME("App theme"),
    SOFT_DARK("Soft Dark"),
    AMOLED("AMOLED"),
    SOFT_LIGHT("Soft Light"),
    WARM_PAPER("Warm Paper"),
    HIGH_CONTRAST("High Contrast")
}

@Serializable
enum class ReadingMotion(val label: String, val toolbarMillis: Int) {
    FAST("Fast", 140),
    SMOOTH("Smooth", 220),
    EXPRESSIVE("Expressive", 750)
}

@Serializable
data class ReadingComfortSettings(
    val size: ReadingTextSize = ReadingTextSize.COMFORTABLE,
    val colors: ReadingColors = ReadingColors.THEME,
    val motion: ReadingMotion = ReadingMotion.SMOOTH,
    val lineHeightAdjustment: Int = 0,
    val paragraphGapDp: Int = 4,
    val limitLineWidth: Boolean = true,
    val followWhileGenerating: Boolean = true,
    val alwaysShowActions: Boolean = false,
    val pagedReader: Boolean = false,
    val reduceDecorativeEffects: Boolean = false,
    // Off by default: finishing a reply must not move the text away from the reader.
    val returnToPromptWhenDone: Boolean = false
)
