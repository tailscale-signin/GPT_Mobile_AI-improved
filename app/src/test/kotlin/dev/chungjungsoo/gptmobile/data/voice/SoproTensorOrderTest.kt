package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoproTensorOrderTest {
    @Test
    fun sameSizeTensorsRetainExplicitSignatureIdentity() {
        val order = SoproTensorOrder.permutation(
            listOf(SoproTensorSlot(0, "args_2", 12), SoproTensorSlot(1, "args_0", 12), SoproTensorSlot(2, "args_1", 1)),
            "args_",
            listOf(12, 1, 12)
        )
        assertEquals(listOf(2, 0, 1), order)
    }

    @Test
    fun duplicateNamesIndicesWrongSizesAndUnknownNamesFailClosed() {
        val bad = listOf(
            listOf(SoproTensorSlot(0, "args_0", 12), SoproTensorSlot(1, "args_0", 12)),
            listOf(SoproTensorSlot(0, "args_0", 12), SoproTensorSlot(0, "args_1", 12)),
            listOf(SoproTensorSlot(0, "args_0", 11), SoproTensorSlot(1, "args_1", 12)),
            listOf(SoproTensorSlot(0, "args_0", 12), SoproTensorSlot(1, "unknown", 12))
        )
        for (slots in bad) {
            assertTrue(runCatching { SoproTensorOrder.permutation(slots, "args_", listOf(12, 12)) }.exceptionOrNull() is IllegalArgumentException)
        }
    }
}
