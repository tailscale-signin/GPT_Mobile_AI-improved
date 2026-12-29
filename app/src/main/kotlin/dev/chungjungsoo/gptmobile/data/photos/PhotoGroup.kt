package dev.chungjungsoo.gptmobile.data.photos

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
    @Transient val original: String = ""
)
