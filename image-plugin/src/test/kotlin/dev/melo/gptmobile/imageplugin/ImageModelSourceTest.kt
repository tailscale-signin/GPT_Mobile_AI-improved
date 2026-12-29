package dev.melo.gptmobile.imageplugin

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImageModelSourceTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun admissionChecksSizeAndAvailableMemoryBeforeStaging() {
        val size = 400_000_000L
        val required = 2 * size + 768L * 1024 * 1024
        assertTrue(ImageModelSource.admitted(size, required, false))
        assertFalse(ImageModelSource.admitted(size, required - 1, false))
        assertFalse(ImageModelSource.admitted(size, required, true))
        assertFalse(ImageModelSource.admitted(-1, Long.MAX_VALUE, false))
        assertFalse(ImageModelSource.admitted(Long.MAX_VALUE, Long.MAX_VALUE, false))
    }

    @Test fun inaccessibleDescriptorUsesBoundedTemporaryCopy() {
        val data = ByteArray(60) { it.toByte() }
        val file = ImageModelSource.prepare(files.newFolder(), "gguf", Int.MAX_VALUE, 60) { data.inputStream() }
        assertArrayEquals(data, file.readBytes())
        for (length in listOf(59L, 61L)) {
            val dir = files.newFolder()
            assertTrue(runCatching { ImageModelSource.prepare(dir, "safetensors", Int.MAX_VALUE, length) { data.inputStream() } }.isFailure)
            assertTrue(dir.listFiles().orEmpty().isEmpty())
        }
    }

    @Test fun directReadLeavesNoCopyWhenProcDescriptorsAreAvailable() {
        val source = files.newFile()
        source.writeBytes(ByteArray(64) { it.toByte() })
        val dir = files.newFolder()
        source.inputStream().use {
            val fd = File("/proc/self/fd").listFiles().orEmpty().firstOrNull { entry ->
                runCatching { Files.isSameFile(entry.toPath(), source.toPath()) }.getOrDefault(false)
            }
            if (fd == null) {
                val fallback = ImageModelSource.prepare(dir, "gguf", Int.MAX_VALUE, 64) { source.inputStream() }
                assertArrayEquals(source.readBytes(), fallback.readBytes())
            } else {
                val result = ImageModelSource.prepare(dir, "gguf", fd.name.toInt(), 64) { error("Unexpected copy") }
                assertArrayEquals(source.readBytes(), result.readBytes())
                assertTrue(dir.listFiles().orEmpty().isEmpty())
            }
        }
    }
}
