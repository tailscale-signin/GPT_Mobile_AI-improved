package dev.chungjungsoo.gptmobile.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.chungjungsoo.gptmobile.data.agent.tool.ChartImageOcr
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise actual installed models and JNI using generated pixels, without a connection or a provider. */
@RunWith(AndroidJUnit4::class)
class OfflinePhotoOcrInstrumentedTest {
    private fun figure(): ByteArray {
        val bitmap = Bitmap.createBitmap(800, 320, Bitmap.Config.ARGB_8888)
        return try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 45f
                color = Color.BLACK
            }
            canvas.drawText("London", 60f, 100f, paint)
            canvas.drawText("742", 560f, 100f, paint)
            canvas.drawText("Paris", 60f, 230f, paint)
            canvas.drawText("318", 560f, 230f, paint)
            ByteArrayOutputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun installedRecognizerReadsLatinPhotoAndPreservesFigureRows() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val png = figure()
        val file = File.createTempFile("ocr-figure-", ".png", context.cacheDir)
        try {
            file.writeBytes(png)
            val photo = ChatAttachment(file.path, file.path, file.name, "image/png", file.length())
            val text = OnDevicePhotoText.read(context, photo)
            assertTrue(text.contains("London", ignoreCase = true))
            assertTrue(text.contains("Paris", ignoreCase = true))
            assertTrue(file.readBytes().contentEquals(png))
            assertNull(ChartImageOcr.read(context, png, "image/jpeg"))
            val rows = requireNotNull(ChartImageOcr.read(context, png, "image/png")).lines()
            assertTrue(rows.any { it.startsWith("London", ignoreCase = true) && " | 742" in it })
            assertTrue(rows.any { it.startsWith("Paris", ignoreCase = true) && " | 318" in it })
        } finally {
            file.delete()
        }
    }
}
