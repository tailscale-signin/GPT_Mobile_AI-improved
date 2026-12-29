package dev.chungjungsoo.gptmobile.presentation.ui.studio

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import dev.chungjungsoo.gptmobile.studio.StudioDeviceVision
import dev.chungjungsoo.gptmobile.studio.StudioVisionPack
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StudioVisionAndroidTest {
    @Test
    fun privateModeRejectsInstallationBeforeCreatingModelFiles() {
        val context = RuntimeEnvironment.getApplication()
        assertThrows(IllegalStateException::class.java) { runBlocking { StudioVisionPack.install(context, privateMode = true) } }
        assertFalse(StudioDeviceVision.installed(context))
        assertFalse(StudioVisionPack.touch.file(context).parentFile!!.exists())
    }

    @Test
    fun cutoutPreservesOriginalAlphaAndBrushAddsToTheSameSelection() {
        val dir = createTempDirectory("studio-selection").toFile()
        val subject = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)
        val photo = Bitmap.createBitmap(240, 120, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until 12) {
                for (x in 0 until 4) subject.setPixel(x, y, Color.WHITE)
                for (x in 4 until 8) subject.setPixel(x, y, 0x80FFFFFF.toInt())
            }
            photo.eraseColor(Color.RED)
            photo.setPixel(120, 60, 0x80FF0000.toInt())
            StudioDeviceVision.applyMask(photo, subject)
            assertEquals(Color.RED, photo.getPixel(30, 60))
            assertEquals(64, Color.alpha(photo.getPixel(120, 60)))
            assertEquals(0, Color.alpha(photo.getPixel(210, 60)))
            val brush = listOf(floatArrayOf(0.1f, 0.875f, 0.5f))
            val path = writeStudioMask(dir, 240, 120, brush, subject)
            val mask = checkNotNull(BitmapFactory.decodeFile(path))
            try {
                assertEquals(Color.WHITE, mask.getPixel(30, 60))
                assertEquals(Color.rgb(128, 128, 128), mask.getPixel(120, 60))
                assertEquals(Color.WHITE, mask.getPixel(210, 60))
                assertEquals(Color.BLACK, mask.getPixel(210, 90))
            } finally {
                mask.recycle()
            }
        } finally {
            photo.recycle()
            subject.recycle()
            dir.deleteRecursively()
        }
    }
}
