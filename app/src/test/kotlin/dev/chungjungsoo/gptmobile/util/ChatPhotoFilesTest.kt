package dev.chungjungsoo.gptmobile.util

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import java.io.File
import java.util.Base64
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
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
    @Config(sdk = [34, 36])
    fun aTenPhotoTurnShrinksOnlyTheGatewayPayloadAndPreservesTransparency() = runBlocking {
        for (jpeg in listOf(true, false)) {
            val size = 1280
            val random = Random(21)
            val pixels = IntArray(size * size) { if (jpeg) random.nextInt() or Color.BLACK else random.nextInt() }
            val image = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
            val path = File(app.filesDir, if (jpeg) "texture.jpg" else "texture.png")
            try {
                val format = if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG
                path.outputStream().use { check(image.compress(format, 95, it)) }
            } finally {
                image.recycle()
            }
            val verified = verify(path, size to size, size to size)
            val limits = GatewayPhotoBudget.shares(List(10) { verified.sizeBytes })
            assertTrue(verified.sizeBytes > limits.first())
            val file = File(verified.preparedFilePath)
            val encoded = requireNotNull(ChatPhotoFiles.encodeGateway(app, file, limits.first()))
            val payload = Base64.getDecoder().decode(encoded.base64Data)
            assertTrue(payload.size in 1..limits.first())
            assertEquals(verified.mimeType, encoded.mimeType)
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(payload, 0, payload.size))
            try {
                assertEquals(!jpeg, decoded.hasAlpha())
                assertEquals(decoded.width, decoded.height)
                assertTrue(decoded.width in 384..size)
            } finally {
                decoded.recycle()
            }
            assertEquals(verified, FileUtils.resolveChatImage(app, verified))
        }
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
