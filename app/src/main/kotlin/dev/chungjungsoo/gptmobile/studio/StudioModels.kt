package dev.chungjungsoo.gptmobile.studio

import kotlinx.serialization.Serializable

enum class StudioRoute { DEVICE, GATEWAY, OPENROUTER, GEMINI, HORDE, FREE }

enum class StudioOperation { CREATE, EDIT, ENHANCE, UPSCALE, STYLE, INPAINT, EXPAND, REMOVE_BACKGROUND, RESTORE, COLORIZE, VARIATION }

enum class StudioQuality { INSTANT, FAST, BALANCED, ADVANCED, PRO, ULTRA }

@Serializable
data class StudioImagePriceLine(
    val billable: String,
    val unit: String,
    val costUsd: String,
    val variant: String = ""
)

@Serializable
data class StudioModel(
    val route: StudioRoute,
    val id: String,
    val label: String,
    val profileUid: String = "",
    val operations: List<StudioOperation> = listOf(StudioOperation.CREATE),
    val maxReferences: Int = 0,
    val ratios: List<String> = emptyList(),
    val resolutions: List<String> = emptyList(),
    val maxCount: Int = 1,
    val supportsSeed: Boolean = false,
    val supportsNegative: Boolean = false,
    val supportsSteps: Boolean = false,
    val supportsGuidance: Boolean = false,
    val price: String = "",
    val provider: String = "",
    val qualities: List<String> = emptyList(),
    val minReferences: Int = 0,
    val supportsMask: Boolean = false,
    val supportsStream: Boolean = false,
    val supportsSize: Boolean = false,
    val family: String = "",
    val authority: String = "",
    val chatImage: Boolean = false,
    val unavailableReason: String = "",
    val imagePricing: List<StudioImagePriceLine> = emptyList(),
    val imagePricingFingerprint: String = "",
    val outputFormats: List<String> = emptyList(),
    val maskTransport: String = "",
    val loras: List<String> = emptyList(),
    val controlNets: List<String> = emptyList()
) {
    val key: String get() = "${route.name}/$profileUid/$provider/$id"
    val cloud: Boolean get() = route != StudioRoute.DEVICE && route != StudioRoute.GATEWAY
}

@Serializable
data class StudioRequest(
    val model: StudioModel,
    val prompt: String,
    val operation: StudioOperation = StudioOperation.CREATE,
    val references: List<String> = emptyList(),
    val mask: String? = null,
    val parentId: String? = null,
    val quality: StudioQuality = StudioQuality.BALANCED,
    val style: String = "",
    val ratio: String = "",
    val resolution: String = "",
    val count: Int = 1,
    val negative: String = "",
    val seed: Long? = null,
    val steps: Int? = null,
    val guidance: Float? = null,
    // Applied only to the local output. Removed before provider preparation.
    val localCaption: String = "",
    val lora: String = "",
    val controlNet: String = ""
)

@Serializable
data class StudioReceipt(
    val model: String,
    val provider: String,
    val hardware: String = "",
    val memoryMiB: Long? = null,
    val durationMs: Long? = null,
    val costUsd: Double? = null,
    val seed: Long? = null,
    val renderElapsedMs: Long? = null
)

data class StudioOutput(
    val bytes: ByteArray,
    val receipt: StudioReceipt,
    val stagedPhoto: java.io.File? = null,
    val requestCostUsd: Double? = null
)

data class StudioProgress(
    val status: String,
    val percent: Int? = null,
    val etaSeconds: Int? = null,
    val remoteId: String? = null,
    val preview: ByteArray? = null
)

@Serializable
data class StudioImage(
    val id: String,
    val roomId: Int,
    val path: String,
    val request: StudioRequest,
    val receipt: StudioReceipt,
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
    val createdAt: Long,
    val favourite: Boolean = false,
    val collection: String = "",
    val jobId: String = "",
    val captionSkipped: Boolean = false,
    val displayName: String = ""
)
