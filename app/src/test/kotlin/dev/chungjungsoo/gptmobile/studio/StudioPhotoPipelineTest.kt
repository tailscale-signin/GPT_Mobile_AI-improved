package dev.chungjungsoo.gptmobile.studio

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StudioPhotoPipelineTest {
    private val context get() = RuntimeEnvironment.getApplication()

    private fun fixture(directory: File, name: String, background: Int, foreground: Int): File {
        val original = Bitmap.createBitmap(40, 24, Bitmap.Config.ARGB_8888)
        original.eraseColor(background)
        for (x in 9..30) {
            for (y in 6..18) original.setPixel(x, y, foreground)
        }
        return File(directory, name).also { file ->
            file.outputStream().use { check(original.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            original.recycle()
        }
    }

    @Test fun editsProduceUsableImagesAndConversationDeletionCleansCopies() = runBlocking {
        val library = StudioLibrary.get(context)
        library.load()
        val fixture = fixture(context.filesDir, "outside.png", Color.WHITE, Color.RED)
        val room = 543
        try {
            for (action in StudioFiles.tools.operations) {
                val request = StudioRequest(StudioFiles.tools, "Photo edit", action, listOf(fixture.path))
                StudioPolicy.validate(request, false)
                val job = StudioJob(roomId = room, roomCreated = 12, afterTurn = 0, request = request)
                val dir = library.directory(job.id)
                val staged = job.copy(request = StudioFiles.stage(context, dir, request))
                library.add(staged)
                val working = StudioFiles.prepare(dir, staged.request)
                val output = StudioFiles.photoTools(working)
                val saved = StudioFiles.materialize(dir, staged, working, output, 110)
                library.active(job.id) { it.copy(stage = StudioStage.COMPLETE, images = listOf(saved)) }
                val rendered = requireNotNull(BitmapFactory.decodeFile(saved.path))
                val scale = if (action == StudioOperation.UPSCALE) 2 else 1
                assertEquals(40 * scale, rendered.width)
                assertEquals(24 * scale, rendered.height)
                assertEquals(0.0, requireNotNull(saved.receipt.costUsd), 0.0)
                if (action == StudioOperation.REMOVE_BACKGROUND) {
                    assertEquals(Color.TRANSPARENT, rendered.getPixel(1, 1))
                    assertEquals(Color.RED, rendered.getPixel(20, 12))
                }
                rendered.recycle()
            }
            val files = library.jobs.value.filter { it.roomId == room }.map { library.directory(it.id) }
            assertEquals(3, files.size)
            assertTrue(StudioLibrary.erase(context, room))
            assertTrue(files.none { it.exists() })
            assertTrue(fixture.isFile)
        } finally {
            fixture.delete()
        }
        Unit
    }

    @Test fun deviceToolsKeepTheOriginalPixelGridAndShowTheActualOutputSize() = runBlocking {
        val dir = File(context.cacheDir, "studio-large-test").apply { mkdirs() }
        try {
            val photo = File(dir, "wide.png")
            val bitmap = Bitmap.createBitmap(4096, 64, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            bitmap.setPixel(2019, 31, Color.RED)
            photo.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            bitmap.recycle()
            for (action in StudioFiles.tools.operations) {
                val request = StudioRequest(StudioFiles.tools, "Photo edit", action, listOf(photo.path))
                val job = StudioJob(roomId = 0, roomCreated = 0, afterTurn = 0, request = request)
                val working = StudioFiles.stage(context, dir, request)
                val expected = if (action == StudioOperation.UPSCALE) 8192 to 128 else 4096 to 64
                assertEquals(expected, StudioFiles.photoSize(context, photo.path, action))
                val saved = StudioFiles.materialize(dir, job, working, StudioFiles.photoTools(working), 10)
                assertEquals(expected, saved.width to saved.height)
                if (action == StudioOperation.REMOVE_BACKGROUND) {
                    val decoded = requireNotNull(BitmapFactory.decodeFile(saved.path))
                    assertEquals(Color.RED, decoded.getPixel(2019, 31))
                    assertEquals(Color.TRANSPARENT, decoded.getPixel(2019, 32))
                    decoded.recycle()
                }
            }
        } finally {
            dir.deleteRecursively()
        }
        Unit
    }

    @Test fun regionAndExpansionKeepUnselectedPixelsAfterRendererReturns() = runBlocking {
        val dir = File(context.cacheDir, "edit-test").apply { mkdirs() }
        try {
            val photo = fixture(dir, "portrait.png", Color.WHITE, Color.RED)
            val region = fixture(dir, "region.png", Color.BLACK, Color.WHITE)
            val replacement = fixture(dir, "result.png", Color.BLUE, Color.BLUE)
            val output = StudioOutput(replacement.readBytes(), StudioReceipt("test", "fixture"))
            for (action in listOf(StudioOperation.INPAINT, StudioOperation.EXPAND)) {
                val request = StudioRequest(
                    StudioModel(StudioRoute.GATEWAY, "test", "Test", maxReferences = 1, operations = listOf(action)),
                    "Paint blue",
                    action,
                    listOf(photo.path),
                    mask = region.path.takeIf { action == StudioOperation.INPAINT }
                )
                val job = StudioJob(roomId = 1, roomCreated = 12, afterTurn = 1, request = request)
                val saved = StudioFiles.materialize(dir, job, StudioFiles.prepare(dir, request), output, 90)
                val result = requireNotNull(BitmapFactory.decodeFile(saved.path))
                if (action == StudioOperation.INPAINT) {
                    assertEquals(Color.WHITE, result.getPixel(1, 1))
                    assertEquals(Color.BLUE, result.getPixel(20, 12))
                } else {
                    assertEquals(50, saved.width)
                    assertEquals(30, saved.height)
                    assertEquals(Color.BLUE, result.getPixel(1, 1))
                    assertEquals(Color.RED, result.getPixel(25, 15))
                }
                result.recycle()
            }
            val bad = StudioJob(roomId = 2, roomCreated = 12, afterTurn = 1, request = StudioRequest(StudioFiles.tools, "bad"))
            assertFalse(runCatching { StudioFiles.materialize(dir, bad, bad.request, output.copy(bytes = byteArrayOf(1)), 0) }.isSuccess)
        } finally {
            dir.deleteRecursively()
        }
        Unit
    }
}
