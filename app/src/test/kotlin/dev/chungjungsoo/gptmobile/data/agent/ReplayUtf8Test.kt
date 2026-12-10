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

    @Test fun joinedByteCountMatchesEncoderWithoutBuildingTheJoinedPayload() {
        val values = listOf(
            "",
            "ASCII",
            "漢字🚀",
            "\uD83D",
            "\uDE80",
            "\uD83D\uD83D",
            "\uDE80\uDE80",
            "x".repeat(8191) + "\uD83D",
            "\uDE80" + "x".repeat(8192)
        )
        for (first in values) {
            for (second in values) {
                assertEquals((first + second).toByteArray(Charsets.UTF_8).size.toLong(), ReplayUtf8.joinedByteCount(first, second))
            }
        }
        val random = Random(42)
        repeat(1024) {
            val first = CharArray(random.nextInt(0, 4096)) { random.nextInt(0, 65536).toChar() }.concatToString()
            val second = CharArray(random.nextInt(0, 4096)) { random.nextInt(0, 65536).toChar() }.concatToString()
            assertEquals((first + second).toByteArray(Charsets.UTF_8).size.toLong(), ReplayUtf8.joinedByteCount(first, second))
        }
        val large = "x".repeat(8 * 1024 * 1024)
        assertEquals((large + "🚀").toByteArray(Charsets.UTF_8).size.toLong(), ReplayUtf8.joinedByteCount(large, "🚀"))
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
