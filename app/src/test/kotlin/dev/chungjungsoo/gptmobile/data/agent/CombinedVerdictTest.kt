package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedVerdictTest {
    private fun report(vararg checks: CombinedAnswerCheck, complete: Boolean = false, length: String = "MET") =
        CombinedQualityReport(complete = complete, checks = checks.toList(), lengthCompliance = length, wordCount = 40)

    private fun failed(id: String, category: String = "SCOPE", message: String = "") = CombinedAnswerCheck(id, category, "FAIL", message = message)

    @Test fun everyFailureHasOnePlainReasonAndAKnownReportName() {
        val coverage = failed(CombinedVerdict.COVERAGE, message = "The answer deals with 2 of 80 points from 3 replies.")
        val cases = listOf(
            report(length = "UNMET") to (CombinedVerdict.Gap.LENGTH to "LENGTH"),
            report(coverage) to (CombinedVerdict.Gap.COVERAGE to "TOPIC"),
            report(failed("TASK_COVERAGE_UNMET:Nineteenth century")) to (CombinedVerdict.Gap.PERIOD to "TOPIC"),
            report(failed("FINAL_CONFLICT:1", "CONFLICT")) to (CombinedVerdict.Gap.CONFLICT to "OTHER"),
            report() to (CombinedVerdict.Gap.OTHER to "OTHER")
        )
        for ((report, expected) in cases) {
            assertEquals(expected.first, CombinedVerdict.gaps(report).first())
            assertEquals(expected.second, CombinedVerdict.publicGap(report))
            val text = CombinedVerdict.explanation(report)
            assertTrue(text, text.endsWith(".") && !text.contains('_'))
        }
        assertEquals("The answer leaves out: Nineteenth century.", CombinedVerdict.explanation(cases[2].first))
        assertTrue(CombinedVerdict.gaps(report(complete = true)).isEmpty())
    }

    @Test fun historicalDuplicateFailureDoesNotClaimTheUserRequestedAFormat() {
        assertEquals(
            CombinedVerdict.Gap.STRUCTURE,
            CombinedVerdict.gaps(report(failed("DUPLICATE_SENTENCES", "REQUEST"))).first()
        )
        assertEquals(
            CombinedVerdict.Gap.FORMAT,
            CombinedVerdict.gaps(report(failed("ITEM_COUNT_UNMET:2/3", "REQUEST"))).first()
        )
    }

    @Test fun missingWordingLinksNeverLimitTheAnswerButAnUnknownSourceDoes() {
        assertFalse(CombinedVerdict.limits("UNESTABLISHED_CONTRIBUTION_LINK"))
        assertFalse(CombinedVerdict.limits("SOURCE_MAPPING_WORK_LIMIT"))
        assertTrue(CombinedVerdict.limits("UNKNOWN_SOURCE_REFERENCE"))
        assertTrue(CombinedVerdict.limits("COLLECTION_QUORUM_LIMITED"))
    }

    @Test fun theChatShowsAFewLinesInsteadOfOnePerPoint() {
        val points = (1..600).map { failed("${CombinedVerdict.UNRESOLVED_POINT}C1.$it", message = "Point $it") }.toTypedArray()
        val saved = CombinedVerdict.openPoints(report(*points))
        assertEquals(listOf("600 points from the replies have no matching passage."), saved)
        val current = CombinedVerdict.openPoints(report(failed(CombinedVerdict.COVERAGE, message = "Too few points."), *points))
        assertEquals(listOf("Too few points."), current)
        assertTrue(CombinedVerdict.openPoints(report((1..9).map { failed("TOPIC_$it", message = "Topic $it") }.first(), *(2..9).map { failed("TOPIC_$it", message = "Topic $it") }.toTypedArray())).size <= 4)
    }
}
