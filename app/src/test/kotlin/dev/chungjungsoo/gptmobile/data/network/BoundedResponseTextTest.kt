package dev.chungjungsoo.gptmobile.data.network

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Test

class BoundedResponseTextTest {
    @Test fun preservesUtf8AtLimit() {
        val value = "hello 🌍"
        val bytes = value.toByteArray(Charsets.UTF_8)
        assertEquals(value, BoundedResponseText.read(bytes.inputStream(), bytes.size))
    }

    @Test fun handlesZeroLengthReadsWithoutSpinning() {
        val stream = object : ByteArrayInputStream("hello".toByteArray()) {
            private var first = true
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (first) {
                    first = false
                    return 0
                }
                return super.read(buffer, offset, length)
            }
        }
        assertEquals("hello", BoundedResponseText.read(stream, 5))
    }

    @Test fun oversizedBodyReadsOnlyOneBytePastLimit() {
        val stream = ByteArrayInputStream(ByteArray(100))
        val failure = runCatching { BoundedResponseText.read(stream, 10) }.exceptionOrNull()
        assertEquals(IllegalArgumentException::class.java, failure?.javaClass)
        assertEquals(89, stream.available())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsOversizedBody() {
        BoundedResponseText.read(ByteArray(11).inputStream(), 10)
    }
}
