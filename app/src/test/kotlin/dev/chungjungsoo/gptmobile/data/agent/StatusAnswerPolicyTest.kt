package dev.chungjungsoo.gptmobile.data.agent

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusAnswerPolicyTest {
    private val policy = StatusAnswerPolicy(Instant.parse("2026-12-26T00:30:00Z").toEpochMilli(), ZoneId.of("America/Toronto"))
    private val draft = "Orion Example died on July 24, 2025. [S1]"
    private val evidence = "[S1] Orion Example collapsed at home and was pronounced dead at a hospital on 24 July 2025."

    @Test fun theAcceptedDeviceDayAndValidCalendarDatesControlTheFutureCheck() {
        assertTrue("2026-12-25" in policy.guidance)
        assertTrue(policy.mistakenFutureClaim(draft, "2025-07-24 is in the future"))
        assertTrue(policy.mistakenFutureClaim("Died Dec. 25th, 2026.", "This date has not yet occurred."))
        assertFalse(policy.mistakenFutureClaim("Died 2026-12-26.", "In the future"))
        assertFalse(policy.mistakenFutureClaim("Died February 30, 2025.", "In the future"))
        assertFalse(policy.mistakenFutureClaim(draft, "A source predicts a future event on 2028-01-10."))
    }

    @Test fun aReportDateAndInventedSourceCannotReplaceTheEventAndItsSource() {
        val article = "$evidence Updated July 25, 2025."
        assertEquals("CORRECTION_DATE_LOST", policy.correctionConflict(draft, "He died on July 25, 2025. [S1]", article))
        assertEquals("CORRECTION_UNOBSERVED_SOURCE", policy.correctionConflict(draft, "He died on July 24, 2025. [S9]", article))
        assertNull(policy.correctionConflict(draft, "He died July 23, 2025. [S2]", "$article [S2] Correction. He died on July 23, 2025."))
        assertFalse(policy.qualifiedHistoricalAnswer("I cannot verify this live. From memory he died. The report was published July 25, 2025."))
    }

    @Test fun supportedDetailsSurviveUnfoundedReversalsButCanBeCorrectedFromPassages() {
        assertEquals("CORRECTION_CITATIONS_LOST", policy.correctionConflict(draft, draft.substringBefore(" ["), evidence))
        assertEquals("CORRECTION_DATE_LOST", policy.correctionConflict(draft, "He died. [S1]", evidence))
        assertEquals("CORRECTION_STATUS_CONFLICT", policy.correctionConflict(draft, "He is alive. [S1]", evidence))
        assertEquals("CORRECTION_PLACE_CONFLICT", policy.correctionConflict(draft, "He died at home on July 24, 2025. [S1]", evidence))
        assertEquals("CORRECTION_FUTURE_EVENT", policy.correctionConflict(draft, "He died on July 24, 2027. [S1]", evidence))
        assertNull(policy.correctionConflict(draft, "He was pronounced dead at a hospital on 2025-07-24. [S1]", evidence))
        assertNull(policy.correctionConflict(draft, "The report was a hoax. [S2]", "[S2] This report was a hoax."))
    }

    @Test fun incompleteStatusAnswersAreFlaggedOnlyWhenAnEventDateIsExplicitAndUnique() {
        assertTrue(policy.missingSupportedEventDate("He died on July 24 at age 71. [S1]", evidence))
        assertTrue(policy.missingSupportedEventDate("He died. [S1]", evidence))
        assertFalse(policy.missingSupportedEventDate(draft, evidence))
        assertFalse(policy.missingSupportedEventDate("He died. [S1]", "[S1] Published July 24, 2025. He died."))
        assertFalse(policy.missingSupportedEventDate("He died. [S1]", "$evidence [S2] Correction. He died July 23, 2025."))
        assertFalse(policy.missingSupportedEventDate("He is alive. [S1]", evidence))
    }

    @Test fun publicationDateDoesNotSatisfyEventDateAndNegationIsNotAnAffirmation() {
        assertTrue(policy.missingSupportedEventDate("He died. Published July 24, 2025. [S1]", evidence))
        assertFalse(policy.missingSupportedEventDate("He has not died. [S1]", evidence))
    }

    @Test fun explicitAgeIsPreservedWithoutConfusingNumbersOrConflictingAges() {
        val source = "$evidence He died at age 71."
        val complete = "He died on July 24, 2025, at age 71. [S1]"
        assertTrue(policy.missingSupportedAge(draft, source))
        assertFalse(policy.missingSupportedAge(complete, source))
        assertFalse(policy.missingSupportedAge(draft, "$evidence He died at 71 Main Street."))
        assertFalse(policy.missingSupportedAge(draft, "$source He died aged 72."))
        assertFalse(policy.missingSupportedAge("He has not died. [S1]", source))
        assertEquals("CORRECTION_AGE_LOST", policy.correctionConflict(complete, draft, source))
        assertNull(policy.correctionConflict(draft, complete, source))
    }
}
