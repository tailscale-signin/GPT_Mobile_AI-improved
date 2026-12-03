package dev.chungjungsoo.gptmobile.data.voice

import java.io.File

/** Portuguese Pocket graph and the Open Home Foundation's CC0 Tugão speaker. */
internal object PocketPortugal {
    const val VOICE = "tugao"
    const val REVISION = "d8f5915ed8bd94e1aa3dbd5a219360b3bb966190"
    private const val SOURCE = "https://huggingface.co/haex-space/pocket-tts-sherpa-onnx/resolve/$REVISION/pt/"
    private val assets = listOf(
        LocalVoiceAsset("decoder.int8.onnx", 22_684_077L, "691f89f074585c828914cecd5396e30e0e2a14dbfa4890bd1b5806d303daeb4e", listOf(SOURCE + "decoder.int8.onnx")),
        LocalVoiceAsset("encoder.onnx", 20_783_791L, "c19b6902d9bd2d75882a73c795a8bfc46163c3643290823e9467c95a613ab4b9", listOf(SOURCE + "encoder.onnx")),
        LocalVoiceAsset("lm_flow.int8.onnx", 9_962_530L, "53c50fc75f892687920c316513715bfbefbdb3b7642786e287c7971df53edb26", listOf(SOURCE + "lm_flow.int8.onnx")),
        LocalVoiceAsset("lm_main.int8.onnx", 76_341_079L, "119e5ce926cadc273508565143c86a7a9cd86450fa99cad6a37a79ba50f9db02", listOf(SOURCE + "lm_main.int8.onnx")),
        LocalVoiceAsset("text_conditioner.onnx", 16_388_384L, "0e046165bd63f24f9f1a0256bc2ba5f5ace1c9e26a51546ec218edea73834a3f", listOf(SOURCE + "text_conditioner.onnx")),
        LocalVoiceAsset("token_scores.json", 125_172L, "3f899883e9e9eed09baf8de39c545837f3c7be80d396b148743fbf38580c8192", listOf(SOURCE + "token_scores.json")),
        LocalVoiceAsset("vocab.json", 71_061L, "5e120081545989d27ec490445adca4547508b5db9e88cefcdc4779fddbce54bc", listOf(SOURCE + "vocab.json"))
    )
    val downloadBytes = assets.sumOf { it.bytes }

    fun store(root: File, source: () -> LocalVoiceAssetSource) =
        LocalVoiceModelStore(File(root, "pocket-portugal-$REVISION"), assets, revision = REVISION, sourceFactory = source)

    val profile = SpeechLanguage("pt-PT", "Olá. Esta é a voz que escolheste. Vamos conversar?", listOf(VOICE))

    // Pocket accepts writing, not IPA. Limit experimental readings to individual words.
    // Scope them to this playback so a replay retains its region and original written text.
    fun readings(profile: VoicePortugueseProfile): Map<String, String> {
        if (profile.region != VoicePortugueseRegion.AZORES || profile.island != VoiceAzoresIsland.SAO_MIGUEL || profile.accentStrength < .25f) return emptyMap()
        val light = mapOf("comer" to "comê", "passear" to "passeá")
        return if (profile.accentStrength < .75f) light else light + mapOf("falar" to "falá", "andar" to "andá", "cantar" to "cantá", "dedo" to "dédo")
    }
}
