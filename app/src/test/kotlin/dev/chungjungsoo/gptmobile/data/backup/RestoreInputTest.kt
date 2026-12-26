package dev.chungjungsoo.gptmobile.data.backup

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RestoreInputTest {
    @Test
    fun slowOrEmptyReadsCannotSpinAndResetDoesNotDoubleCountBytes() {
        val bytes = "GPTBKUP12".encodeToByteArray()
        var reads = 0
        val raw = object : InputStream() {
            val source = bytes.inputStream()
            override fun read() = source.read()
            override fun read(buffer: ByteArray, offset: Int, length: Int) =
                if (reads++ % 2 == 0) 0 else source.read(buffer, offset, minOf(length, 2))
        }
        val counted = RestoreInput(raw, {}) {}
        val input = DataInputStream(counted.buffered(64))
        input.mark(64)
        assertArrayEquals(bytes, ByteArray(bytes.size).also(input::readFully))
        input.reset()
        assertArrayEquals(bytes, ByteArray(bytes.size).also(input::readFully))
        assertEquals(bytes.size.toLong(), counted.bytesRead)
        val blocked = object : InputStream() {
            override fun read() = 0
            override fun read(buffer: ByteArray, offset: Int, length: Int) = 0
        }
        assertThrows(IOException::class.java) { DataInputStream(RestoreInput(blocked, {}) {}).readFully(ByteArray(9)) }
    }

    @Test
    fun outputReportsCompletedBytesOnlyAndHonorsCancellationBeforeTheNextWrite() {
        val output = java.io.ByteArrayOutputStream()
        val reports = mutableListOf<Long>()
        var cancelled = false
        val counted = BackupOutput(output, { if (cancelled) throw CancellationException() }, reports::add)
        counted.write(byteArrayOf(1, 2, 3))
        counted.write(4)
        counted.flush()
        assertEquals(4L, reports.last())
        cancelled = true
        assertThrows(CancellationException::class.java) { counted.write(5) }
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), output.toByteArray())
    }

    @Test
    fun cancelledReadsStopBeforeTouchingTheProviderAndErrorsDoNotRevealPaths() {
        val source = "private".byteInputStream()
        val input = RestoreInput(source, { throw CancellationException() }) {}
        assertThrows(CancellationException::class.java) { input.read(ByteArray(32)) }
        assertEquals(7, source.available())
        for (error in listOf(SecurityException("content://private"), IOException("private"), kotlinx.serialization.SerializationException("private"))) {
            val message = backupFailureMessage(error)
            assertTrue(message.isNotBlank() && "private" !in message)
        }
    }
}
