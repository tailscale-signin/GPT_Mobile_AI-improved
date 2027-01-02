package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.photos.PhotoHit

/** Reserve the frame before the preview arrives. A swipe must not move the text below the gallery. */
internal data class ChatPhotoFrame(val aspect: Float, val maxWidthDp: Float) {
    companion object {
        fun forPhoto(photo: PhotoHit, density: Float, single: Boolean, fallbackAspect: Float, widthLimitDp: Float): ChatPhotoFrame {
            val width = photo.previewWidth
            val height = photo.previewHeight
            if (width !in 48..8192 || height !in 48..8192 || width.toLong() * height > 12_000_000L) {
                return ChatPhotoFrame(fallbackAspect, widthLimitDp)
            }
            val aspect = (width.toFloat() / height).coerceIn(0.66f, 2.4f)
            val displayLimit = minOf(widthLimitDp, 390f * aspect)
            // Let the pager use the available space if later pages contain larger previews.
            val densityScale = density.takeIf { it.isFinite() && it > 0f } ?: 1f
            val bound = if (single) (width * 1.35f / densityScale).coerceAtLeast(156f) else widthLimitDp
            return ChatPhotoFrame(aspect, minOf(bound, displayLimit))
        }
    }
}
