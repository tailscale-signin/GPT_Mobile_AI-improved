package dev.chungjungsoo.gptmobile.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioTechnicalReviewTest {
    @Test fun sparseImagesAreNeverMistakenForEmptyOutput() {
        assertTrue(fullyTransparent(4, 3) { _, row -> row.fill(0x00ffffff) })
        assertFalse(fullyTransparent(4, 3) { y, row -> if (y == 2) row[3] = 0x01000000 })
    }

    @Test fun recommendsOnlyAUniqueCleanSampleWithCompleteCoverage() {
        val clean = reviewStudioPixels(intArrayOf(0xff333333.toInt(), 0xffdddddd.toInt()), 2, 1)
        val blank = reviewStudioPixels(IntArray(2), 2, 1)
        assertEquals("good", preferredStudioCandidate(mapOf("good" to clean, "blank" to blank)))
        assertNull(preferredStudioCandidate(mapOf("good" to clean, "other" to clean)))
        assertNull(preferredStudioCandidate(mapOf("good" to clean, "unknown" to null)))
    }

    @Test fun transparentPixelsAreNotMistakenForBlackContent() {
        val review = reviewStudioPixels(IntArray(16), 4, 4)
        assertTrue(review.largelyTransparent)
        assertEquals(0, review.visiblePixels)
        assertNull(review.darkPercent)
        assertFalse(review.largelyDark)
        assertFalse(review.lowLumaVariation)
    }

    @Test fun uniformDarkAndBrightSamplesAreReportedSeparately() {
        val dark = reviewStudioPixels(IntArray(16) { 0xff000000.toInt() }, 4, 4)
        val bright = reviewStudioPixels(IntArray(16) { 0xffffffff.toInt() }, 4, 4)
        assertTrue(dark.largelyDark)
        assertTrue(bright.largelyBright)
        assertTrue(dark.lowLumaVariation)
        assertTrue(bright.lowLumaVariation)
        assertFalse(dark.largelyTransparent)
        assertFalse(bright.largelyDark)
        assertNotEquals(dark.sampleFingerprint, bright.sampleFingerprint)
    }

    @Test fun mixedContentDoesNotTriggerUniformWarnings() {
        val pixels = IntArray(16) { if (it % 2 == 0) 0xff000000.toInt() else 0xffffffff.toInt() }
        val review = reviewStudioPixels(pixels, 4, 4)
        assertEquals(50, review.darkPercent)
        assertEquals(50, review.brightPercent)
        assertFalse(review.largelyDark)
        assertFalse(review.largelyBright)
        assertFalse(review.lowLumaVariation)
        assertEquals(review.sampleFingerprint, reviewStudioPixels(pixels.copyOf(), 4, 4).sampleFingerprint)
        assertNotEquals(review.sampleFingerprint, reviewStudioPixels(pixels, 2, 8).sampleFingerprint)
    }

    @Test fun invalidOrOversizedSamplesAreRejected() {
        assertTrue(runCatching { reviewStudioPixels(IntArray(129), 129, 1) }.isFailure)
        assertTrue(runCatching { reviewStudioPixels(IntArray(2), 2, 2) }.isFailure)
        assertTrue(runCatching { reviewStudioPixels(IntArray(0), 0, 0) }.isFailure)
    }
}
