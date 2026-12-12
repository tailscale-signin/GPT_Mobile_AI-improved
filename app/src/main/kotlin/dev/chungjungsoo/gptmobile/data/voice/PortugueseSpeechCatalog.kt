package dev.chungjungsoo.gptmobile.data.voice

/** Publisher-designed European Portuguese voices; neither represents a reference-video speaker. */
internal object PortugueseSpeechCatalog {
    const val DEFAULT_VOICE = "portuguese-m1"
    const val FRONTEND_REVISION = "744e42406fd481fbe61f3b67bf8012a7d29cb57a"
    const val IMPLEMENTATION_ID = "tiny-voca-pt-pt-native-v1"
    const val ENHANCED_IMPLEMENTATION_ID = "tiny-voca-pt-pt-native-v2"
    const val PROSODY_REVISION = "punctuated-phrase-v1"
    const val ENHANCED_FEMALE = "portuguese-f07"
    const val ENHANCED_MALE = "portuguese-m02"

    enum class Model { LEGACY, ENHANCED }

    // The old identifiers keep their original speakers and saved installation. Each graph
    // has two speakers; catalogue order must never become a native speaker number.
    private val speakers = mapOf(
        "portuguese-f3" to (Model.LEGACY to 0),
        DEFAULT_VOICE to (Model.LEGACY to 1),
        ENHANCED_FEMALE to (Model.ENHANCED to 0),
        ENHANCED_MALE to (Model.ENHANCED to 1)
    )
    val VOICES = speakers.keys.toList()
    val choices = listOf(
        "portuguese-f3" to "Female · F3",
        DEFAULT_VOICE to "Male · M1",
        ENHANCED_FEMALE to "Female · F07 · Husky",
        ENHANCED_MALE to "Male · M02 · Deep"
    )
    val profile = SpeechLanguage("pt-PT", "Olá. Esta é a voz que escolheste. Podemos conversar em português.", VOICES)

    fun model(voiceId: String): Model = speaker(voiceId).first
    fun modelVoice(voiceId: String): Int = speaker(voiceId).second

    private fun speaker(voiceId: String): Pair<Model, Int> =
        requireNotNull(speakers[voiceId]) { "The selected European Portuguese voice is unavailable." }
}
