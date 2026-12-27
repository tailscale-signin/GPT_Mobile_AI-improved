package dev.chungjungsoo.gptmobile.util

import android.content.Context
import android.graphics.BitmapFactory
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** The packaged Latin model works before a first network connection or installation of a chat model. */
internal object OnDevicePhotoText {
    suspend fun read(context: Context, photo: ChatAttachment): String = withContext(Dispatchers.IO) {
        val safe = FileUtils.resolveChatImage(context, photo)
        val bitmap = BitmapFactory.decodeFile(safe.preparedFilePath) ?: error("Choose a readable photo.")
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            ensureActive()
            val pending = recognizer.process(InputImage.fromBitmap(bitmap, 0))
            // The recognizer may still own the bitmap after cancellation or timeout.
            pending.addOnCompleteListener { bitmap.recycle() }
            val words = Tasks.await(pending, 30, TimeUnit.SECONDS).text
            ensureActive()
            words.trim()
        } finally {
            recognizer.close()
            if (safe.preparedFilePath != photo.preparedFilePath) java.io.File(safe.preparedFilePath).delete()
        }
    }
}
