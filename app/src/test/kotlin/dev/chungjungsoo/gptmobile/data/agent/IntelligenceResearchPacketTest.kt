package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceResearchPacketTest {
    @Test fun shortFocusedReviewDeduplicatesWithoutLosingCitedIdentity() {
        val first = "[S1] https://agency.test/a\nSame evidence.\n"
        val cited = first.replace("[S1]", "[S2]")
        val conflict = "[S3] https://agency.test/b\nCorrection to the estimate.\n"
        val selected = IntelligenceResearchPacket.reviewContext("estimate", first + cited + conflict, "Claim [S2]", 8000, true)
        assertEquals(cited + conflict, selected)
    }

    @Test fun relevantIndependentHostsCanDisplaceRepeatedReports() {
        val rows = listOf(
            IntelligenceResearchPacket.Observation("battery results https://a.example/one", true),
            IntelligenceResearchPacket.Observation("battery results https://a.example/two", true),
            IntelligenceResearchPacket.Observation("battery results https://b.example/three", true)
        )
        assertEquals(listOf(0, 2), IntelligenceResearchPacket.select("battery results", rows, 2))
    }

    @Test fun distinctRelevantDetailsDisplaceRepeatedReportsFromTheSameHost() {
        val rows = listOf(
            IntelligenceResearchPacket.Observation("battery study capacity measured 60 watt hours https://a.example/a", true),
            IntelligenceResearchPacket.Observation("battery study capacity measured 60 watt hours https://a.example/b", true),
            IntelligenceResearchPacket.Observation("battery study thermal cycling reduced lifetime https://a.example/c", true)
        )
        assertEquals(listOf(0, 2), IntelligenceResearchPacket.select("battery study", rows, 2))
    }

    @Test fun failedAcquisitionDoesNotConsumeTopicOrHostCoverage() {
        val rows = listOf(
            IntelligenceResearchPacket.Observation("battery study https://a.example/error", false),
            IntelligenceResearchPacket.Observation("battery study https://a.example/report", true),
            IntelligenceResearchPacket.Observation("battery study https://b.example/report", true)
        )
        assertEquals(listOf(0, 1), IntelligenceResearchPacket.select("battery study", rows, 2))
    }

    @Test fun urlPathsAndUnrelatedLongPagesDoNotCountAsNovelEvidence() {
        val rows = listOf(
            IntelligenceResearchPacket.Observation("battery study capacity https://a.example/one", true),
            IntelligenceResearchPacket.Observation("battery study capacity https://a.example/very-long-path-with-many-words", true),
            IntelligenceResearchPacket.Observation("battery study thermal https://a.example/two", true)
        )
        assertEquals(listOf(0, 2), IntelligenceResearchPacket.select("battery study", rows, 2))
        val unrelated = listOf(
            IntelligenceResearchPacket.Observation("battery study", true),
            IntelligenceResearchPacket.Observation("unrelated material ".repeat(100) + "https://b.example/one https://c.example/two", true)
        )
        assertEquals(listOf(0), IntelligenceResearchPacket.select("battery study", unrelated, 1))
        val many = (0..120).map { IntelligenceResearchPacket.Observation("battery study $it", true) }
        assertEquals(96, IntelligenceResearchPacket.select("battery study", many, 200).size)
    }

    @Test fun failuresRemainVisibleAndSelectionIsBounded() {
        val rows = listOf(
            IntelligenceResearchPacket.Observation("access denied", false),
            IntelligenceResearchPacket.Observation("thermal results", true)
        )
        assertEquals(listOf(1), IntelligenceResearchPacket.select("thermal results", rows, 1))
        assertTrue(IntelligenceResearchPacket.select("thermal", rows, 0).isEmpty())
        assertEquals(2, IntelligenceResearchPacket.select("thermal", rows, 1000).distinct().size)
    }

    @Test fun failedReadsCannotCrowdOutEvidenceOrRepeatWithoutBound() {
        val rows = listOf(
            IntelligenceResearchPacket.Observation("timeout", false),
            IntelligenceResearchPacket.Observation("DNS failed", false),
            IntelligenceResearchPacket.Observation("rate limited", false),
            IntelligenceResearchPacket.Observation("battery results capacity", true),
            IntelligenceResearchPacket.Observation("battery results durability", true)
        )
        assertEquals(listOf(3), IntelligenceResearchPacket.select("battery results", rows, 1))
        assertEquals(listOf(0, 3, 4), IntelligenceResearchPacket.select("battery results", rows, 3))
        assertEquals(listOf(0, 1), IntelligenceResearchPacket.select("battery", rows.take(3), 12))
    }

    @Test fun researchReviewKeepsTheCitedRecordAndApplicableCorrectionBeforeUncitedRepetitions() {
        val rows = listOf(
            IntelligenceResearchPacket.Observation("Battery study capacity voltage energy duration laboratory testing https://c.example/other", true),
            IntelligenceResearchPacket.Observation("Battery study estimate 80 https://a.example/original", true),
            IntelligenceResearchPacket.Observation("Correction: battery study estimate revised to 60 https://b.example/update", true),
            IntelligenceResearchPacket.Observation("Updated itinerary https://d.example/unrelated", true)
        )
        val choice = IntelligenceResearchPacket.select("battery study", rows, 2, "Estimate 80 [source](https://a.example/original)")
        assertEquals(setOf(1, 2), choice.toSet())
        assertEquals(listOf(2), IntelligenceResearchPacket.select("battery study", rows, 1, "https://a.example/Original"))
    }

    @Test fun repeatedFailureTextDoesNotCrowdOutADifferentAcquisitionGap() {
        val rows = listOf("timed out", "timed out", "payment required").map { IntelligenceResearchPacket.Observation(it, false) }
        assertEquals(listOf(0, 2), IntelligenceResearchPacket.select("battery study", rows))
    }

    @Test fun unrelatedAndDuplicateReportsDoNotFillRemainingSlots() {
        val rows = listOf(
            IntelligenceResearchPacket.Observation("battery study capacity 60 https://a.example/one", true),
            IntelligenceResearchPacket.Observation("battery study capacity 60 https://a.example/two", true),
            IntelligenceResearchPacket.Observation("unrelated travel guide https://b.example/one", true),
            IntelligenceResearchPacket.Observation("battery study thermal results https://c.example/one", true)
        )
        assertEquals(setOf(0, 3), IntelligenceResearchPacket.select("battery study", rows, 8).toSet())
    }

    @Test fun identicalReportsFromDifferentHostsRemainAvailableForReview() {
        val rows = listOf(
            IntelligenceResearchPacket.Observation("battery study capacity 60 https://a.example/one", true),
            IntelligenceResearchPacket.Observation("battery study capacity 60 https://b.example/one", true)
        )
        assertEquals(listOf(0, 1), IntelligenceResearchPacket.select("battery study", rows, 2))
    }

    @Test fun paraphrasedEvidenceRemainsEligibleWhenNoQueryTermsMatch() {
        val rows = listOf(
            IntelligenceResearchPacket.Observation("storage measured sixty watt hours https://a.example/one", true)
        )
        assertEquals(listOf(0), IntelligenceResearchPacket.select("battery capacity", rows, 2))
    }

    @Test fun shortNumericFindingsContributeNovelty() {
        val rows = listOf(
            IntelligenceResearchPacket.Observation("battery capacity 60 https://a.example/a", true),
            IntelligenceResearchPacket.Observation("battery capacity 60 https://a.example/b", true),
            IntelligenceResearchPacket.Observation("battery capacity 80 https://a.example/c", true)
        )
        assertEquals(listOf(0, 2), IntelligenceResearchPacket.select("battery capacity", rows, 2))
    }

    @Test fun boundedScanDoesNotPresentAnIncompleteCorrection() {
        val text = "Battery estimate was 80 percent. Correction: " + "unrelated ".repeat(5000)
        assertEquals("", IntelligenceResearchPacket.excerpt("battery estimate", text, 100))
    }

    @Test fun multilingualTermsAndStableTiesAreSupported() {
        val rows = listOf(
            IntelligenceResearchPacket.Observation("informe energía", true),
            IntelligenceResearchPacket.Observation("informe energía", true),
            IntelligenceResearchPacket.Observation("unrelated", true)
        )
        assertEquals(listOf(0, 1), IntelligenceResearchPacket.select("informe energía", rows, 2))
    }

    @Test fun laterRelevantPassagesAndCorrectionsSurviveFitting() {
        val text = "A long introduction about unrelated scenery. ".repeat(15) +
            "The battery estimate was 80 percent. The estimate was later corrected to 60 percent."
        val excerpt = IntelligenceResearchPacket.excerpt("battery estimate", text, 110)
        assertTrue(excerpt.length <= 110)
        assertTrue(excerpt.contains("80 percent"))
        assertTrue(excerpt.contains("60 percent"))
    }

    @Test fun correctionThatCannotFitDoesNotLeaveUnqualifiedClaim() {
        val text = "The battery estimate was 80 percent. Correction: the estimate was 60 percent."
        assertEquals("", IntelligenceResearchPacket.excerpt("battery estimate", text, 40))
    }

    @Test fun reviewPrioritizesPassagesCheckingTheDraft() {
        val text = "Battery colors vary widely. Battery capacity measured 60 watt hours. Battery colors vary widely."
        val excerpt = IntelligenceResearchPacket.excerpt("battery", text, 50, "Capacity measured 60 watt hours")
        assertTrue(excerpt.contains("60 watt hours"))
        assertTrue(!excerpt.contains("colors"))
    }

    @Test fun noMatchPrefixDoesNotSplitSurrogatePairs() {
        val excerpt = IntelligenceResearchPacket.excerpt("unrelated", "a😀b", 2)
        assertEquals("a", excerpt)
    }

    @Test fun statusDetailsSurviveReaderWriterAndReviewerCompaction() {
        val task = "Is Orion Example dead?"
        val generic = "Orion Example is dead, according to reports about Orion Example."
        val decisive = "Orion Example died on July 24, 2025, aged 71."
        val cause = "Orion Example died from a heart attack, according to the medical examiner."
        val unrelated = "Another Person died on May 12, 2024, aged 80."
        val text = listOf(generic, generic, unrelated, decisive, cause).joinToString(" ")
        val limit = decisive.length + cause.length + 8
        val reader = dev.chungjungsoo.gptmobile.data.agent.tool.PassageSelection(task).excerpt(text, limit).orEmpty()
        val writer = dev.chungjungsoo.gptmobile.data.repository.AppAssistedSearch.pageExcerpt(task, text, limit)
        val reviewer = IntelligenceResearchPacket.excerpt(task, text, limit, generic)
        for (packet in listOf(reader, writer, reviewer)) {
            assertTrue(packet, decisive in packet)
            assertTrue(packet, cause in packet)
            assertTrue(packet, unrelated !in packet)
            assertTrue(packet.length <= limit)
        }
    }

    @Test fun materialStatusBonusIsSubjectBoundAndDoesNotChangeOtherQuestions() {
        val policy = dev.chungjungsoo.gptmobile.data.agent.tool.PassageSelection
        val subject = policy.statusSubjectTerms("Is Orion Example dead?")
        assertTrue(subject.isNotEmpty())
        assertTrue(policy.statusMaterialScore("Orion Example died on July 24, 2025, aged 71.", subject) > 0)
        assertEquals(0, policy.statusMaterialScore("Orion Else died on July 24, 2025, aged 71.", subject))
        assertTrue(policy.statusSubjectTerms("Compare battery performance").isEmpty())
    }

    @Test fun decisiveStatusRecordSurvivesWholeObservationSelection() {
        val task = "Is Orion Example dead?"
        val rows = listOf(
            IntelligenceResearchPacket.Observation("Orion Example is dead. Interviews biography wrestling career tributes family legacy. https://a.example/news", true),
            IntelligenceResearchPacket.Observation("Orion Example died on July 24, 2025, aged 71. https://b.example/report", true)
        )
        assertEquals(listOf(1), IntelligenceResearchPacket.select(task, rows, 1))
    }

    @Test fun materialDateInAnotherSentenceDoesNotPromoteGenericReport() {
        val task = "Is Orion Example dead?"
        val rows = listOf(
            IntelligenceResearchPacket.Observation("Orion Example is dead. Another Person died on July 24, 2025, aged 71. https://a.example/news", true),
            IntelligenceResearchPacket.Observation("Orion Example died on August 1, 2025. https://b.example/report", true)
        )
        assertEquals(listOf(1), IntelligenceResearchPacket.select(task, rows, 1))
    }

    @Test fun decisiveStatusSourceSurvivesWholeRecordReviewBudget() {
        val generic = "[S1] https://a.example/news\nOrion Example is dead. Interviews biography wrestling career tributes family legacy.\n"
        val decisive = "[S2] https://b.example/report\nOrion Example died on July 24, 2025, aged 71.\n"
        val selected = IntelligenceResearchPacket.reviewContext(
            "Is Orion Example dead?",
            generic + decisive,
            "Orion Example is dead.",
            generic.length,
            true
        )
        assertEquals(decisive, selected)
    }

    @Test fun serializedReviewBudgetRetainsMaterialSentenceDespiteEscapedMetadataAndText() {
        val decisive = "Orion Example died on July 24, 2025, aged 71."
        val noisy = "Orion Example report " + "\\".repeat(270) + " end."
        val text = "$noisy $decisive"
        val limit = 460
        fun encode(source: String) = kotlinx.serialization.json.buildJsonObject {
            put("metadata", kotlinx.serialization.json.JsonPrimitive("\\".repeat(65)))
            put("content", kotlinx.serialization.json.JsonPrimitive(source))
        }.toString()
        val row = requireNotNull(IntelligenceResearchPacket.fitSerializedExcerpt("Is Orion Example dead?", text, limit, "", ::encode))
        val decoded = kotlinx.serialization.json.Json.parseToJsonElement(row) as kotlinx.serialization.json.JsonObject
        assertTrue(row.length <= limit)
        assertTrue((decoded["content"] as kotlinx.serialization.json.JsonPrimitive).content.contains(decisive))
    }

    @Test fun serializedReviewBudgetOmitsUnpairedCorrectionInsteadOfUsingRawPrefix() {
        val text = "The trial lasted 42 weeks. Correction: the original report was wrong " + "and the corrected duration remains under review ".repeat(30) + "."
        fun encode(source: String) = kotlinx.serialization.json.JsonPrimitive(source).toString()
        val row = IntelligenceResearchPacket.fitSerializedExcerpt("Research the trial duration", text, 120, "", ::encode)
        assertEquals(encode(""), row)
        assertEquals(null, IntelligenceResearchPacket.fitSerializedExcerpt("Research the trial duration", text, 1, "", ::encode))
    }

    @Test fun structuredSearchReviewSkipsOversizedRecordAndPreservesLaterMaterialRecord() {
        val oversized = buildJsonObject {
            put("url", "https://a.example/long")
            put("snippet", "Orion Example report. ".repeat(500))
        }
        val material = buildJsonObject {
            put("url", "https://b.example/Exact-Report")
            put("snippet", "Orion Example died on July 24, 2025, aged 71.")
            put("publishedDate", "2025-07-25")
        }
        val input = buildJsonObject {
            put("results", JsonArray(listOf(oversized, material)))
            put("merge", buildJsonObject { put("partial", true) })
        }
        fun encode(source: String) = JsonPrimitive(source).toString()
        val encoded = requireNotNull(IntelligenceResearchPacket.fitSerializedSearchRecords("Is Orion Example dead?", input, 480, "", ::encode))
        val decoded = Json.parseToJsonElement((Json.parseToJsonElement(encoded) as JsonPrimitive).content) as JsonObject
        assertTrue(encoded.length <= 480)
        assertEquals(JsonPrimitive(true), decoded["originalEnvelopeOmitted"])
        assertEquals(JsonPrimitive(true), decoded["originalPartial"])
        assertEquals(JsonPrimitive(2), decoded["originalSourceCount"])
        assertEquals(JsonPrimitive(1), decoded["omittedSourceCount"])
        assertEquals(JsonArray(listOf(material)), decoded["sources"])
    }

    @Test fun structuredSearchReviewDoesNotCutRecordsOrInventSources() {
        val record = buildJsonObject {
            put("url", "https://a.example/correction")
            put("snippet", "The trial lasted 42 weeks. Correction: this was wrong. " + "The revised duration remains disputed. ".repeat(100))
        }
        val input = buildJsonObject { put("sources", JsonArray(listOf(record))) }
        fun encode(source: String) = JsonPrimitive(source).toString()
        val complete = IntelligenceResearchPacket.fitSerializedSearchRecords("Research the trial duration", input, 20_000, "", ::encode)
        assertEquals(encode(input.toString()), complete)
        val compact = requireNotNull(IntelligenceResearchPacket.fitSerializedSearchRecords("Research the trial duration", input, 300, "", ::encode))
        val decoded = Json.parseToJsonElement((Json.parseToJsonElement(compact) as JsonPrimitive).content) as JsonObject
        assertEquals(JsonPrimitive(1), decoded["omittedSourceCount"])
        assertEquals(JsonArray(emptyList()), decoded["sources"])
        assertEquals(null, IntelligenceResearchPacket.fitSerializedSearchRecords("Research the trial duration", input, 1, "", ::encode))
        assertEquals(null, IntelligenceResearchPacket.fitSerializedSearchRecords("Research the trial duration", buildJsonObject { put("other", "not a search result") }, 1000, "", ::encode))
    }

    @Test fun oversizedCapturedPageRetainsMaterialPassagesAndExactMetadata() {
        val decisive = "Orion Example died on July 24, 2025, aged 71."
        val page = "Unrelated background about local scenery. ".repeat(200) + decisive
        val record = buildJsonObject {
            put("url", "https://a.example/Exact-Report?ref=A")
            put("title", "Orion Example report")
            put("publishedDate", "2025-07-25")
            put("snippet", "A family representative confirmed the report.")
            put("pageText", page)
            put("partial", true)
        }
        val input = buildJsonObject { put("sources", JsonArray(listOf(record))) }
        fun encode(source: String) = JsonPrimitive(source).toString()
        val row = requireNotNull(IntelligenceResearchPacket.fitSerializedSearchRecords("Is Orion Example dead?", input, 1200, "", ::encode))
        val decoded = Json.parseToJsonElement((Json.parseToJsonElement(row) as JsonPrimitive).content) as JsonObject
        assertTrue(row.length <= 1200)
        assertEquals(JsonPrimitive(0), decoded["omittedSourceCount"])
        assertEquals(JsonPrimitive(1), decoded["excerptedSourceCount"])
        val selected = (decoded["sources"] as JsonArray).single() as JsonObject
        for (field in listOf("url", "title", "publishedDate", "snippet", "partial")) {
            assertEquals(record[field], selected[field])
        }
        assertEquals(JsonPrimitive(true), selected["reviewPageTextExcerpt"])
        assertEquals(JsonPrimitive(page.length), selected["reviewOriginalPageTextCharacters"])
        assertTrue((selected["pageText"] as JsonPrimitive).content.contains(decisive))
        assertEquals(JsonPrimitive(page), record["pageText"])
    }

    @Test fun oversizedCapturedPageDoesNotFallBackToUnpairedClaimOrFailedCapture() {
        val page = "The trial lasted 42 weeks. Correction: the original report was wrong " +
            "and the corrected duration remains under review ".repeat(100) + "."
        val record = buildJsonObject {
            put("url", "https://a.example/correction")
            put("pageText", page)
        }
        val failed = buildJsonObject {
            put("url", "https://b.example/failed")
            put("status", "failed")
            put("pageText", "The trial duration was 42 weeks. " + "Unrelated scenery. ".repeat(200))
        }
        val input = buildJsonObject { put("sources", JsonArray(listOf(record, failed))) }
        fun encode(source: String) = JsonPrimitive(source).toString()
        val row = requireNotNull(IntelligenceResearchPacket.fitSerializedSearchRecords("Research the trial duration", input, 900, "", ::encode))
        val decoded = Json.parseToJsonElement((Json.parseToJsonElement(row) as JsonPrimitive).content) as JsonObject
        assertEquals(JsonPrimitive(2), decoded["omittedSourceCount"])
        assertEquals(JsonArray(emptyList()), decoded["sources"])
        assertEquals(null, decoded["excerptedSourceCount"])
    }
}
