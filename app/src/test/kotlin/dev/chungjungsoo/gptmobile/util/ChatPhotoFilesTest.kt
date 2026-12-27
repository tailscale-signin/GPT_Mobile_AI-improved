package dev.chungjungsoo.gptmobile.util

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatPhotoFilesTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun fixture(width: Int, height: Int, jpeg: Boolean, color: Int = Color.RED): File {
        val file = File(app.filesDir, if (jpeg) "57890.jpg" else "screen.png")
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val format = if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG
        file.outputStream().use { check(bitmap.compress(format, 95, it)) }
        bitmap.recycle()
        return file
    }

    private fun verify(file: File, original: Pair<Int, Int>, target: Pair<Int, Int>): ChatAttachment {
        assertEquals(original, FileUtils.getImageDimensionsForDisplay(app, file.path))
        val copy = requireNotNull(FileUtils.prepareAttachmentForUpload(app, file.path))
        assertNotEquals(file.path, copy.preparedFilePath)
        assertEquals(original != target, copy.wasResized)
        assertEquals(target, FileUtils.getImageDimensionsForDisplay(app, copy.preparedFilePath))
        assertEquals(64, copy.imageDigest?.length)
        assertEquals(original, FileUtils.getImageDimensionsForDisplay(app, file.path))
        return ChatAttachment(file.path, copy.preparedFilePath, file.name, copy.mimeType, File(copy.preparedFilePath).length(), preparedImageDigest = copy.imageDigest)
    }

    @Test
    fun largeCameraPhotoIsScaledOnceAndTheOriginalIsIntact() {
        val photo = verify(fixture(4032, 3024, true), 4032 to 3024, 2048 to 1536)
        assertEquals("image/jpeg", photo.mimeType)
        assertEquals(photo, FileUtils.resolveChatImage(app, photo))
    }

    @Test
    fun screenshotKeepsItsAspectRatioAndFormat() {
        val photo = verify(fixture(3072, 1536, false), 3072 to 1536, 2048 to 1024)
        assertEquals("image/png", photo.mimeType)
    }

    @Test
    fun evictionRebuildsTheSamePhotoButSubstitutionIsBlocked() {
        val photo = verify(fixture(800, 600, true), 800 to 600, 800 to 600)
        assertTrue(File(photo.preparedFilePath).delete())
        val restored = FileUtils.resolveChatImage(app, photo)
        assertEquals(photo.preparedImageDigest, restored.preparedImageDigest)
        assertNotEquals(photo.preparedFilePath, restored.preparedFilePath)
        fixture(800, 600, true, Color.BLACK)
        File(restored.preparedFilePath).writeText("invalid")
        assertTrue(runCatching { FileUtils.resolveChatImage(app, restored) }.isFailure)
    }

    @Test
    fun anUnreadableImageCannotBeSilentlySentAsAFile() {
        val photo = verify(fixture(640, 480, false), 640 to 480, 640 to 480)
        File(photo.preparedFilePath).delete()
        File(photo.localFilePath).writeText("broken")
        assertFalse(runCatching { FileUtils.resolveChatImage(app, photo) }.isSuccess)
    }
}
