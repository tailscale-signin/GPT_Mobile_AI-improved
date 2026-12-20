package dev.chungjungsoo.gptmobile.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileUtilsTest {

    @Test
    fun preparedImagesWithIdenticalNamesCannotOverwriteOrRemoveAnotherChatsCopy() {
        val cache = java.nio.file.Files.createTempDirectory("upload-test").toFile()
        try {
            val first = FileUtils.newImageUploadFile(cache, "image/jpeg").apply { writeText("first") }
            val second = FileUtils.newImageUploadFile(cache, "image/jpeg").apply { writeText("second") }
            assertTrue(first != second)
            assertTrue(second.delete())
            assertEquals("first", first.readText())
            assertTrue(runCatching { FileUtils.newImageUploadFile(cache, "image/../../other") }.isFailure)
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun streamLimitChecksActualBytesIncludingTheExactBoundary() {
        val input = ByteArray(8200) { it.toByte() }
        for (limit in listOf(8199L, 8200L)) {
            val output = java.io.ByteArrayOutputStream()
            assertEquals(limit == 8200L, FileUtils.copyWithinLimit(input.inputStream(), output, limit))
            assertTrue(output.size() <= limit)
            if (limit == 8200L) org.junit.Assert.assertArrayEquals(input, output.toByteArray())
        }
    }

    @Test
    fun `large images are downsampled until longest edge fits upload limit`() {
        assertEquals(2, FileUtils.calculateImageInSampleSize(4000, 3000, 2048))
        assertEquals(4, FileUtils.calculateImageInSampleSize(5000, 3750, 2048))
        assertEquals(8, FileUtils.calculateImageInSampleSize(9000, 6000, 2048))
    }

    @Test
    fun `images already within upload limit keep original size`() {
        assertEquals(1, FileUtils.calculateImageInSampleSize(2048, 1536, 2048))
        assertEquals(1, FileUtils.calculateImageInSampleSize(1600, 1200, 2048))
    }

    @Test
    fun `images resize only when they exceed dimension threshold`() {
        assertTrue(FileUtils.shouldResizeImage(4096, 2048))
        assertFalse(FileUtils.shouldResizeImage(2048, 2048))
        assertFalse(FileUtils.shouldResizeImage(1600, 1200))
    }

    @Test
    fun `large image files resize even when dimensions are within threshold`() {
        assertTrue(
            FileUtils.shouldResizeImageForUpload(
                originalWidth = 1600,
                originalHeight = 1200,
                fileSizeBytes = 9L * 1024 * 1024
            )
        )
        assertFalse(
            FileUtils.shouldResizeImageForUpload(
                originalWidth = 1600,
                originalHeight = 1200,
                fileSizeBytes = 2L * 1024 * 1024
            )
        )
    }

    @Test
    fun `draft upload limit is enforced across all selected attachments`() {
        assertTrue(FileUtils.wouldExceedTotalUploadLimit(45L * 1024 * 1024, 6L * 1024 * 1024))
        assertFalse(FileUtils.wouldExceedTotalUploadLimit(40L * 1024 * 1024, 5L * 1024 * 1024))
    }

    @Test
    fun `documents and images are accepted but executable files are rejected`() {
        assertTrue(FileUtils.isSupportedUploadMimeType("image/jpeg"))
        assertTrue(FileUtils.isSupportedUploadMimeType("application/pdf"))
        assertTrue(FileUtils.isSupportedUploadMimeType("application/msword"))
        assertTrue(FileUtils.isSupportedUploadMimeType("application/vnd.ms-excel"))
        assertFalse(FileUtils.isSupportedUploadMimeType("application/vnd.android.package-archive"))
    }

    @Test
    fun `transparent upload formats preserve alpha capable bitmap config`() {
        assertTrue(FileUtils.shouldPreserveAlpha("image/png"))
        assertTrue(FileUtils.shouldPreserveAlpha("image/webp"))
        assertFalse(FileUtils.shouldPreserveAlpha("image/jpeg"))
    }

    @Test
    fun `streaming base64 encoder returns encoded data when writer succeeds`() {
        val encoded = FileUtils.encodeToBase64 { outputStream ->
            outputStream.write("hello".toByteArray())
            true
        }

        assertEquals("aGVsbG8=", encoded)
    }

    @Test
    fun `streaming base64 encoder returns null when writer fails`() {
        val encoded = FileUtils.encodeToBase64 { outputStream ->
            outputStream.write("ignored".toByteArray())
            false
        }

        assertNull(encoded)
    }
}
