package dev.chungjungsoo.gptmobile.data.voice

import java.io.File

internal object KokoroModelPack {
    const val DOWNLOAD_BYTES = 154_739_518L
    const val MODEL = "model.int8.onnx"
    const val MODEL_SHA256 = "75635ea3b85a32d00094dcdd61a258aba87c160f7c264c304a7b3ae9d734195e"
    const val VOICES = "voices.bin"
    const val TOKENS = "tokens.txt"
    const val US_LEXICON = "lexicon-us-en.txt"
    const val GB_LEXICON = "lexicon-gb-en.txt"

    // The publisher can replace release archives. Fetch only the six qualified files
    // from an immutable snapshot and keep the same on-device verification manifest.
    internal fun files(variant: KokoroModelVariant): List<LocalVoiceAsset> {
        fun file(name: String, bytes: Long, sha256: String) = LocalVoiceAsset(name, bytes, sha256, listOf("${variant.assetBaseUrl}/$name"))
        return listOf(
            file(variant.modelFile, variant.modelBytes, variant.modelSha256),
            file(VOICES, 28_200_960, "1c5a5b983d3d50d8586d437a51f3faa2da7919ce76a013c081e65671a3447c29"),
            file(TOKENS, 687, "6ebb6bb288f20f3ae8d004d3c2ca27697da27c037d75e81a60e2a6a663f95425"),
            file(US_LEXICON, 5_956_885, "7daaab53a181be9885b853a8582bf1838186317e5dadacbcef9c426d6fa0da14"),
            file(GB_LEXICON, 6_366_635, "c4cbb37316f62210dff52718a7afcaae24f50c032cc75ab47ae67b831d1049e7"),
            file("LICENSE", 11_358, "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30")
        )
    }

    fun store(
        voiceModelsDirectory: File,
        sourceFactory: () -> LocalVoiceAssetSource = { HttpsVoiceAssetSource() },
        variant: KokoroModelVariant = KokoroModelVariant.INT8
    ): LocalVoiceModelStore = LocalVoiceModelStore(
        File(voiceModelsDirectory, variant.revision),
        files(variant),
        revision = variant.archiveSha256,
        sourceFactory = sourceFactory
    )
}
