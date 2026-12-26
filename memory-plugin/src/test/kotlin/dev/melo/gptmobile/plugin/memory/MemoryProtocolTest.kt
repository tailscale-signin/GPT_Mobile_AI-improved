package dev.melo.gptmobile.plugin.memory

import dev.melo.gptmobile.plugin.MemoryProtocol
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class MemoryProtocolTest {
    @Test fun compatibleEmbeddingsPreserveTheExistingSpace() {
        val values = FloatArray(100) { it.toFloat() }
        assertSame(values, MemoryProtocol.validated(MemoryProtocol.MODEL, values))
        assertThrows(IllegalArgumentException::class.java) { MemoryProtocol.validated("other", values) }
        assertThrows(IllegalArgumentException::class.java) { MemoryProtocol.validated(MemoryProtocol.MODEL, FloatArray(99)) }
        values[3] = Float.NaN
        assertThrows(IllegalArgumentException::class.java) { MemoryProtocol.validated(MemoryProtocol.MODEL, values) }
    }
}
