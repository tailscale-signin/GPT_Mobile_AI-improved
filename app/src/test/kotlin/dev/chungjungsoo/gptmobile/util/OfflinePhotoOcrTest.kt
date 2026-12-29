package dev.chungjungsoo.gptmobile.util

import java.io.EOFException
import java.lang.reflect.Modifier
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflinePhotoOcrTest {
    @Test
    fun imageScalingNeverUpsamplesOrProducesAnEmptyDimension() {
        assertEquals(640 to 320, OfflinePhotoOcr.targetSize(640, 320))
        assertEquals(1600 to 800, OfflinePhotoOcr.targetSize(2048, 1024))
        assertEquals(800 to 1600, OfflinePhotoOcr.targetSize(1024, 2048))
        assertEquals(1 to 1600, OfflinePhotoOcr.targetSize(1, 8192))
        assertThrows(IllegalArgumentException::class.java) { OfflinePhotoOcr.targetSize(0, 50) }
    }

    @Test
    fun modelsMustMatchBothTheirSizeAndDigest() {
        val sha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        fun verify(bytes: String) = OfflinePhotoOcr.verifiedBytes(bytes.byteInputStream(), 3, sha256)
        assertEquals("abc", verify("abc").decodeToString())
        assertThrows(EOFException::class.java) { verify("ab") }
        assertThrows(IllegalStateException::class.java) { verify("abd") }
        assertThrows(IllegalStateException::class.java) { verify("abcd") }
    }

    @Test
    fun malformedOrExcessiveOutputInvalidatesTheWholeScan() {
        val good = "0\t10\t640\t70\t  Café 48.6%\u202e "
        val expected = OfflinePhotoOcr.Line(0, 10, 640, 70, "Café 48.6%")
        assertEquals(listOf(expected), OfflinePhotoOcr.lines(arrayOf(good, "1\t2\t3\t4\t  "), 640, 80))
        for (bad in listOf("0\t1\t2", "-1\t3\t4\t5\tx", "1\t2\t641\t3\tx", "0\t5\t8\t5\tx", "2\t2\t2\t7\tx", good + "x".repeat(2048))) {
            assertThrows(IllegalArgumentException::class.java) { OfflinePhotoOcr.lines(arrayOf(good, bad), 640, 80) }
        }
        assertThrows(IllegalArgumentException::class.java) { OfflinePhotoOcr.lines(Array(513) { good }, 640, 80) }
        assertThrows(IllegalArgumentException::class.java) { OfflinePhotoOcr.lines(Array(100) { good + "x".repeat(1000) }, 640, 80) }
    }

    @Test
    fun partialScansRetainValidatedRowsAndNeverSilentlyLoseTheWarning() {
        val row = "1\t2\t30\t40\tExample"
        val scan = OfflinePhotoOcr.transcript(arrayOf("!partial", row), 50, 50)
        assertTrue(scan.incomplete)
        assertEquals("Example", scan.lines.single().text)
        assertTrue(!OfflinePhotoOcr.transcript(arrayOf(row), 50, 50).incomplete)
        for (bad in listOf(arrayOf("!partial"), arrayOf(row, "!partial"), arrayOf("!partial", row, "bad"))) {
            assertThrows(IllegalArgumentException::class.java) { OfflinePhotoOcr.transcript(bad, 50, 50) }
        }
    }

    @Test
    fun cancellationLeavesNativeWorkInChargeOfItsSlotUntilItExits() = runBlocking {
        val worker = OfflineOcrWorker()
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val scan = async(start = CoroutineStart.UNDISPATCHED) {
            worker.run(10_000, waitForSlot = true) {
                entered.complete(Unit)
                check(release.await(8, TimeUnit.SECONDS))
                "late data"
            }
        }
        try {
            withTimeout(3_000) { entered.await() }
            withTimeout(3_000) { scan.cancelAndJoin() }
            assertNull(worker.run(500, waitForSlot = false) { "another chart" })
            assertNull(worker.run(30, waitForSlot = true) { "queued scan" })
        } finally {
            release.countDown()
        }
        assertEquals("fresh", worker.run(3_000, waitForSlot = true) { "fresh" })
    }

    @Test
    fun kotlinExposesTheExactPrivateStaticJniContract() {
        val native = OfflinePhotoOcr::class.java.getDeclaredMethod(
            "recognize",
            IntArray::class.java,
            Integer.TYPE,
            Integer.TYPE,
            ByteArray::class.java,
            ByteArray::class.java
        )
        assertTrue(Modifier.isStatic(native.modifiers) && Modifier.isNative(native.modifiers) && Modifier.isPrivate(native.modifiers))
        assertEquals(Array<String>::class.java, native.returnType)
    }
}
