package dev.chungjungsoo.gptmobile.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NumericalClaimCheckTest {
    @Test fun percentagePointsAndRelativeChangesAreDistinct() {
        assertNull(NumericalClaimCheck.failure("From 8% to 10%, an increase of 2 percentage points."))
        assertNull(NumericalClaimCheck.failure("From 8% to 10%, a relative increase of 25%."))
        assertEquals("INCONSISTENT_PERCENTAGE_CHANGE", NumericalClaimCheck.failure("From 8% to 10%, an increase of 2%."))
        assertEquals("INCONSISTENT_PERCENTAGE_CHANGE", NumericalClaimCheck.failure("From 8% to 10%, a decrease of 2 percentage points."))
        assertEquals("UNDEFINED_RELATIVE_CHANGE", NumericalClaimCheck.failure("From 0% to 10%, a relative increase of 100%."))
        assertNull(NumericalClaimCheck.failure("From 10% to 15%, a difference of 5%."))
    }

    @Test fun reportedProportionsUseTheDisplayedPrecision() {
        assertNull(NumericalClaimCheck.failure("1 out of 3 (33.33%)"))
        assertNull(NumericalClaimCheck.failure("2 of 3 (67%)"))
        assertEquals("INCONSISTENT_PROPORTION", NumericalClaimCheck.failure("2 of 3 (66%)"))
        assertEquals("INCONSISTENT_PROPORTION", NumericalClaimCheck.failure("0 of 0 (0%)"))
    }

    @Test fun onlyExplicitArithmeticAndComparableDenominatorsAreRecalculated() {
        assertEquals("INCONSISTENT_ARITHMETIC", NumericalClaimCheck.failure("4 × 9 = 34"))
        assertEquals("INCONSISTENT_ARITHMETIC", NumericalClaimCheck.failure("1 / 0 = 0"))
        assertNull(NumericalClaimCheck.failure("1 / 3 = 0.333\n0.1 + 0.2 = 0.3"))
        assertNull(NumericalClaimCheck.failure("> 2 + 2 = 5\n\n```\n4 × 9 = 34\n```"))
        assertNull(NumericalClaimCheck.failure("From 3.6 to 6.4 per 1,000, an increase of 2.8 per 10,000"))
        assertEquals("INCONSISTENT_RATE_DIFFERENCE", NumericalClaimCheck.failure("From 3.6 to 6.4 per 10,000, an increase of 6.9 per 10,000"))
    }
}
