package dev.chungjungsoo.gptmobile.presentation.ui.voice

internal enum class VoiceIntroductionPage {
    WELCOME,
    SETUP,
    PERSONALIZE,
    READY
}

/** Tutorial progress does not grant model readiness, microphone access or a new AI profile. */
internal data class VoiceIntroductionProgress(
    val page: VoiceIntroductionPage = VoiceIntroductionPage.WELCOME,
    val completed: Boolean = false
) {
    fun show(next: VoiceIntroductionPage): VoiceIntroductionProgress = copy(page = next)

    fun finish(): VoiceIntroductionProgress = VoiceIntroductionProgress(VoiceIntroductionPage.READY, completed = true)

    fun back(): VoiceIntroductionPage = when (page) {
        VoiceIntroductionPage.WELCOME -> VoiceIntroductionPage.WELCOME
        VoiceIntroductionPage.SETUP, VoiceIntroductionPage.PERSONALIZE -> if (completed) VoiceIntroductionPage.READY else VoiceIntroductionPage.WELCOME
        VoiceIntroductionPage.READY -> if (completed) VoiceIntroductionPage.READY else VoiceIntroductionPage.PERSONALIZE
    }

    companion object {
        /** Upgrade/restore of an existing voice setup does not introduce an unsolicited tutorial. */
        fun restore(saved: Map<String, *>, hasExistingSetup: Boolean): VoiceIntroductionProgress {
            val recorded = "voice_intro_page" in saved || "voice_intro_completed" in saved
            val completed = saved["voice_intro_completed"] as? Boolean ?: (!recorded && hasExistingSetup)
            val page = VoiceIntroductionPage.entries.firstOrNull { it.name == saved["voice_intro_page"] }
                ?: if (completed) VoiceIntroductionPage.READY else VoiceIntroductionPage.WELCOME
            return VoiceIntroductionProgress(
                if (completed && page == VoiceIntroductionPage.WELCOME) VoiceIntroductionPage.READY else page,
                completed
            )
        }
    }
}
