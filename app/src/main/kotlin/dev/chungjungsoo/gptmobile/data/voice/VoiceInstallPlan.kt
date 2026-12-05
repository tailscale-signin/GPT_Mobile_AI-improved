package dev.chungjungsoo.gptmobile.data.voice

import java.security.MessageDigest

/** A durable download captures exact catalog identities, independently of later UI selections. */
internal data class VoiceInstallPlan(
    val recognitionModel: VoiceRecognitionModel,
    val recognitionCompute: VoiceRecognitionCompute,
    val streamingEngine: MediaPipeSpeechEngine,
    val nativeVariant: KokoroModelVariant? = null,
    val forcedAlignment: Boolean = false,
    val portugal: Boolean = false
) {
    val recognition = requireNotNull(VoiceRecognitionModelCatalog.pack(recognitionModel, recognitionCompute)) {
        "The selected recognition processor has no verified model pack."
    }
    val streaming = MediaPipeSpeechCatalog.model(streamingEngine)

    init {
        require(streamingEngine in setOf(MediaPipeSpeechEngine.POCKET, MediaPipeSpeechEngine.POCKET_MULTILINGUAL))
        require(nativeVariant == null || recognitionModel == VoiceRecognitionModel.MOONSHINE_TINY && recognitionCompute == VoiceRecognitionCompute.CPU && streamingEngine == MediaPipeSpeechCatalog.DEFAULT_ENGINE)
        require(!forcedAlignment || nativeVariant == null)
        require(!portugal || streamingEngine == MediaPipeSpeechEngine.POCKET_MULTILINGUAL)
    }

    val downloadBytes: Long get() = recognition.downloadBytes + streaming.downloadBytes + (nativeVariant?.downloadBytes ?: 0) +
        (if (forcedAlignment) PocketForcedAlignmentModelStore.TOTAL_BYTES else 0) + (if (portugal) PocketPortugal.downloadBytes else 0)

    val packs: Set<String> = buildSet {
        add(
            when (recognitionModel) {
                VoiceRecognitionModel.NEMOTRON_3_5 -> "NEMOTRON"
                VoiceRecognitionModel.ZIPFORMER_EN, VoiceRecognitionModel.ZIPFORMER_FR -> "ZIPFORMER"
                else -> "MOONSHINE"
            }
        )
        add(if (streamingEngine == MediaPipeSpeechEngine.POCKET_MULTILINGUAL) "POCKET_MULTILINGUAL" else "POCKET")
        if (portugal) add("POCKET_PORTUGAL")
        if (nativeVariant != null) add("KOKORO")
        if (forcedAlignment) add("POCKET_FORCED_ALIGNMENT")
    }

    private val recognitionManifest = MessageDigest.getInstance("SHA-256").digest(
        (recognition.modelIdentity + "\n" + recognition.revision + "\n" + recognition.assets.sortedBy { it.name }.joinToString("\n") { "${it.name}:${it.bytes}:${it.sha256}" })
            .toByteArray(Charsets.UTF_8)
    ).joinToString("") { "%02x".format(it) }

    // Hashes bind a queued job to the catalog it accepted. An application update must
    // not silently replace its weights; a changed manifest requires an explicit retry.
    val identity: String = listOf(
        if (forcedAlignment) "2" else "1",
        recognitionModel.name,
        recognitionCompute.name,
        streamingEngine.name,
        nativeVariant?.name ?: "NONE",
        recognitionManifest,
        streaming.sha256,
        nativeVariant?.archiveSha256 ?: "NONE"
    ).let { fields ->
        if (!forcedAlignment) {
            fields
        } else {
            val manifest = MessageDigest.getInstance("SHA-256").digest(
                (
                    PocketForcedAlignmentModelStore.IMPLEMENTATION_ID + "\n" + PocketForcedAlignmentModelStore.MODEL_REVISION + "\n" +
                        PocketForcedAlignmentModelStore.MODEL_ASSETS.sortedBy { it.name }.joinToString("\n") { "${it.name}:${it.bytes}:${it.sha256}" }
                    )
                    .toByteArray(Charsets.UTF_8)
            ).joinToString("") { "%02x".format(it) }
            fields + listOf("POCKET_FORCED_ALIGNMENT", manifest)
        }
    }.let { fields -> if (portugal) fields + listOf("POCKET_PORTUGAL", PocketPortugal.REVISION) else fields }.joinToString("|")

    companion object {
        fun models(configuration: VoiceRecognitionConfiguration, engine: MediaPipeSpeechEngine, forcedAlignment: Boolean = false): VoiceInstallPlan =
            VoiceInstallPlan(configuration.model, configuration.compute, engine, forcedAlignment = forcedAlignment)

        fun legacy(variant: KokoroModelVariant): VoiceInstallPlan =
            VoiceInstallPlan(VoiceRecognitionModel.MOONSHINE_TINY, VoiceRecognitionCompute.CPU, MediaPipeSpeechCatalog.DEFAULT_ENGINE, variant)

        /** Present but malformed plans never fall back to the historical three-pack bundle. */
        fun restore(value: String?): VoiceInstallPlan? {
            if (value == null || value.length > 512) return null
            val saved = value.split('|')
            val portugal = saved.getOrNull(saved.lastIndex - 1) == "POCKET_PORTUGAL"
            val fields = if (portugal) saved.dropLast(2) else saved
            val forcedAlignment = when {
                fields.size == 8 && fields[0] == "1" -> false
                fields.size == 10 && fields[0] == "2" && fields[8] == "POCKET_FORCED_ALIGNMENT" -> true
                else -> return null
            }
            val model = VoiceRecognitionModel.entries.firstOrNull { it.name == fields[1] } ?: return null
            val compute = VoiceRecognitionCompute.entries.firstOrNull { it.name == fields[2] } ?: return null
            val engine = MediaPipeSpeechEngine.entries.firstOrNull { it.name == fields[3] } ?: return null
            val variant = if (fields[4] == "NONE") null else KokoroModelVariant.entries.firstOrNull { it.name == fields[4] } ?: return null
            return runCatching { VoiceInstallPlan(model, compute, engine, variant, forcedAlignment, portugal) }
                .getOrNull()?.takeIf { it.identity == value }
        }
    }
}
