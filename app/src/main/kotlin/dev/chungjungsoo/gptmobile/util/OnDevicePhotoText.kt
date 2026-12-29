package dev.chungjungsoo.gptmobile.util

import android.content.Context
import android.graphics.ImageDecoder
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import java.io.File

/** Decode the selected photo locally. Only a newly created derivative belongs to this scan. */
internal object OnDevicePhotoText {
    suspend fun read(context: Context, photo: ChatAttachment): String {
        val app = context.applicationContext
        val scan = OfflinePhotoOcr.read(app, timeoutMillis = 30_000L, waitForSlot = true) {
            val safe = FileUtils.resolveChatImage(app, photo)
            val file = File(safe.preparedFilePath)
            try {
                OfflinePhotoOcr.decode(ImageDecoder.createSource(file))
            } finally {
                if (safe.preparedFilePath != photo.preparedFilePath) file.delete()
            }
        } ?: error("Photo text recognition timed out.")
        val text = scan.lines.joinToString("\n") { it.text }
        return if (scan.incomplete) app.getString(R.string.photo_text_incomplete) + "\n" + text else text
    }
}
