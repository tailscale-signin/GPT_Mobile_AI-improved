package dev.chungjungsoo.gptmobile.data.agent

import java.security.MessageDigest
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class ReplayUtf8Test {
    @Test fun byteCountAndDigestMatchTheOriginalEncoderAcrossChunkBoundaries() {
        val values = listOf(
            "",
            "ASCII",
            "éã漢字😀",
            "\uD800",
            "\uDC00",
            "\uD800\uD800\uDC00",
            "x".repeat(8191) + "😀",
            "x".repeat(8191) + "\uD800x",
            "x".repeat(8191) + "\uDC00",
            "😀".repeat(10000),
            "x".repeat(8 * 1024 * 1024)
        )
        values.forEach(::assertParity)
        val random = Random(42)
        repeat(256) {
            assertParity(CharArray(random.nextInt(0, 20000)) { random.nextInt(0, 65536).toChar() }.concatToString())
        }
    }

    private fun assertParity(value: String) {
        val original = value.toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it) }
        val observed = ReplayUtf8.observe(value)
        assertEquals(original.size.toLong(), observed.bytes)
        assertEquals(digest, observed.sha256)
        assertEquals(original.size.toLong(), ReplayUtf8.byteCount(value))
        assertEquals(((original.size.toLong() + 2) / 3).toInt(), ReplayUtf8.estimate(value))
    }
}
