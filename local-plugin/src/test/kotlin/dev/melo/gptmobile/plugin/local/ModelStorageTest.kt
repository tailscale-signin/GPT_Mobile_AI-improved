package dev.melo.gptmobile.plugin.local

import dev.chungjungsoo.gptmobile.data.localruntime.Utf8GenerationDecoder
import dev.chungjungsoo.gptmobile.data.localruntime.ipc.RuntimeWireEnvelope
import dev.melo.gptmobile.plugin.PluginProtocol
import java.io.File
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelStorageTest {
    @Test
    fun verifiedTransferDoesNotAlterWeights() {
        val file = File.createTempFile("weights", ".part")
        try {
            val source = ByteArray(600_000) { (it % 249).toByte() }
            val digest = source.inputStream().digestTo(file) {}
            assertArrayEquals(source, file.readBytes())
            assertEquals(digest, file.inputStream().use { it.digestTo(null) {} })
            assertFalse(digest == source.dropLast(1).toByteArray().inputStream().digestTo(null) {})
        } finally {
            file.delete()
        }
    }

    @Test
    fun cancellationInterruptsAStreamingCopy() {
        var checks = 0
        assertThrows(CancellationException::class.java) {
            ByteArray(700_000).inputStream().digestTo(null) {
                if (++checks == 2) throw CancellationException()
            }
        }
        assertEquals(2, checks)
    }

    @Test
    fun workerRejectsMismatchedProtocolAndForeignClients() {
        assertTrue(PluginProtocol.acceptsCaller("dev.melo.gptmobile.improved", true))
        assertFalse(PluginProtocol.acceptsCaller("dev.melo.gptmobile.improved", false))
        assertFalse(PluginProtocol.acceptsCaller("unknown", true))
        RuntimeWireEnvelope.validate(PluginProtocol.VERSION, "request", "session", "generation", "", 0)
        assertThrows(IllegalArgumentException::class.java) {
            RuntimeWireEnvelope.validate(PluginProtocol.VERSION + 1, "request", "session", "generation", "", 0)
        }
    }

    @Test
    fun ggufBoundariesRetainUnicode() {
        val decoder = Utf8GenerationDecoder()
        val text = "🪷 À bientôt"
        val chunks = text.toByteArray().map { decoder.append(byteArrayOf(it)) }
        assertEquals(text, chunks.joinToString(""))
        assertTrue(decoder.isComplete())
    }
}
