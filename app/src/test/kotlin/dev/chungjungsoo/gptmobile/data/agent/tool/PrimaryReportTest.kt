package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.repository.ReportEvidence
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PrimaryReportTest {
    private val question = "Is Orion Example dead?"
    private val pages = (1..72).map { number ->
        PrimaryReport.Page(
            number,
            when (number) {
                1 -> "Police report on the death of Orion Example."
                4 -> "Incident summary. The date was recorded in August."
                37 -> "Correction to the date. The incident was in July."
                62 -> "Final disposition. Investigators found no evidence of a crime."
                else -> "Evidence log entry number $number."
            }
        )
    }

    @Test fun singlePageWithoutOffsetsHasAnExactBoundaryButCombinedTextNeverDoes() {
        assertEquals(mapOf(6 to "Findings"), PrimaryReport.split("Findings", 6, 6, emptyList()))
        assertThrows(IllegalArgumentException::class.java) { PrimaryReport.split("Findings", 6, 7, emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { PrimaryReport.split("Findings", 6, 6, listOf(3)) }
    }

    @Test fun legalNameMustBeBoundToTheSubjectBeforeItCanIdentifyAReport() {
        val names = PrimaryReport.aliases(question, "Orion Example, whose real name was Evan Smith, died in July.")
        val record = listOf(PrimaryReport.Page(1, "Report on the death of Evan Smith."))
        assertEquals(setOf("Evan Smith"), names)
        assertEquals(names, PrimaryReport.aliases(question, "Orion Example, whose legal name was Evan Smith, died in July."))
        assertEquals(names, PrimaryReport.aliases(question, "Evan Smith — better known as Orion Example — was a performer."))
        assertTrue(PrimaryReport.aliases(question, "Evan Smith, also known as Orion Exampleton, died.").isEmpty())
        assertNull(PrimaryReport.review(question, 1, record, true))
        assertTrue(requireNotNull(PrimaryReport.review(question, 1, record, true, aliases = names)).complete)
        assertTrue(PrimaryReport.aliases(question, "Orion Example died. His friend, born Evan Smith, was present.").isEmpty())
        assertTrue(PrimaryReport.wantsAll("Please review the full 72-page police report"))
    }

    @Test fun proSelectsTheBuriedOverviewAndDispositionWithContext() {
        val result = requireNotNull(PrimaryReport.review(question, 72, pages, false))
        assertTrue(result.selected.size in 3..6)
        assertTrue(result.selected.containsAll(listOf(1, 4, 61, 62, 63)))
        assertFalse(result.complete)
        assertTrue(result.scope.contains("Selected PDF pages"))
        assertTrue(result.render(4000).contains("[PDF p. 62]"))
    }

    @Test fun ultraScreensEveryPageAndRetainsAMidFileCorrectionEvenInAShortPacket() {
        val result = requireNotNull(PrimaryReport.review(question, 72, pages.shuffled(), true))
        assertEquals((1..72).toList(), result.selected)
        assertTrue(result.complete)
        assertTrue(result.scope.contains("72/72"))
        assertTrue(result.render(250).contains("[PDF p. 37] Correction"))
        assertTrue(result.render(250).contains("[PDF p. 62]"))
        assertEquals("", result.render(5))
    }

    @Test fun proRefocusesOnTheDisputedDateAndKeepsTheExplanation() {
        val museum = (1..72).map { n ->
            PrimaryReport.Page(
                n,
                when (n) {
                    1 -> "North Quay museum report."
                    2 -> "Overview of reopening work."
                    37 -> "Correction to May 12. That was the press preview."
                    51 -> "Ticket log. No public tickets on May 12."
                    64 -> "Conclusion. Doors reopened to visitors on May 14."
                    else -> "Evidence log entry $n."
                }
            )
        }
        val result = requireNotNull(PrimaryReport.review("North Quay museum report. What about May 12?", 72, museum, false))
        assertTrue(result.selected.containsAll(listOf(1, 2, 37, 51, 64)))
        assertTrue(result.render(1000).contains("[PDF p. 37] Correction to May 12. That was the press preview."))
        assertTrue(result.selected.size <= 6)
    }

    @Test fun earlierIncidentIsNotTheRequestedRecord() {
        val record = listOf(PrimaryReport.Page(1, "Orion Example. Date of incident July 13, 2015. Death investigation."))
        assertNull(PrimaryReport.review("Orion Example death investigation 2025", 1, record, true))
    }

    @Test fun anExplicitRequestOverridesSamplingButCannotOverrideMissingPages() {
        val gaps = pages.filterNot { it.number in 37..38 || it.number == 64 }
        val result = requireNotNull(PrimaryReport.review("Read all 72 pages. $question", 72, gaps, false))
        assertEquals(69, result.count)
        assertFalse(result.complete)
        assertTrue(result.scope.contains("unchecked 37–38, 64"))
        assertFalse(result.render(4096).contains("[PDF p. 37]"))
    }

    @Test fun partialPagesOcrAndDamagedTextNeverEarnCoverage() {
        val damaged = pages.map {
            when (it.number) {
                3 -> it.copy(incomplete = true)
                5 -> it.copy(text = "Damaged \uFFFD")
                7 -> it.copy(text = "  ")
                9 -> it.copy(ocr = true)
                else -> it
            }
        }
        val result = requireNotNull(PrimaryReport.review(question, 72, damaged, true))
        assertEquals(listOf(3, 5, 7, 9), result.missing)
        assertTrue(result.render(10000).contains("[Unverified OCR p. 9]"))
        assertFalse(result.complete)
    }

    @Test fun unrelatedReportsDuplicatePagesAndInvalidRangesAreRejected() {
        assertNull(PrimaryReport.review("Is Someone Else dead?", 72, pages, true))
        assertNull(PrimaryReport.review(question, 1, listOf(PrimaryReport.Page(1, "Orion Example civil lawsuit.")), true))
        assertThrows(IllegalArgumentException::class.java) { PrimaryReport.review(question, 72, pages + pages.first(), true) }
        assertThrows(IllegalArgumentException::class.java) { PrimaryReport.split("abcdef", 1, 3, listOf(4, 1, 6)) }
        assertThrows(IllegalArgumentException::class.java) { PrimaryReport.split("abcdef", 1, 3, listOf(2, 4, 5)) }
        assertEquals(mapOf(5 to "A", 6 to "", 7 to "B"), PrimaryReport.split("A\nB", 5, 7, listOf(1, 1, 3)))
    }

    @Test fun aSingleSourceCannotBeCountedTwiceOrTurnIntoAnUnboundedCrawl() {
        val release = "https://police.example.gov/incident-report"
        val pdf = "https://police.example.gov/closing.PDF"
        val article = buildJsonObject {
            put("title", "Investigation complete")
            put("pageText", "The agency released its 72-page police report.")
            put(
                "pageCapture",
                buildJsonObject {
                    put("links", JsonArray(listOf(release, pdf, "$pdf?utm_source=web", "http://other.test/a.pdf", "https://user@other.test/b.pdf", "https://other.test/lawsuit.pdf").map(::JsonPrimitive)))
                }
            )
        }
        assertEquals(listOf(pdf, release), ReportEvidence.leads(question, listOf(article), emptySet(), true))
        assertTrue(ReportEvidence.leads(question, listOf(article), setOf(pdf), false).isEmpty())
        assertTrue(ReportEvidence.leads("Write a song", listOf(article), emptySet(), true).isEmpty())
        assertTrue(ReportEvidence.guidance(listOf(article), question).contains("No direct report review"))
    }

    @Test fun preserveOnlyWholePageLabeledPassagesAndRequireCaptureIdentity() {
        val line = "[PDF p. 62] Final disposition."
        assertEquals(line, ReportEvidence.fit("$line\n[PDF p. 11] Another statement.", line.length + 8))
        fun source(hash: String) = buildJsonObject {
            put("url", "https://agency.test/report.pdf")
            put(
                "pageCapture",
                buildJsonObject {
                    put("citationMetadata", buildJsonObject { put("reportScope", "Selected PDF pages · 5/72") })
                    put("sourceSha256", hash)
                }
            )
        }
        assertNull(ReportEvidence.scope(source("")))
        assertEquals("Selected PDF pages · 5/72", ReportEvidence.scope(source("a".repeat(64))))
    }

    @Test fun proSkipsDisclosureSheetsAndKeepsTheEndOfAMultiPageDisposition() {
        val report = (1..72).map { n ->
            val text = when (n) {
                1 -> "Public record exemptions for confidential material."
                2 -> "Disclosure notices and legal definitions."
                3 -> "Agency Case Master Report. Date initiated in July."
                4 -> "Incident Type: Death investigation of Orion Example."
                7 -> "Conclusion. The first response ended at noon."
                68 -> "Description: Private autopsy report. The reviewer provided a separate opinion."
                70 -> "Description: Case summary/closure. Page 1 of 3"
                71 -> "Narrative continued. The following summarizes the death of Orion Example. Page 2 of 3"
                72 ->
                    "Narrative continued. Investigators found no evidence of anything other than natural causes. " +
                        "There was no evidence of criminal wrongdoing. This case will be closed, non-criminal. Page 3 of 3"
                else -> "Routine supporting record number $n."
            }
            PrimaryReport.Page(n, text)
        }
        val brief = requireNotNull(PrimaryReport.review(question, 72, report, false))
        assertEquals(listOf(3, 4, 68, 70, 71, 72), brief.selected)
        for (review in listOf(brief, requireNotNull(PrimaryReport.review(question, 72, report, true)))) {
            val packet = review.render(600)
            assertTrue(packet.contains("[PDF p. 72]"))
            assertTrue(packet.contains("natural causes"))
            assertTrue(packet.contains("non-criminal"))
        }
    }

    @Test fun aClaimedSectionLengthCannotDisplaceTheRealFindingsOrExceedTheDocument() {
        val report = pages.map {
            if (it.number == 62) it.copy(text = "Conclusion. Evidence is inconclusive. Page 1 of 9999") else it
        }
        val result = requireNotNull(PrimaryReport.review(question, 72, report, false))
        assertTrue(result.selected.containsAll(listOf(61, 62, 63)))
        assertTrue(result.selected.size <= 6 && result.selected.all { it in 1..72 })
    }

    @Test fun scannerDoesNotLetUnverifiedTextIdentifyAnotherPersonOrHideMissingPages() {
        val mixed = listOf(
            PrimaryReport.Page(1, "Official record of an investigation."),
            PrimaryReport.Page(2, "Orion Example death investigation.", ocr = true),
            PrimaryReport.Page(3, ""),
            PrimaryReport.Page(4, "Partial scan.", ocr = true, incomplete = true)
        )
        assertNull(PrimaryReport.review(question, 4, mixed, true))
        val review = requireNotNull(PrimaryReport.review(question, 4, mixed, true, direct = true))
        assertEquals(1, review.count)
        assertFalse(review.complete)
        assertTrue("unverified OCR 2" in review.scope)
        assertTrue("unchecked 3–4" in review.scope)
        assertFalse("[PDF p. 2]" in review.render(1000))
    }
}
