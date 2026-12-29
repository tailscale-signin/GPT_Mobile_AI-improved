package dev.chungjungsoo.gptmobile.studio

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34, 36], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StudioCaptionTest {
    @get:Rule val folder = TemporaryFolder()

    private val request = StudioRequest(StudioModel(StudioRoute.DEVICE, "test", "Local"), "A red background")
    private val job = StudioJob(roomId = 42, roomCreated = 1, afterTurn = 2, request = request)

    private fun providerOutput(): StudioOutput {
        val photo = Bitmap.createBitmap(640, 400, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream()
        try {
            photo.eraseColor(Color.RED)
            check(photo.compress(Bitmap.CompressFormat.JPEG, 96, bytes))
        } finally {
            photo.recycle()
        }
        return StudioOutput(bytes.toByteArray(), StudioReceipt("test", "local"))
    }

    @Test fun captionIsTypesetAtTheBottomAfterTheProviderReturns() = runBlocking {
        val output = providerOutput()
        val caption = "The red sky\nAt dusk"
        val approved = job.copy(request = request.copy(localCaption = caption))
        val image = StudioFiles.materialize(folder.root, approved, request, output, 90)
        val saved = File(image.path)
        assertEquals("png", saved.extension)
        assertTrue(!image.captionSkipped)
        assertEquals(listOf(saved), folder.root.listFiles().orEmpty().toList())
        assertEquals(saved.length(), image.sizeBytes)
        assertEquals(caption, image.request.localCaption)
        val info = BitmapFactory.Options()
        val bitmap = requireNotNull(BitmapFactory.decodeFile(image.path, info))
        val original = requireNotNull(BitmapFactory.decodeByteArray(output.bytes, 0, output.bytes.size))
        try {
            assertEquals("image/png", info.outMimeType)
            assertEquals(original.width, bitmap.width)
            assertEquals(original.height, bitmap.height)
            assertEquals(original.getPixel(300, 100), bitmap.getPixel(300, 100))
            assertTrue(Color.red(bitmap.getPixel(0, 399)) < 100)
            val pixels = IntArray(640 * 150)
            bitmap.getPixels(pixels, 0, 640, 0, 250, 640, 150)
            assertTrue("Expected bright glyphs on the dark band", pixels.count { Color.green(it) > 200 } > 20)
        } finally {
            bitmap.recycle()
            original.recycle()
        }
    }

    @Test fun withoutCaptionOriginalJpegBytesAndSizeArePreserved() = runBlocking {
        val output = providerOutput()
        val image = StudioFiles.materialize(folder.root, job, request, output, 90)
        assertEquals("jpg", File(image.path).extension)
        assertArrayEquals(output.bytes, File(image.path).readBytes())
        assertEquals(output.bytes.size.toLong(), image.sizeBytes)
    }

    @Test fun validCaptionThatCannotFitKeepsTheOriginalAndTheReceipt() = runBlocking {
        val caption = List(80) { "A" }.joinToString("\n")
        val approved = job.copy(request = request.copy(localCaption = caption))
        StudioPolicy.validate(approved.request, false)
        val output = providerOutput()
        val image = StudioFiles.materialize(folder.root, approved, request, output, 90)
        val saved = File(image.path)
        assertTrue(image.captionSkipped)
        assertEquals("jpg", saved.extension)
        assertEquals(saved.length(), image.sizeBytes)
        assertArrayEquals(output.bytes, saved.readBytes())
        assertEquals(caption, image.request.localCaption)
        assertEquals(output.receipt.copy(durationMs = 90), image.receipt)
        assertEquals(listOf(saved), folder.root.listFiles().orEmpty().toList())
    }

    @Test fun failedPngWriteLeavesTheOriginalReadable() {
        val source = File(folder.root, "original.jpg")
        val bytes = providerOutput().bytes
        source.writeBytes(bytes)
        val blocked = File(folder.root, "original.caption.part")
        assertTrue(blocked.mkdir())
        assertEquals(null, captionStudioImage(source, "Short caption", 640, 400))
        assertArrayEquals(bytes, source.readBytes())
    }

    @Test fun replacingPngChecksTheDimensionsBeforeReplacingAnyBytes() {
        val source = File(folder.root, "original.png")
        val provider = providerOutput().bytes
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(provider, 0, provider.size))
        source.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
        val bytes = source.readBytes()
        assertEquals(null, captionStudioImage(source, "Caption", 400, 640))
        assertArrayEquals(bytes, source.readBytes())
        assertEquals(source, captionStudioImage(source, "Caption", 640, 400))
        assertTrue(!bytes.contentEquals(source.readBytes()))
        assertEquals(listOf(source), folder.root.listFiles().orEmpty().toList())
    }

    @Test fun oversizedCaptionFailsReviewAndLeavesNoPartialImageIfRestored() = runBlocking {
        val tooLong = request.copy(localCaption = "a".repeat(241))
        StudioPolicy.validate(request.copy(localCaption = "a".repeat(240)), false)
        assertTrue(runCatching { StudioPolicy.validate(tooLong, false) }.exceptionOrNull() is IllegalArgumentException)
        val output = providerOutput()
        val result = runCatching { StudioFiles.materialize(folder.root, job.copy(request = tooLong), request, output, 90) }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertTrue(folder.root.list().orEmpty().isEmpty())
    }
}
