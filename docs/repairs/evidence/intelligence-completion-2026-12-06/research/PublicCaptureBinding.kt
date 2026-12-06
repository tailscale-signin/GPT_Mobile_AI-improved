package dev.chungjungsoo.gptmobile.data.research
/** Enables passage relevance only for an unchanged, explicitly projected public capture. */
internal fun ResearchSource.hasPublicCaptureProjection(): Boolean {
    if (!publicCapture || retrievalReceipt.isBlank() || passage.isBlank()) return false
    val binding = metadataProvenance.singleOrNull()?.takeIf { it.startsWith(PUBLIC_CAPTURE_PROJECTION_PREFIX) } ?: return false
    val bodyHash = researchHash(passage)
    return versionId == bodyHash &&
        fingerprint == bodyHash &&
        binding == publicCaptureProjectionBinding(url, retrievalReceipt, bodyHash)
}

private fun publicCaptureProjectionBinding(url: String, receipt: String, bodyHash: String): String =
    PUBLIC_CAPTURE_PROJECTION_PREFIX + researchHash("$url\u0000$receipt\u0000$bodyHash")

private const val PUBLIC_CAPTURE_PROJECTION_PREFIX = "public_capture_projection_v1:"
