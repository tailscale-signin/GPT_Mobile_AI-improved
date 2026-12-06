package dev.chungjungsoo.gptmobile.data.voice

/** Publisher-designed European Portuguese voices; neither represents a reference-video speaker. */
internal object PortugueseSpeechCatalog {
    const val DEFAULT_VOICE = "portuguese-m1"
    const val FRONTEND_REVISION = "744e42406fd481fbe61f3b67bf8012a7d29cb57a"
    const val IMPLEMENTATION_ID = "tiny-voca-pt-pt-native-v1"
    const val PROSODY_REVISION = "punctuated-phrase-v1"
    val VOICES = listOf("portuguese-f3", DEFAULT_VOICE)
    val choices = listOf("portuguese-f3" to "Female · F3", DEFAULT_VOICE to "Male · M1")
    val profile = SpeechLanguage("pt-PT", "Olá. Esta é a voz que escolheste. Podemos conversar em português.", VOICES)

    fun modelVoice(voiceId: String): Int = VOICES.indexOf(voiceId).also {
        require(it >= 0) { "The selected European Portuguese voice is unavailable." }
    }
}
