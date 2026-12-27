package dev.chungjungsoo.gptmobile.studio

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioSubjectMaskTest {
    @Test
    fun topRightSelectionIsAlignedAndIgnoresTheOriginalAlphaChannel() {
        val side = StudioSubjectMask.TOUCH_EDGE
        val pixels = IntArray(side * side) { 0x00ff0080 }
        val input = StudioSubjectMask.touch(pixels, 1f, 0f)
        assertEquals(1f, input[0], 0f)
        assertEquals(0f, input[1], 0f)
        assertEquals(128f / 255f, input[2], 0f)
        assertEquals(0f, input[3], 0f)
        assertEquals(1f, input[side * 4 - 1], 0f)
        assertEquals(0f, input.last(), 0f)
        assertThrows(IllegalArgumentException::class.java) { StudioSubjectMask.touch(pixels, Float.NaN, 0f) }
        assertThrows(IllegalArgumentException::class.java) { StudioSubjectMask.touch(IntArray(1), 1f, 0f) }
    }

    @Test
    fun invalidOrEmptyMasksCannotProduceAnApparentlySuccessfulCutout() {
        val alpha = FloatArray(StudioSubjectMask.TOUCH_EDGE * StudioSubjectMask.TOUCH_EDGE)
        assertThrows(IllegalStateException::class.java) { StudioSubjectMask.matte(alpha) }
        alpha.fill(1f)
        assertThrows(IllegalStateException::class.java) { StudioSubjectMask.matte(alpha) }
        alpha[0] = 0f
        alpha[1] = 0.5f
        val mask = StudioSubjectMask.matte(alpha)
        assertEquals(0, mask[0] ushr 24)
        assertEquals(128, mask[1] ushr 24)
        assertEquals(-1, mask[2])
        alpha[1] = Float.NaN
        assertThrows(IllegalArgumentException::class.java) { StudioSubjectMask.matte(alpha) }
    }

    @Test
    fun deepLabReportsDistinctCategoriesByAreaAndSuppressesTinyFragments() {
        val size = StudioSubjectMask.SCENE_EDGE * StudioSubjectMask.SCENE_EDGE
        val rgb = StudioSubjectMask.scene(IntArray(size) { 0x0000ff00 })
        assertEquals(-1f, rgb[0], 0f)
        assertEquals(1f, rgb[1], 0f)
        val scores = FloatArray(size * 21)
        assertTrue(StudioSubjectMask.labels(scores).isEmpty())
        for (i in 0 until 500) scores[i * 21 + 15] = 3f
        for (i in 500 until 1300) scores[i * 21 + 8] = 2f
        scores[1400 * 21 + 1] = 1f
        assertEquals(listOf("cat", "person"), StudioSubjectMask.labels(scores))
        scores[1] = Float.POSITIVE_INFINITY
        assertThrows(IllegalArgumentException::class.java) { StudioSubjectMask.labels(scores) }
    }

    @Test
    fun graphVerificationRejectsTruncationSubstitutionAndTrailingContent() {
        val model = StudioVisionPack.Graph("graph", 3, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        val output = ByteArrayOutputStream()
        assertTrue(model.verify("abc".byteInputStream(), output))
        assertEquals("abc", output.toString())
        for (wrong in listOf("ab", "acb", "abcd")) assertFalse(model.verify(wrong.byteInputStream()))
    }

    @Test
    fun cutoutUsesOneReferenceAndNoCloudCredentials() {
        val model = StudioDeviceVision.model
        assertFalse(model.cloud)
        assertEquals(StudioRoute.DEVICE, model.route)
        assertEquals(1, model.minReferences)
        assertEquals(1, model.maxReferences)
        assertEquals(listOf(StudioOperation.REMOVE_BACKGROUND), model.operations)
        assertTrue(model.profileUid.isBlank())
        assertEquals(StudioVisionPack.touch.sha256, model.authority)
    }
}
