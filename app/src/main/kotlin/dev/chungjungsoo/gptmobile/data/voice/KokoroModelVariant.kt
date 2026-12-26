package dev.chungjungsoo.gptmobile.data.voice

/** Different weight sets require separate installation, cache and comparison identities. */
internal enum class KokoroModelVariant(
    val displayName: String,
    val revision: String,
    val modelFile: String,
    val modelBytes: Long,
    val modelSha256: String,
    val downloadBytes: Long,
    val publisherCommit: String,
    // Existing "verified" markers and queued plans use the original release digest.
    // The six files are unchanged. Each download is checked against its own SHA-256.
    val archiveSha256: String
) {
    INT8(
        "Compact INT8",
        "kokoro-int8-multi-lang-v1_0",
        KokoroModelPack.MODEL,
        114_202_993L,
        KokoroModelPack.MODEL_SHA256,
        KokoroModelPack.DOWNLOAD_BYTES,
        "57adb37fc0e8d4bd430cfc1b8f8c2294945b9af2",
        "72c347230107ef8a31098ec4d468a605244beef5f1ed00db97efa13518800653"
    ),
    ORIGINAL_FP32(
        "Original FP32",
        "kokoro-multi-lang-v1_0",
        "model.onnx",
        325_560_556L,
        "b40f62b166ac8164b0627ef48a0b358eda0985e272fb03ef5252e7206305da11",
        366_097_081L,
        "f7b96bb6bef5c5da4d3aa4f4e0498fbbf62dc78b",
        "60703707bc05ccd48d60e1eb723f38b07d6e474795a0b6a588d7220400e0f7a4"
    );

    val assetBaseUrl: String get() = "https://huggingface.co/csukuangfj/$revision/resolve/$publisherCommit"
}
