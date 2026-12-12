package dev.chungjungsoo.gptmobile.data.voice

/** Bind one installed caption pack to a resident speech engine; availability never mutates its key. */
internal class PocketCaptionConfiguration(
    private val legacyModels: PocketCaptionModelStore?,
    private val forcedModels: PocketForcedAlignmentModelStore?,
    private val forcedAdmission: ((Boolean) -> Boolean)?,
    requireForced: Boolean = false
) {
    private val forced = requireForced || forcedModels?.isReady() == true
    private val implementation = if (forced) PocketForcedCaptionAligner.IMPLEMENTATION_ID else PocketCaptionModelStore.IMPLEMENTATION_ID
    private val modelSha256 = if (forced) PocketForcedAlignmentModelStore.MODEL_SHA256 else PocketCaptionModelStore.MODEL_SHA256
    private val alignmentIdentity = when {
        forced && forcedModels != null ->
            "$implementation:${PocketForcedAlignmentModelStore.IMPLEMENTATION_ID}:$modelSha256:${PocketForcedAlignmentModelStore.TOKENS_SHA256}:admission=${forcedAdmission != null}"
        !forced && legacyModels != null -> "$implementation:$modelSha256"
        else -> "phrase-only"
    }
    val identity = "${PocketCaptionPolicy.IMPLEMENTATION_ID}:$alignmentIdentity"
    val hasAcousticWordTiming: Boolean
        get() = if (forced) forcedAdmission != null && forcedModels?.isReady() == true else legacyModels?.isReady() == true

    fun wrap(
        delegate: VoicePhraseEngine,
        onNativeCleanupFailed: (Any) -> Unit,
        sourceWordTiming: Boolean,
        phraseClock: Boolean
    ): PocketCaptionVoicePhraseEngine = PocketCaptionVoicePhraseEngine(
        delegate,
        { checkActive ->
            if (forced) {
                forcedModels?.let { PocketForcedCaptionAligner.open(it, checkActive, onNativeCleanupFailed, forcedAdmission) }
            } else {
                legacyModels?.let { PocketCaptionAligner.open(it, checkActive, onNativeCleanupFailed) }
            }
        },
        onNativeCleanupFailed,
        captionImplementationId = implementation,
        captionModelSha256 = modelSha256,
        sourceWordTiming = sourceWordTiming,
        // Every shared CTC consumer needs surrounding PCM; the SDK's estimated word
        // boundaries cannot be used as acoustic cuts, including in English.
        acousticContextFrames = if (forced) VOICE_PCM_SAMPLE_RATE / 4 else 0,
        maxPendingCaptionWindows = 1,
        phraseClock = phraseClock,
        openPrefixAlignment = forced
    )
}
