package dev.chungjungsoo.gptmobile.data.photos

import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** Saved in the assistant timeline without pixels. [SavedPhotos] decides how long those stay on the phone. */
@Serializable
data class PhotoGroup(val title: String, val photos: List<PhotoHit>)

/** [thumbnail] is the preview's address. It is blank when a Gateway supplied the photo, or in older messages. */
@Serializable
data class PhotoHit(
    val title: String,
    val thumbnail: String = "",
    val page: String,
    val creator: String,
    val license: String,
    val licenseUrl: String,
    val provider: String,
    val previewId: String = "",
    @Transient val original: String = "",
    val previewWidth: Int = 0,
    val previewHeight: Int = 0,
    @Transient val previewVariants: Map<Int, String> = emptyMap(),
    @Transient val markedPreview: Boolean = false
)

/** Correlate only turn-salted preview identities, never photo titles, source links or image bytes. */
internal object PhotoDeliveryTrace {
    enum class Stage {
        PREVIEW_ADMITTED,
        PREVIEW_COLLECTED,
        PREVIEW_SELECTED
    }

    private val identity = Regex("[A-Za-z0-9_-]{43}")

    fun key(previewId: String): String? = previewId.takeIf(identity::matches)?.take(12)

    fun record(stage: Stage, hit: PhotoHit) {
        val preview = key(hit.previewId) ?: return
        AppLogRecorder.record("PHOTO_UI", "${stage.name} · preview=$preview")
    }
}
