package dev.chungjungsoo.gptmobile.util

import android.content.Context
import android.graphics.ImageDecoder
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import java.io.File

/** Decode the selected photo locally. Only a newly created derivative belongs to this scan. */
internal object OnDevicePhotoText {
    suspend fun read(context: Context, photo: ChatAttachment): String {
        val app = context.applicationContext
        val lines = OfflinePhotoOcr.read(app, timeoutMillis = 30_000L, waitForSlot = true) {
            val safe = FileUtils.resolveChatImage(app, photo)
            val file = File(safe.preparedFilePath)
            try {
                OfflinePhotoOcr.decode(ImageDecoder.createSource(file))
            } finally {
                if (safe.preparedFilePath != photo.preparedFilePath) file.delete()
            }
        } ?: error("Photo text recognition timed out.")
        return lines.joinToString("\n") { it.text }
    }
}
