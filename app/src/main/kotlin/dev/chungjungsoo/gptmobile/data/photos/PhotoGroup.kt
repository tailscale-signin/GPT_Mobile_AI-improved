package dev.chungjungsoo.gptmobile.data.photos

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** Saved in the assistant timeline. Only a foreground, authorized search can fetch pixels. */
@Serializable
data class PhotoGroup(val title: String, val photos: List<PhotoHit>)

@Serializable
data class PhotoHit(
    val title: String,
    @Transient val thumbnail: String = "",
    val page: String,
    val creator: String,
    val license: String,
    val licenseUrl: String,
    val provider: String,
    val previewId: String = "",
    @Transient val original: String = ""
)
