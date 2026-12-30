package dev.chungjungsoo.gptmobile.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StudioImagePricingTest {
    private val model = StudioModel(StudioRoute.OPENROUTER, "vendor/image", "Image", maxCount = 4, maxReferences = 2)

    @Test fun matchingTiersAndReferenceCharges() {
        val prices = studioDocument(
            """{"pricing":[{"billable":"output_image","unit":"image","cost_usd":0.05,"variant":"2k"},{"billable":"output_image","unit":"image","cost_usd":0.12,"variant":"4k"},{"billable":"input_reference","unit":"image","cost_usd":0.01}]}"""
        ).verifiedImagePriceLines()
        val renderer = model.copy(imagePricing = prices)
        val estimate = renderer.estimateImageCharges(2, 1, "4K")
        assertEquals("0.24", estimate.outputUsd?.toPlainString())
        assertEquals("0.01", estimate.referenceUsd?.toPlainString())
        assertEquals("0.25", estimate.knownSubtotal?.toPlainString())
        assertNull(renderer.estimateImageCharges(2, 1, "").outputUsd)
        assertNull(renderer.estimateImageCharges(5, 1, "4K").knownSubtotal)
    }

    @Test fun tokenChargesRemainUnknown() {
        val renderer = model.copy(
            imagePricing = listOf(
                StudioImagePriceLine("output_image", "image", "0.05"),
                StudioImagePriceLine("input_reference", "token", "0.00001")
            )
        )
        val estimate = renderer.estimateImageCharges(1, 1, "2K")
        assertEquals("0.05", estimate.outputUsd?.toPlainString())
        assertNull(estimate.referenceUsd)
    }

    @Test fun scheduleRevisionIncludesReferenceCosts() {
        val first = studioDocument("""{"pricing":[{"billable":"output_image","unit":"image","cost_usd":"0.050","variant":"2K"},{"billable":"input_reference","unit":"image","cost_usd":0.01}]}""")
        val reordered = studioDocument("""{"pricing":[{"billable":"input_reference","unit":"image","cost_usd":0.01},{"billable":"output_image","unit":"image","cost_usd":0.05,"variant":"2k"}]}""")
        val changed = studioDocument("""{"pricing":[{"billable":"input_reference","unit":"image","cost_usd":0.02},{"billable":"output_image","unit":"image","cost_usd":0.05,"variant":"2k"}]}""")
        assertEquals(first.verifiedImagePriceLines().imagePriceFingerprint(), reordered.verifiedImagePriceLines().imagePriceFingerprint())
        assertNotEquals(first.verifiedImagePriceLines().imagePriceFingerprint(), changed.verifiedImagePriceLines().imagePriceFingerprint())
    }

    @Test fun sortingUsesTheRequestedTierRatherThanTheCheapestUnrelatedTier() {
        val first = model.copy(
            id = "vendor/first",
            imagePricing = listOf(
                StudioImagePriceLine("output_image", "image", "0.01", "2k"),
                StudioImagePriceLine("output_image", "image", "0.20", "4k")
            )
        )
        val second = model.copy(
            id = "vendor/second",
            imagePricing = listOf(StudioImagePriceLine("output_image", "image", "0.10", "4k"))
        )
        val unknown = model.copy(id = "vendor/unknown")
        assertEquals(listOf(second, first, unknown), listOf(first, unknown, second).sortByRequestedImagePrice("4K"))
        assertEquals(listOf(first, unknown, second), listOf(first, unknown, second).sortByRequestedImagePrice("2K"))
        assertEquals("4K", first.copy(resolutions = listOf("4K", "1K", "2K")).imageResolutionLabel)
    }
}
