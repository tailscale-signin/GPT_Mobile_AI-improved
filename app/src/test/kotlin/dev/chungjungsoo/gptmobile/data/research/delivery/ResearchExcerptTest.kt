package dev.chungjungsoo.gptmobile.data.research.delivery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Inputs are shortened captures from the failed run on 28 December 2026. */
class ResearchExcerptTest {
    @Test fun pageFurnitureAndDisclosuresAreNotFindings() {
        assertNull(ResearchExcerpt.of("Contents Get access More \n Get full access to this article \n View all access and purchase options for this article. Get Access \n Cite \n Copy Citation OR \n Download to reference manager"))
        assertNull(
            ResearchExcerpt.of(
                "Click to increase image sizeClick to decrease image size \n Financial & competing interests disclosure \n " +
                    "The authors have no relevant affiliations or financial involvement with any organization. No writing assistance was utilized in the production of this manuscript."
            )
        )
    }

    @Test fun aCutOffOpeningIsSkippedAndTheEndStaysWhole() {
        val text = "ications.\n6. Safety Considerations\nExposure to H2S is a potentially serious health risk and requires strict environmental control. Adverse effects depend on both ambient concentration and duration of exposure. " + "Levels vary between sites and seasons. ".repeat(30)
        val excerpt = requireNotNull(ResearchExcerpt.of(text))
        assertFalse(excerpt.startsWith("ications"))
        assertTrue(excerpt.contains("Exposure to H2S is a potentially serious health risk"))
        assertTrue(excerpt.endsWith("."))
        assertTrue(excerpt.length <= 420)
    }

    @Test fun formulaMarkupIsRemovedWithoutChangingTheMeasurement() {
        val excerpt = requireNotNull(ResearchExcerpt.of("Particle deposition increased on stage S1 (cut off 8.06 µm8.06\\text{\\,}\\mathrm{\\SIUnitSymbolMicro m} ), instead of on the lower stages."))
        assertFalse(excerpt.contains('\\'))
        assertTrue(excerpt, excerpt.contains("cut off 8.06 µm"))
        assertEquals(1, Regex("8\\.06").findAll(excerpt).count())
    }

    @Test fun titlesLoseEscapedTags() {
        assertEquals("Defining the fraction of inspired hydrogen (FiH2)", ResearchExcerpt.title("Defining the fraction of inspired hydrogen (FiH&lt;sub&gt;2&lt;/sub&gt;)"))
        assertEquals("Risk when p < 0.05 and n > 20", ResearchExcerpt.title("Risk when p &lt; 0.05 and n &gt; 20"))
    }

    @Test fun languagesWithoutSpacesAreKept() {
        assertTrue(requireNotNull(ResearchExcerpt.of("水素ガスの吸入は、肝切除後の患者の回復に影響を与える可能性があるが、さらなる研究が必要である。")).startsWith("水素ガス"))
    }
}
