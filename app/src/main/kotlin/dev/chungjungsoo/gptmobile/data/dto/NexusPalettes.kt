package dev.chungjungsoo.gptmobile.data.dto

import dev.chungjungsoo.gptmobile.data.model.ThemeMode

/** IDs are persisted in backups. They must survive renaming or reordering the samples. */
object NexusPalettes {
    private fun preset(
        id: String,
        name: String,
        accent: Long,
        highlight: Long,
        canvas: Long,
        card: Long,
        mode: ThemeMode = ThemeMode.DARK
    ) = SavedThemeProfile(name, CustomThemePalette(accent, highlight, canvas, card), mode, "nexus:$id")

    val dark = listOf(
        preset("tide", "Tide", 0xFF8EE8DD, 0xFF8EE8DD, 0xFF040A0E, 0xFF040A0E),
        preset("orbit", "Orbit", 0xFF9DBEFF, 0xFF84DFCE, 0xFF0D1019, 0xFF181E2C),
        preset("eclipse", "Eclipse", 0xFFF2F4F8, 0xFFA6C5E8, 0xFF000000, 0xFF121315),
        preset("aurora", "Aurora", 0xFF6DE6BF, 0xFFC5B6FF, 0xFF061615, 0xFF102724),
        preset("nebula", "Nebula", 0xFFC6A8FF, 0xFFFFA7BF, 0xFF140F21, 0xFF251D35),
        preset("lagoon", "Lagoon", 0xFF69D8FF, 0xFF8EE8DD, 0xFF051620, 0xFF102939),
        preset("redwood", "Redwood", 0xFFFFCF9B, 0xFFB0D9AB, 0xFF1C130F, 0xFF2E201A),
        preset("cinder", "Cinder", 0xFFFF998B, 0xFFFFCA7B, 0xFF1B0F10, 0xFF301B1D),
        preset("berry", "Berry", 0xFFFFA3CE, 0xFFD5B5FF, 0xFF1E0D1B, 0xFF30182D),
        preset("lichen", "Lichen", 0xFFC1E684, 0xFF8BD9C5, 0xFF10160F, 0xFF20291A),
        preset("steel", "Steel", 0xFFCAD2DD, 0xFFA8B9FC, 0xFF14161A, 0xFF22262D),
        preset("ultraviolet", "Ultraviolet", 0xFFB2ADFF, 0xFF79E3FF, 0xFF0C0C22, 0xFF191B3B),
        preset("horizon", "Horizon", 0xFFFFBD79, 0xFF8DC9FF, 0xFF10171C, 0xFF1E2A32)
    )

    val light = listOf(
        preset("snow", "Snow", 0xFF244DB0, 0xFF006151, 0xFFFFFFFF, 0xFFF1F4FA, ThemeMode.LIGHT),
        preset("linen", "Linen", 0xFF793D24, 0xFF545C27, 0xFFFFFBF3, 0xFFF5EEE0, ThemeMode.LIGHT),
        preset("mist", "Mist", 0xFF005471, 0xFF384D88, 0xFFF5FBFF, 0xFFE8F2F9, ThemeMode.LIGHT),
        preset("petal", "Petal", 0xFF8B2457, 0xFF653782, 0xFFFFF8FA, 0xFFFCEBF0, ThemeMode.LIGHT),
        preset("sage", "Sage", 0xFF00583D, 0xFF34596C, 0xFFF8FCF8, 0xFFE9F2EB, ThemeMode.LIGHT),
        preset("cloud", "Cloud", 0xFF563797, 0xFF80375F, 0xFFFBFAFF, 0xFFF0EDFA, ThemeMode.LIGHT)
    )

    val profiles = dark + light

    fun defaultFor(isDark: Boolean): SavedThemeProfile = if (isDark) dark.first() else light.first()
}
