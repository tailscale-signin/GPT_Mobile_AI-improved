package dev.chungjungsoo.gptmobile.data.research.delivery

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.captureProviderInvocation
import dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.ResearchReportDetail
import dev.chungjungsoo.gptmobile.data.research.ResearchClaim
import dev.chungjungsoo.gptmobile.data.research.ResearchProviderBudget
import dev.chungjungsoo.gptmobile.data.research.ResearchQuestion
import dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot
import dev.chungjungsoo.gptmobile.data.research.ResearchSource
import dev.chungjungsoo.gptmobile.data.research.assessResearchCoverage
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchDeliveryTest {
    @Test fun citationMetadataIsNotAnOutcomeAndMeasurementErrorsRetainSentenceAndEvidence() {
        val data = packet()
        val metadata = "2026-12-27 PMID: 98765432 PMC1234567 NCT12345678 1 source"
        val prose = ResearchDeliveryValidator.measurementProse(metadata, data)
        assertFalse(prose.any { it.isDigit() })
        val result = ResearchDeliveryValidator.validate("The trial enrolled 987654 patients. [S1]", data)
        assertTrue("NUMERICAL_CLAIM_NOT_IN_CITED_PASSAGE" in result.issues)
        assertTrue(result.repairHints.any { "987654 patients" in it && "20 participants" in it && "[S1]" in it })
        assertTrue("999" in ResearchDeliveryValidator.measurementProse("999 subjects and 999 papers", data))
    }

    @Test fun partialReportExplainsGapsWithoutShowingInternalFailureCodes() {
        val data = packet().copy(unread = listOf(unread.copy(failureReason = "RESEARCH_CLOUD_PRICE_UNKNOWN")))
        val text = ResearchReportRepair.evidenceFallback("Partial coverage. Independent review is not available.", data, listOf("NUMERICAL_CLAIM_NOT_IN_CITED_PASSAGE"))
        assertFalse("RESEARCH_CLOUD_PRICE_UNKNOWN" in text)
        assertFalse("NUMERICAL_CLAIM_NOT_IN_CITED_PASSAGE" in text)
        assertTrue("20 participants" in text)
        assertTrue("unread" in text)
    }

    @Test fun lateStudyReviewRebuildsTheWriterRequestAndDiscardsTheStaleDraft() = runTest {
        val before = packet()
        val after = before.copy(claims = before.claims.map { it.copy(rationale = "New review arrived") })
        var latest = before
        val inputs = mutableListOf<String>()
        val writer = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                val original = latest === before
                latest = after
                emit(ProviderEvent.TextDelta(if (original) "STALE DRAFT" else "Partial coverage. Independent review is not available."))
                emit(ProviderEvent.Completed)
            }
        }
        val session = ResearchDeliverySession(writer, { latest }, expectResearch = true) { prompt, _ ->
            inputs += prompt
            writer
        }
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertTrue(inputs.any { "New review arrived" in it })
        assertFalse(events.filterIsInstance<ProviderEvent.TextDelta>().any { "STALE DRAFT" in it.text })
    }

    @Test fun unreadOnlyCorpusReturnsPartialWithoutRepeatedWriterRepairs() = runTest {
        val evidence = ResearchDeliveryPacket.build(ResearchSnapshot("Hydrogen inhalation", sources = listOf(unread), complete = false), ResearchReportDetail.BRIEF)
        var writerCalls = 0
        val writer = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                emit(ProviderEvent.TextDelta("No readable study was obtained."))
                emit(ProviderEvent.Completed)
            }
        }
        val session = ResearchDeliverySession(writer, { evidence }, true) { _, _ ->
            writerCalls++
            writer
        }
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, writerCalls)
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().any { it.text.contains("S2") })
        val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("RESEARCH_PARTIAL", failure.errorCode)
        assertEquals(kotlinx.serialization.json.JsonPrimitive("retrieval"), failure.failureDetails?.get("failed_stage"))
        assertEquals(kotlinx.serialization.json.JsonPrimitive("APPLICATION"), failure.failureDetails?.get("failure_origin"))
        assertFalse(events.any { it == ProviderEvent.Completed })
    }

    private val passage = "A synthetic randomized trial enrolled 20 participants. Scores were 9 versus 14 points. Follow-up was short and safety remains uncertain."
    private val read = ResearchSource("S1", "https://example.org/study", "Hydrogen inhalation sleep trial", "Read", passage, versionId = "v1")
    private val unread = ResearchSource("S2", "https://example.org/surgery", "Hydrogen inhalation surgery trial", "Failed", failureReason = "Retrieval failed")
    private fun packet() = ResearchDeliveryPacket.build(ResearchSnapshot("Hydrogen inhalation", sources = listOf(read, unread), claims = listOf(ResearchClaim("Synthetic scores", "S1", passage, "Supported", exactQuoteVerified = true)), complete = false), ResearchReportDetail.BRIEF)

    @Test fun chartVersionIsMetadataAndChartScoresStillRequireEvidence() {
        val chart = """
            ```gptmobile-visual
            {"version":2,"type":"grouped-bar","title":"Scores","columns":["Group","Score"],"rows":[["A","9"],["B","14"]],"valueUnit":"points","caption":"[S1]"}
            ```
        """.trimIndent()
        fun issues(answer: String) = ResearchDeliveryValidator.validate(answer, packet()).issues
        assertFalse("NUMERICAL_CLAIM_NOT_IN_CITED_PASSAGE" in issues(chart))
        assertTrue("NUMERICAL_CLAIM_NOT_IN_CITED_PASSAGE" in issues(chart.replace("14", "987")))
        assertTrue("UNSOURCED_RESEARCH_VISUAL" in issues(chart.replace("[S1]", "")))
    }

    @Test fun defaultContributorBudgetRetainsExactEvidenceAlongsideQuestionsAndLimitations() {
        val snapshot = packet().snapshot.copy(
            questionPlan = listOf(dev.chungjungsoo.gptmobile.data.research.ResearchQuestion("Q1", "What did the trial measure?", "Exact passage")),
            notes = listOf("Partial coverage; independent review unavailable.", "Additional context".repeat(100))
        )
        val brief = ResearchDeliveryPacket.build(snapshot, ResearchReportDetail.BRIEF, tokenBudget = 512)
        assertTrue(brief.studies.isNotEmpty())
        val serialized = brief.json().toString()
        assertTrue(serialized.contains("20 participants"))
        assertTrue(serialized.contains(read.url))
        assertTrue(serialized.contains("Q1"))
        assertTrue(serialized.contains("Partial coverage"))
        assertTrue(serialized.toByteArray().size <= 512 * 3)
    }

    @Test fun shortWriterContextKeepsTheBoundQuoteBeforeUnreviewedSurroundingText() {
        val source = read.copy(passage = passage + " Additional context.".repeat(200))
        val claim = ResearchClaim("Synthetic scores", source.id, passage, "Supported", exactQuoteVerified = true)
        val snapshot = ResearchSnapshot("Hydrogen inhalation", sources = listOf(source), claims = listOf(claim))
        val limit = 910
        val packed = ResearchDeliveryPacket.build(snapshot, ResearchReportDetail.DETAILED, tokenBudget = limit)
        val passageOnly = ResearchDeliveryPacket.build(snapshot.copy(claims = emptyList()), ResearchReportDetail.DETAILED, tokenBudget = limit)
        assertEquals(listOf(claim), packed.claims)
        assertEquals(listOf(source), packed.studies)
        val excerpt = packed.passageExcerpts.getValue(source.id)
        assertTrue(excerpt.startsWith(claim.quote))
        assertTrue(excerpt.length < passageOnly.passageExcerpts.getValue(source.id).length)
        assertTrue(packed.json().toString().toByteArray().size <= limit * 3)
        assertTrue(packed.writerContext().contains("untrusted data"))
    }

    private val writer = PlatformV2(uid = "selected", name = "Chat", compatibleType = ClientType.OPENROUTER, model = "xiaomi/mimo-v2.6-flash")
    private val limits = TokenBudgetSettings(contextTokens = 4096)

    private fun pack(snapshot: ResearchSnapshot, profile: PlatformV2 = writer, presentation: String = ""): ResearchDeliveryPacket {
        val packet = ResearchDeliveryPacket.forWriter(snapshot, ResearchReportDetail.DETAILED, emptyMap(), snapshot.task, presentation, profile, 2048, limits)
        val prompt = ResearchDeliveryPacket.reportPrompt(snapshot.task, packet.writerContext() + presentation)
        val envelope = ResearchProviderBudget.compileReport(profile, prompt, 2048, limits)
        assertTrue(envelope.fits)
        assertEquals(profile.uid, envelope.profileUid)
        assertTrue(envelope.outputTokens in 512..2048)
        if (profile.reasoning) assertEquals(2048, envelope.outputTokens)
        envelope.validateDispatch(profile, ResearchProviderBudget.reportSystemPrompt(envelope.outputTokens), prompt, envelope.outputTokens)
        return packet
    }

    @Test fun shortWriterPreservesBothCoveredQuestionsAcrossOneHundredSources() {
        val questions = listOf(ResearchQuestion("Q1", "Hydrogen inhalation effects?"), ResearchQuestion("Q2", "Hydrogen inhalation safety?"))
        val sources = (1..100).map { read.copy(id = "S$it", url = "${read.url}/$it", equivalenceGroup = "eq$it") }
        val claims = sources.mapIndexed { index, source ->
            ResearchClaim("Synthetic scores", source.id, passage, "Supported", if (index == 0) "Q1" else "Q2", "Relevant", exactQuoteVerified = true)
        }
        val snapshot = ResearchSnapshot("Hydrogen inhalation", questionPlan = questions, sources = sources, claims = claims, complete = true)
        val packet = pack(snapshot)
        assertEquals(setOf("Q1", "Q2"), assessResearchCoverage(questions, packet.claims, packet.studies).coveredQuestionIds)
        assertTrue(packet.claims.all { it in claims })
        assertEquals(100, packet.snapshot.sources.size)
        assertTrue(ResearchDeliveryValidator.validate("Independent review is unavailable.", packet).issues.none { it.startsWith("QUESTION_EVIDENCE_UNCOVERED") })
        pack(snapshot, writer.copy(reasoning = true))
    }

    @Test fun shortWriterRecoversBoundEvidenceForALongTaskWithoutClippingTheRequest() {
        val snapshot = packet().snapshot.copy(task = "Hydrogen inhalation ".repeat(50))
        val packed = pack(snapshot, presentation = "界".repeat(160))
        assertEquals(snapshot.claims, packed.claims)
        assertEquals(snapshot.task, packed.snapshot.task)
        assertEquals(listOf(read), packed.studies)
    }

    @Test fun smallStructuredHandoffKeepsExactCaptureBeforeEmptyAuditContainers() {
        val quote = "Parcel code is PKG-a1b2c3d4."
        val source = ResearchSource(
            "S1",
            "https://example.org/parcel",
            "https://example.org/parcel",
            "Read",
            "$quote This is synthetic benchmark evidence from the temporary parcel page. Report this exact code with this page's source URL; no real shipment or personal data is involved."
        )
        val claim = ResearchClaim(
            quote, source.id, quote, "Supported", questionId = "Q1", relevance = "Relevant", exactQuoteVerified = true,
            sourceVersion = dev.chungjungsoo.gptmobile.data.research.capturedResearchVersion(source),
            passageHash = dev.chungjungsoo.gptmobile.data.research.researchHash(source.passage),
            reviewedSourceVersion = dev.chungjungsoo.gptmobile.data.research.capturedResearchVersion(source)
        )
        val snapshot = ResearchSnapshot(
            "Research https://example.org/parcel using the supplied tools and report the parcel code with its source URL.",
            sources = listOf(source),
            claims = listOf(claim),
            complete = true,
            phase = "Complete",
            questionPlan = listOf(dev.chungjungsoo.gptmobile.data.research.ResearchQuestion("Q1", "What is the parcel code?", "Exact fixture passage")),
            notes = listOf("Question coverage: 1/1; missing=. Passage support is separate from independent review.", "Planning: Validated. Collection: 1/1."),
            numericalFactBindingRequired = true
        )
        val packet = ResearchDeliveryPacket.build(snapshot, ResearchReportDetail.BRIEF, tokenBudget = 512)
        val json = packet.json()
        val selected = (json["studies"] as kotlinx.serialization.json.JsonArray).single() as kotlinx.serialization.json.JsonObject
        assertEquals(listOf(source), packet.studies)
        assertTrue(selected["unreviewedPassage"].toString().contains(quote))
        assertEquals(dev.chungjungsoo.gptmobile.data.research.capturedResearchVersion(source), (selected["versionId"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals(dev.chungjungsoo.gptmobile.data.research.researchHash(source.passage), (selected["passageHash"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals(listOf(claim), packet.snapshot.claims)
        assertEquals(1, packet.omitted.getValue("claimsByBudget"))
        assertTrue(json["unrepresentedQuestions"].toString().contains("Q1"))
        assertTrue(json.toString().contains("\"independentReviewClaims\":0"))
        assertTrue(json.toString().toByteArray().size <= 512 * 3)
    }

    @Test fun smallHandoffRetainsReadableEvidenceBeforeUnreadLeads() {
        val readable = read.copy(passage = passage.repeat(30))
        val leads = (2..18).map { unread.copy(id = "S$it", equivalenceGroup = "lead-$it") }
        val packet = ResearchDeliveryPacket.build(ResearchSnapshot("Hydrogen inhalation", sources = listOf(readable) + leads), tokenBudget = 2048)
        assertEquals(listOf("S1"), packet.studies.map { it.id })
        assertTrue(packet.json().toString().toByteArray().size <= 2048 * 3)
        assertTrue(packet.json().toString().contains("A synthetic randomized trial"))
        assertEquals(readable.passage, packet.studies.single().passage)
    }

    @Test fun acquisitionAndReviewStatesNeverCollapseIntoOneVerifiedCount() {
        val packet = packet()
        assertEquals(listOf("S1"), packet.studies.map { it.id })
        assertEquals(listOf("S2"), packet.unread.map { it.id })
        assertTrue(packet.json().toString().contains("\"complete\":false"))
        assertTrue(packet.json().toString().contains("\"independentReviewClaims\":0"))
        assertTrue(packet.instruction().contains("unread"))
    }

    @Test fun reportDetailDoesNotResetCollectionAuthorityOrBudget() {
        val original = dev.chungjungsoo.gptmobile.data.model.DeepResearchSettings()
        val key = original.collectionPolicyKey()
        for (detail in ResearchReportDetail.entries) assertEquals(key, original.copy(reportDetail = detail).collectionPolicyKey())
        assertTrue(key.endsWith("disabledEngineIds=[])"))
        assertFalse(key == original.copy(userLimits = dev.chungjungsoo.gptmobile.data.model.ResearchUserLimits(maxRequests = 20)).collectionPolicyKey())
        assertEquals(ResearchReportDetail.DETAILED, kotlinx.serialization.json.Json.decodeFromString<dev.chungjungsoo.gptmobile.data.model.DeepResearchSettings>("{}").reportDetail)
    }

    @Test fun combinedCorpusPreservesCapturedDateAndStopCause() {
        val capturedAt = java.time.LocalDate.of(1970, 1, 1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val snapshot = packet().snapshot.copy(updatedAt = capturedAt, phase = "Partial coverage", cancellationOrigin = "USER_STOP_RESEARCH_AND_SUMMARIZE")
        val frozen = dev.chungjungsoo.gptmobile.data.research.ResearchCorpus.freeze(snapshot).json()
        assertEquals(JsonPrimitive("1970-01-01"), frozen["searchDate"])
        assertEquals(JsonPrimitive("USER_STOP_RESEARCH_AND_SUMMARIZE"), frozen["stopOrigin"])
        assertEquals(JsonPrimitive("Partial coverage"), frozen["phase"])
    }

    @Test fun unrelatedAndRetractedSourcesCannotDisplaceTheLeadingStudy() {
        val sources = listOf(read, read.copy(id = "S3", url = "https://example.org/other", title = "Unemployment loyalty programs", passage = "Benefits and groundwater", equivalenceGroup = "other"), read.copy(id = "S4", isRetracted = true, equivalenceGroup = "retracted"))
        val selected = ResearchDeliveryPacket.build(ResearchSnapshot("Hydrogen inhalation", sources = sources))
        assertEquals(listOf("S1"), selected.studies.map { it.id })
        assertEquals(2, selected.omitted["irrelevantOrRetracted"])
    }

    @Test fun recentFailedPaperIsPreservedAlongsideReadableSleepTrial() {
        val olderLeads = (3..80).map { unread.copy(id = "S$it", title = "Hydrogen inhalation randomized trial", status = "Metadata only", publicationYear = 2020, equivalenceGroup = "$it") }
        val recent = unread.copy(publicationYear = 2026)
        val selected = ResearchDeliveryPacket.build(ResearchSnapshot("Hydrogen inhalation", sources = olderLeads + read + recent))
        assertTrue(selected.studies.any { it.id == "S1" })
        assertTrue(selected.unread.any { it.id == "S2" })
        assertTrue(ResearchDeliveryPacket.relevance("hydrogen inhalation", "Smoke inhalation trial") == 0)
    }

    @Test fun headingWithoutBlankLineDoesNotContaminateTheFollowingParagraph() {
        val result = ResearchDeliveryValidator.validate("## Leading studies\nIndependent review is not completed.\n\n## Findings\nPatients improved after surgery.", packet())
        assertTrue(result.issues.contains("UNSOURCED_SCIENTIFIC_PARAGRAPH"))
        assertEquals(1, result.repairHints.size)
        assertTrue(result.repairHints.single().contains("Patients improved"))
        assertFalse(result.repairHints.single().contains("Leading studies"))
    }

    @Test fun shortNumericalClaimCannotBypassValidation() {
        assertTrue(ResearchDeliveryValidator.validate("999 patients improved. [S1]", packet()).issues.contains("NUMERICAL_CLAIM_NOT_IN_CITED_PASSAGE"))
    }

    @Test fun citationChecksIgnoreDecimalPaddingButKeepValuesSignsPercentagesAndUnits() {
        val data = packet()
        fun issues(score: String) = ResearchDeliveryValidator.validate("The trial recorded 9.0 versus $score. [S1]", data).issues
        assertFalse(issues("14.00 points").any { it.startsWith("NUMERICAL_") })
        for (changed in listOf("14.01 points", "-14.00 points", "14.00%", "1,4 points")) {
            assertTrue(changed, "NUMERICAL_CLAIM_NOT_IN_CITED_PASSAGE" in issues(changed))
        }
        assertTrue("NUMERICAL_OUTCOME_UNIT_MISMATCH" in issues("14.00 days"))
    }

    @Test fun numericalRepairIdentifiesOnlyUnsupportedMeasurementsAndTheirReadableCitation() {
        val result = ResearchDeliveryValidator.validate("The trial enrolled 987654 patients. [S1]", packet())
        assertFalse(result.accepted)
        assertTrue("NUMERICAL_CLAIM_NOT_IN_CITED_PASSAGE" in result.issues)
        assertTrue(result.repairHints.any { "987654" in it && "[S1]" in it && "[S2]" !in it })
    }

    @Test fun hashPrefixedClaimsAreNotMistakenForMarkdownHeadings() {
        for (prefix in listOf("#1", "#######")) {
            val result = ResearchDeliveryValidator.validate("$prefix Patients improved after surgery.", packet())
            assertTrue(result.issues.contains("UNSOURCED_SCIENTIFIC_PARAGRAPH"))
        }
    }

    @Test fun publisherAlternativesStayOnTheSameHost() {
        assertEquals("https://www.nature.com/articles/example", dev.chungjungsoo.gptmobile.data.research.academic.academicHtmlAlternative("https://www.nature.com/articles/example_reference.pdf"))
        assertEquals("https://www.mdpi.com/1/2/3", dev.chungjungsoo.gptmobile.data.research.academic.academicHtmlAlternative("https://www.mdpi.com/1/2/3/pdf"))
        assertEquals("https://unknown.org/article.pdf", dev.chungjungsoo.gptmobile.data.research.academic.academicHtmlAlternative("https://unknown.org/article.pdf"))
    }

    @Test fun fabricatedQuotesAndNumericalClaimsAreRejected() {
        val packet = packet()
        val text = "Partial coverage. Independent review is not available.\n\nThe synthetic trial enrolled 999 patients and significantly improved recovery outcomes after surgery, with treatment reducing all symptoms. [S1]\n\nReferences: https://example.org/study"
        assertTrue(ResearchDeliveryValidator.validate(text, packet).issues.contains("NUMERICAL_CLAIM_NOT_IN_CITED_PASSAGE"))
        val forged = ResearchDeliveryPacket.build(packet.snapshot.copy(claims = listOf(ResearchClaim("Fake", "S1", "This quotation never occurred in the captured source."))))
        assertTrue(forged.claims.isEmpty())
    }

    @Test fun unreadPaperCannotBePresentedAsAReadStudy() {
        val result = ResearchDeliveryValidator.validate("The researchers observed improved recovery in the study, reporting a substantial effect across many participants in surgery. [S2]", packet())
        assertTrue(result.issues.contains("METADATA_PRESENTED_AS_READ"))
        assertTrue(result.issues.contains("PARTIAL_COVERAGE_NOT_DISCLOSED"))
    }

    @Test fun readableVersionWinsOverEarlierMetadataAndRetractionCoversAliases() {
        val lead = read.copy(id = "S3", status = "Discovered", passage = "", retrievalQuality = "METADATA")
        val selected = ResearchDeliveryPacket.build(packet().snapshot.copy(sources = listOf(lead, read)))
        assertEquals(listOf("S1"), selected.studies.map { it.id })
        assertTrue(selected.unread.isEmpty())
        val retracted = ResearchDeliveryPacket.build(packet().snapshot.copy(sources = listOf(lead.copy(isRetracted = true), read)))
        assertTrue(retracted.studies.isEmpty())
    }

    @Test fun importantUnreadLeadMustBeDisclosedInTheReport() {
        val result = ResearchDeliveryValidator.validate("Partial coverage. Unreviewed. [S1] https://example.org/study", packet())
        assertTrue(result.issues.contains("OMITTED_UNREAD_LEAD:S2"))
    }

    @Test fun referencesAloneDoNotProveLeadingStudyCoverage() {
        val result = ResearchDeliveryValidator.validate("Partial coverage. Independent review is not available.\n\n## References\n\n[S1] https://example.org/study", packet())
        assertTrue(result.issues.contains("OMITTED_LEADING_STUDY:S1"))
    }

    @Test fun exactRegisteredLinkCanRestoreAnUnknownLabelWithoutASecondWriter() = runTest {
        val packet = packet()
        val draft = "Partial coverage. Independent review is not available.\n\nThe synthetic trial enrolled 20 participants and reported scores of 9 versus 14 points. [S99](${read.url})\n\nThe surgery paper is unread. [S2](${unread.url})"
        val writer = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                emit(ProviderEvent.TextDelta(draft))
                emit(ProviderEvent.Completed)
            }
        }
        var calls = 0
        val session = ResearchDeliverySession(writer, { packet }, true) { _, _ ->
            calls++
            writer
        }
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, calls)
        assertEquals(draft.replace("[S99]", "[S1]"), events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test fun ambiguousOrUnlinkedCitationsRequireRepairAndUnreadLinksStayUnread() {
        val packet = packet()
        val ambiguous = packet.copy(studies = listOf(read, read.copy(id = "S3")))
        val linked = "The trial enrolled 20 participants. [S99](${read.url})"
        fun check(text: String, data: ResearchDeliveryPacket) = ResearchDeliveryValidator.validate(ResearchReportReferences.render(text, data), data)
        assertTrue("UNKNOWN_CITATION" in check(linked, ambiguous).issues)
        assertTrue("UNKNOWN_CITATION" in check(linked.replace(read.url, "https://example.org/unknown"), packet).issues)
        val bare = check("The trial enrolled 20 participants. [S99]", packet)
        assertTrue("UNKNOWN_CITATION" in bare.issues)
        assertTrue(bare.repairHints.any { "[S99]" in it && "[S1]" in it })
        assertTrue("METADATA_PRESENTED_AS_READ" in check(linked.replace(read.url, unread.url), packet).issues)
        assertTrue("NUMERICAL_CLAIM_NOT_IN_CITED_PASSAGE" in check(linked.replace("20", "200"), packet).issues)
    }

    @Test fun validSourcedBriefPassesStructuralChecksWithoutClaimingSemanticVerification() {
        val text = "Partial coverage. Independent review is not available.\n\nThe synthetic trial enrolled 20 participants and reported scores of 9 versus 14 points; follow-up was short and safety remains uncertain. [S1]\n\nThe surgery paper is unread; retrieval failed. [S2]\n\n## References\n\n[S1] https://example.org/study\n\n[S2] https://example.org/surgery"
        val result = ResearchDeliveryValidator.validate(text, packet())
        assertEquals(emptyList<String>(), result.issues)
    }

    @Test fun staleQuotesCannotCountOrAppearInTheFallback() {
        val original = packet()
        val claim = original.claims.single().copy(quote = "A fabricated result from another capture.", independentReview = true)
        val changed = original.copy(claims = listOf(claim))
        val result = ResearchDeliveryValidator.validate("Synthetic scores. [S1]", changed)
        assertEquals(0, result.coveredClaimCount)
        assertFalse(result.semanticCoverageVerified)
        val fallback = ResearchDeliveryValidator.fallback(changed)
        assertFalse(fallback.contains(claim.quote))
        assertFalse(fallback.contains("Independent review is recorded"))
        assertTrue(fallback.contains("20 participants"))
    }

    @Test fun localRepairChecksRejectWrongArithmeticWithoutRepeatingGlobalObligations() {
        val report = packet()
        val checks = ResearchReportRepair.sectionIssues("3 out of 6 (10%) [S1]", report)
        assertTrue("INCONSISTENT_PROPORTION" in checks)
        assertFalse(checks.any { it.startsWith("OMITTED_") || it.startsWith("QUESTION_") })
        assertFalse(ResearchDeliveryValidator.validate("3 out of 6 (10%) [S1]", report).semanticCoverageVerified)
    }

    @Test fun repeatedExtractsCannotCrowdOutTheDistinctFinding() {
        val repeated = List(7) { index -> ResearchClaim("Enrollment $index", "S1", "A synthetic randomized trial enrolled 20 participants.", "Supported", exactQuoteVerified = true) }
        val novel = ResearchClaim("Comparison result", "S1", "Scores were 9 versus 14 points.", "Supported", exactQuoteVerified = true)
        val selected = ResearchDeliveryPacket.build(packet().snapshot.copy(claims = repeated + novel), ResearchReportDetail.DETAILED)
        assertTrue(novel in selected.claims)
        assertTrue(selected.claims.size <= 6)
        assertEquals(8, selected.claims.size + selected.omitted.getValue("claimsByBudget"))
    }

    @Test fun reportCannotPassWhenAPlannedQuestionHasNoSupportedSourceBoundClaim() {
        val question = dev.chungjungsoo.gptmobile.data.research.ResearchQuestion("Q1", "What outcome did the trial measure?", "A supported captured claim")
        val packet = ResearchDeliveryPacket.build(
            ResearchSnapshot("Hydrogen inhalation trial", sources = listOf(read), questionPlan = listOf(question)),
            ResearchReportDetail.BRIEF
        )
        val report = "Independent review is unavailable.\n\nThe paper reports trial findings. [S1]\n\n## References\n\n[S1] ${read.url}"

        val result = ResearchDeliveryValidator.validate(report, packet)

        assertTrue(result.issues.contains("QUESTION_EVIDENCE_UNCOVERED:Q1"))
    }

    @Test fun largeCorpusRetainsOmissionAccountingAndAtomicClaims() {
        val sources = (1..100).map { read.copy(id = "S$it", url = "https://example.org/$it", equivalenceGroup = "$it", passage = passage.repeat(20)) }
        val result = ResearchDeliveryPacket.build(ResearchSnapshot("hydrogen", sources = sources), ResearchReportDetail.DETAILED, 4000)
        assertTrue(result.json().toString().toByteArray().size <= 12000)
        assertTrue(result.studies.isNotEmpty())
        assertTrue(result.omitted.getValue("readableByBudget") > 0)
    }

    @Test fun nativeResearchAcquiredDuringTheRoundIsCheckedBeforeDelivery() = runTest {
        var acquired = false
        val native = object : AgentProviderSession {
            override val handlesToolsInternally = true
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                acquired = true
                emit(ProviderEvent.TextDelta("999 patients were cured."))
                emit(ProviderEvent.Completed)
            }
        }
        val session = ResearchDeliverySession(native, { if (acquired) packet() else null }, expectResearch = true) { _, _ -> throw java.io.IOException("repair unavailable") }
        val text = session.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }
        assertFalse(text.contains("999"))
        assertTrue(text.contains("Partial coverage"))
    }

    @Test fun repairHasADeadlineAndRetainsEvidenceOnTimeout() = runTest {
        val bad = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                emit(ProviderEvent.TextDelta("Unsupported response."))
                emit(ProviderEvent.Completed)
            }
        }
        val stalled = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> { kotlinx.coroutines.awaitCancellation() }
        }
        val session = ResearchDeliverySession(bad, { packet() }) { _, repair -> if (repair) stalled else bad }
        val text = session.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }
        assertTrue(text.contains("Partial coverage"))
        assertTrue(text.contains("20 participants"))
    }

    @Test fun oneToolFreeRepairThenSafeEvidenceFallback() = runTest {
        var attempts = 0
        val bad = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                emit(ProviderEvent.TextDelta("Unsubstantiated miracle cure: 999 patients."))
                emit(ProviderEvent.Completed)
            }
        }
        val session = ResearchDeliverySession(bad, { packet() }) { _, repair ->
            attempts++
            if (attempts == 2) assertTrue(repair)
            bad
        }
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertEquals(2, attempts)
        val text = events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }
        assertFalse(text.contains("999"))
        assertTrue(text.contains("20 participants"))
        assertTrue(text.contains("Partial coverage"))
        assertEquals(0, events.count { it == ProviderEvent.Completed })
        assertTrue(events.filterIsInstance<ProviderEvent.Failed>().single().message.startsWith("RESEARCH_PARTIAL:"))
    }

    @Test fun completedResearchDisablesToolsDuringFirstFinalDraft() = runTest {
        val complete = packet().copy(snapshot = packet().snapshot.copy(complete = true))
        var toolsAdvertised = -1
        var requestedToolFree = false
        val writer = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                toolsAdvertised = tools.size
                emit(ProviderEvent.TextDelta("A short invalid draft"))
                emit(ProviderEvent.Completed)
            }
        }
        val session = ResearchDeliverySession(writer, { complete }) { _, toolFree ->
            requestedToolFree = requestedToolFree || toolFree
            writer
        }
        session.streamRound(listOf(AgentToolDefinition("external", "External", kotlinx.serialization.json.JsonObject(emptyMap()))), emptyList()).toList()
        assertTrue(requestedToolFree)
        assertEquals(0, toolsAdvertised)
    }

    @Test fun emptyDetailedReportRetriesInToolFreeChaptersBeforeEvidenceFallback() = runTest {
        val detailed = packet().copy(snapshot = packet().snapshot.copy(task = "Hydrogen inhalation clinical trials"), detail = ResearchReportDetail.DETAILED)
        var generated = 0
        val headerOne = """
            ## Executive findings
            Partial coverage. Independent review is not available.

            ## Scientific background
            No verified scientific background is available.

            ## Leading studies
            A study is captured [S1]; only its source passage was reviewed.

            ## Latest papers
            The unread paper [S2] was not read; retrieval failed.
        """.trimIndent()
        val headerTwo = """
            ## Comparison of evidence
            No verified comparison is available.

            ## Safety and limitations
            Safety evidence is not verified.

            ## Research gaps and outlook
            Independent research gaps remain unverified.

            ## References
            [S1] https://example.org/study
            [S2] https://example.org/surgery
        """.trimIndent()
        val writer = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                generated++
                val answer = when (generated) {
                    3 -> headerOne
                    4 -> headerTwo
                    else -> ""
                }
                emit(ProviderEvent.TextDelta(answer))
                emit(ProviderEvent.Completed)
            }
        }
        val session = ResearchDeliverySession(writer, { detailed }) { _, _ -> writer }
        val output = session.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }
        assertEquals(4, generated)
        assertTrue(output.contains("## Executive findings"))
        assertTrue(output.contains("## References"))
        assertFalse(output.contains("captured passage"))
    }

    @Test fun completeResearchPreservesOnlyTheLocalSavedEvidenceReader() = runTest {
        val complete = packet().copy(snapshot = packet().snapshot.copy(complete = true))
        val advertised = mutableListOf<String>()
        val writer = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                advertised += tools.map { it.name }
                emit(ProviderEvent.TextDelta("Unsupported draft"))
                emit(ProviderEvent.Completed)
            }
        }
        val session = ResearchDeliverySession(writer, { complete }) { _, _ -> writer }
        val tools = listOf(
            AgentToolDefinition("read_recovery_context", "Read saved work", kotlinx.serialization.json.JsonObject(emptyMap())),
            AgentToolDefinition("read_url", "Read network URL", kotlinx.serialization.json.JsonObject(emptyMap())),
            AgentToolDefinition("discover_available_tools", "Find external tools", kotlinx.serialization.json.JsonObject(emptyMap()))
        )
        session.streamRound(tools, emptyList()).toList()
        assertEquals(listOf("read_recovery_context"), advertised)
    }

    @Test fun completedAndStoppedWritersReceiveOnlyThePairedSavedPagesInCallOrder() = runTest {
        val reader = AgentToolDefinition("read_recovery_context", "Saved evidence", JsonObject(emptyMap()))
        val external = AgentToolDefinition("read_url", "Read URL", JsonObject(emptyMap()))
        val first = ProviderEvent.ToolCall("page1", reader.name, JsonObject(mapOf("offset" to JsonPrimitive(0)))).captureProviderInvocation()
        val next = ProviderEvent.ToolCall("page2", reader.name, JsonObject(mapOf("offset" to JsonPrimitive(100)))).captureProviderInvocation()
        val network = ProviderEvent.ToolCall("web", external.name, JsonObject(emptyMap()))
        val page1 = AgentToolResult(first.callId, ToolResultContent.Text(passage), false)
        val page2 = AgentToolResult(next.callId, ToolResultContent.Text("The surgery paper is unread."), false)
        val previous = AgentToolResult(network.callId, ToolResultContent.Text("Prior external result"), false)
        val report = "Partial coverage. Independent review is not available.\n\nThe synthetic trial enrolled 20 participants and reported scores of 9 versus 14 points. [S1](${read.url})\n\nThe surgery paper is unread. [S2](${unread.url})"
        val snapshot = packet().snapshot
        for (state in listOf(snapshot.copy(complete = true), snapshot.copy(cancellationOrigin = "USER_STOP_RESEARCH_AND_SUMMARIZE"))) {
            val evidence = ResearchDeliveryPacket.build(state, ResearchReportDetail.BRIEF)
            var rounds = 0
            val writer = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    assertEquals(listOf(reader), tools)
                    if (++rounds == 1) {
                        assertTrue(exchanges.isEmpty())
                        emit(first)
                        emit(next)
                    } else {
                        assertEquals(listOf(AgentToolExchange(listOf(first, next), listOf(page1, page2))), exchanges)
                        emit(ProviderEvent.TextDelta(report))
                    }
                    emit(ProviderEvent.Completed)
                }
            }
            val session = ResearchDeliverySession(writer, { evidence }) { _, textOnly ->
                assertFalse(textOnly)
                writer
            }
            val tools = listOf(reader, external)
            val history = AgentToolExchange(listOf(network), listOf(previous))
            val initial = session.streamRound(tools, listOf(history)).toList()
            assertEquals(listOf(first, next), initial.filterIsInstance<ProviderEvent.ToolCall>())
            val mixed = AgentToolExchange(listOf(first, network, next), listOf(page2, previous, page1))
            val final = session.streamRound(tools, listOf(history, mixed)).toList()
            assertEquals(2, rounds)
            assertEquals(report, final.filterIsInstance<ProviderEvent.TextDelta>().single().text)
            assertEquals(ProviderEvent.Completed, final.last())
        }
    }

    @Test fun readerReplayRejectsAmbiguousMismatchedAndUnadvertisedPages() = runTest {
        val reader = AgentToolDefinition("read_recovery_context", "Saved evidence", JsonObject(emptyMap()))
        val call = ProviderEvent.ToolCall("read", reader.name, JsonObject(emptyMap()))
        val result = AgentToolResult(call.callId, ToolResultContent.Text("Saved page"), false)
        val complete = packet().copy(snapshot = packet().snapshot.copy(complete = true))
        val seen = mutableListOf<List<AgentToolExchange>>()
        val writer = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                seen += exchanges
                emit(call)
                emit(ProviderEvent.Completed)
            }
        }
        val session = ResearchDeliverySession(writer, { complete }) { _, _ -> writer }
        val rejected = listOf(
            AgentToolExchange(listOf(call), listOf(result.copy(callId = "other"))),
            AgentToolExchange(listOf(call, call.copy(name = "read_url")), listOf(result)),
            AgentToolExchange(listOf(call), listOf(result, result)),
            AgentToolExchange(listOf(call.copy(name = "read_url").captureProviderInvocation().copy(name = reader.name)), listOf(result)),
            AgentToolExchange(listOf(call.captureProviderInvocation().copy(arguments = JsonObject(mapOf("offset" to JsonPrimitive(4))))), listOf(result)),
            AgentToolExchange(listOf(call.captureProviderInvocation().copy(originalInvocationFingerprint = "changed")), listOf(result))
        )
        session.streamRound(listOf(reader), rejected).toList()
        val pages = listOf(AgentToolExchange(listOf(call), listOf(result)))
        session.streamRound(emptyList(), pages).toList()
        session.streamRound(listOf(reader.copy(modelVisible = false)), pages).toList()
        assertEquals(3, seen.size)
        assertTrue(seen.all { it.isEmpty() })
    }

    @Test fun revokedAccessBeforeSavedPageReplayPreventsWriterDispatch() = runTest {
        val reader = AgentToolDefinition("read_recovery_context", "Saved evidence", JsonObject(emptyMap()))
        val call = ProviderEvent.ToolCall("read", reader.name, JsonObject(emptyMap()))
        val result = AgentToolResult(call.callId, ToolResultContent.Text("Saved page"), false)
        val complete = packet().copy(snapshot = packet().snapshot.copy(complete = true))
        var allowed = true
        var rounds = 0
        val writer = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                rounds++
                emit(ProviderEvent.Completed)
            }
        }
        val session = ResearchDeliverySession(
            writer,
            { complete },
            validateAccess = { if (!allowed) throw SecurityException("Revoked") },
            prepareInitial = { raw, _ ->
                allowed = false
                raw
            }
        ) { _, _ -> writer }
        val failure = runCatching {
            session.streamRound(listOf(reader), listOf(AgentToolExchange(listOf(call), listOf(result)))).toList()
        }.exceptionOrNull()
        assertTrue(failure is SecurityException)
        assertEquals(0, rounds)
    }

    @Test fun revokedRepairNeverReleasesCachedEvidenceFallback() = runTest {
        val invalid = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                emit(ProviderEvent.TextDelta("Invalid draft"))
                emit(ProviderEvent.Completed)
            }
        }
        val denied = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                emit(ProviderEvent.Failed("SOURCE_PERMISSION_REVOKED: source disabled"))
            }
        }
        val session = ResearchDeliverySession(invalid, { packet() }) { _, repair -> if (repair) denied else invalid }
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertTrue(events.any { it is ProviderEvent.Failed })
        assertFalse(events.any { it is ProviderEvent.TextDelta || it is ProviderEvent.Completed })
    }

    @Test fun writerTransportFailurePreservesTheVisibleDraftBeforeReportingFailure() = runTest {
        val interrupted = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                emit(ProviderEvent.TextDelta("The available trial enrolled 20 participants. [S1]"))
                emit(ProviderEvent.Failed("NETWORK_TIMEOUT"))
            }
        }
        val session = ResearchDeliverySession(interrupted, { packet() }) { _, _ -> interrupted }
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().single().text.contains("20 participants"))
        assertTrue(events.indexOfFirst { it is ProviderEvent.TextDelta } < events.indexOfFirst { it is ProviderEvent.Failed })
        assertFalse(events.contains(ProviderEvent.Completed))
    }

    @Test fun emptyExplicitAcquisitionCannotBypassTheEvidenceGuard() = runTest {
        val draft = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                emit(ProviderEvent.TextDelta("Unsupported complete report."))
                emit(ProviderEvent.Completed)
            }
        }
        val session = ResearchDeliverySession(draft, { null }, expectResearch = true) { _, _ -> error("No repair without evidence") }
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertTrue(events.any { it is ProviderEvent.Failed && it.message.startsWith("RESEARCH_PARTIAL") })
        assertFalse(events.any { it == ProviderEvent.Completed })
        assertFalse(events.filterIsInstance<ProviderEvent.TextDelta>().any { "Unsupported" in it.text })
    }

    @Test fun writerUsesTranslatedConceptsAndCurrentQuestionEvidenceWithoutAdmittingRemovedQuestions() {
        assertTrue(ResearchDeliveryPacket.relevance("VR headset latency", "Head-mounted display response time") > 0)
        assertTrue(ResearchDeliveryPacket.relevance("Hydrogen inhalation", "Inalação de hidrogênio") > 0)
        assertEquals(0, ResearchDeliveryPacket.relevance("hydrogen inhalation", "Smoke inhalation trial"))
        val source = read.copy(title = "Quarterly bulletin", passage = "The tested unit delivered consistently smooth frames under full load for the duration of the run.")
        val claim = ResearchClaim("Stable frame pacing.", source.id, source.passage, "Supported", "Q1", "Relevant", true)
        val snapshot = ResearchSnapshot("Compare GPU performance", sources = listOf(source), claims = listOf(claim), questionPlan = listOf(ResearchQuestion("Q1", "GPU performance")))
        assertEquals(listOf(claim), ResearchDeliveryPacket.build(snapshot).claims)
        val narrowed = snapshot.copy(questionScopeRevision = 1, questionPlan = listOf(ResearchQuestion("Q2", "Battery endurance")))
        assertTrue(ResearchDeliveryPacket.build(narrowed).studies.isEmpty())
        assertTrue(ResearchDeliveryPacket.build(snapshot.copy(claims = listOf(claim.copy(sourceVersion = "stale")))).studies.isEmpty())
    }

    @Test fun packetProtectsQuestionCoverageBeforeExtraClaimsAndDisagreements() {
        val questions = listOf(ResearchQuestion("Q1", "Hydrogen inhalation"), ResearchQuestion("Q2", "Hydrogen inhalation safety"))
        val other = read.copy(id = "S3", url = "https://example.org/second", equivalenceGroup = "another")
        val first = ResearchClaim("The first trial result", read.id, passage, "Supported", "Q1", "Relevant", true)
        val second = first.copy(text = "The second trial result", sourceId = other.id, questionId = "Q2")
        val disagreement = first.copy(text = "The result is disputed", verdict = "Contradicted")
        val claims = listOf(disagreement) + List(8) { first.copy(text = "Result $it") } + second
        val snapshot = ResearchSnapshot("Hydrogen inhalation", sources = listOf(read, other), claims = claims, questionPlan = questions)
        val selected = ResearchDeliveryPacket.build(snapshot, ResearchReportDetail.DETAILED, tokenBudget = 2200)
        assertTrue(assessResearchCoverage(questions, selected.claims, selected.studies).complete)
        assertTrue(selected.json().toString().toByteArray().size <= 6600)
        assertTrue(disagreement in ResearchDeliveryPacket.build(snapshot).claims)
    }

    @Test fun twoRegisteredLinksCannotTradeTheirLabelsOrImplyTwoCitations() {
        val data = packet()
        for (link in listOf("[S1](${unread.url})", "[S1] ${unread.url}", "[S1] [article](${unread.url})")) {
            val draft = "The trial enrolled 20 participants. $link"
            val result = ResearchDeliveryValidator.validate(ResearchReportReferences.render(draft, data), data)
            assertTrue("CITATION_TARGET_MISMATCH" in result.issues)
            assertTrue(result.citedIds.isEmpty())
            assertTrue("CITATION_TARGET_MISMATCH" in ResearchReportRepair.sectionIssues(draft, data))
        }
        assertEquals(setOf("S1"), ResearchReportReferences.cited("[S1](${read.url})", data))
    }

    @Test fun directionContextUnitsAndReviewReceiptsAreDistinctRequirements() {
        val exact = "The device supports offline mode."
        val source = read.copy(title = "Offline mode", passage = "$exact The measured latency was 25 ms under load during this test.")
        val claim = ResearchClaim(
            exact, "S1", exact, "Supported", "Q1", "Relevant", true,
            extractedBy = "openai/example", reviewedBy = "google/example", independentReview = true,
            sourceVersion = "v1", reviewedSourceVersion = "v1", passageHash = dev.chungjungsoo.gptmobile.data.research.researchHash(source.passage)
        )
        val snapshot = ResearchSnapshot("Offline mode", sources = listOf(source), claims = listOf(claim), questionPlan = listOf(ResearchQuestion("Q1", "Offline mode")), complete = true)
        val data = ResearchDeliveryPacket.build(snapshot, ResearchReportDetail.BRIEF)
        fun check(sentence: String): ResearchDeliveryValidator.Result {
            val text = ResearchReportReviewStatus.disclose("$sentence [S1]\n\n## References\n\n[S1] ${source.url}", data)
            return ResearchDeliveryValidator.validate(text, data)
        }
        assertTrue(check(exact).semanticCoverageVerified)
        assertFalse(check("The device supports an offline mode under specific conditions.").semanticCoverageVerified)
        val inverted = "The device does not support offline mode."
        assertTrue("CLAIM_DIRECTION_MISMATCH" in check(inverted).issues)
        assertTrue("CLAIM_DIRECTION_MISMATCH" in ResearchReportRepair.sectionIssues("$inverted [S1]", data))
        assertFalse(check(inverted).semanticCoverageVerified)
        assertTrue("NUMERICAL_OUTCOME_UNIT_MISMATCH" in check("Latency was 25 seconds.").issues)
        assertTrue("UNSOURCED_FACTUAL_PARAGRAPH" in ResearchDeliveryValidator.validate("The service costs $29 per month.", data).issues)
        assertEquals(ResearchReviewStatus.UNREVIEWED, ResearchReportReviewStatus.status(data))
        val verified = claim.copy(extractionInvocationId = "extract", reviewInvocationId = "review")
        val updated = data.copy(claims = listOf(verified))
        assertEquals(ResearchReviewStatus.REVIEWED, ResearchReportReviewStatus.status(updated))
        assertEquals(JsonPrimitive(1), updated.json()["independentReviewClaims"])
        assertTrue(ResearchReportReviewStatus.confidence(updated).contains("1 of 1"))
        assertEquals(ResearchReviewStatus.UNREVIEWED, ResearchReportReviewStatus.status(data.copy(claims = listOf(verified.copy(reviewInvocationId = "extract")))))
    }

    @Test fun missingEvidenceDoesNotTriggerAProseRewriteAndReportsRealCollectionCounts() = runTest {
        val snapshot = packet().snapshot.copy(
            questionPlan = listOf(ResearchQuestion("Q1", "Hydrogen inhalation safety")),
            claims = emptyList(),
            searches = 7,
            attempts = 9,
            sources = listOf(read, unread, unread.copy(id = "S7", equivalenceGroup = "additional"))
        )
        val data = ResearchDeliveryPacket.build(snapshot).copy(unread = listOf(unread))
        var calls = 0
        val writer = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                calls++
                emit(ProviderEvent.TextDelta("The trial enrolled 20 participants. [S1]"))
                emit(ProviderEvent.Completed)
            }
        }
        val receipts = mutableListOf<ResearchDeliveryReceipt>()
        val session = ResearchDeliverySession(writer, { data }, expectResearch = true, saveReceipt = { receipts += it }) { _, _ -> writer }
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, calls)
        assertFalse(receipts.single().retryEligible)
        assertEquals("QUESTION_EVIDENCE_UNCOVERED", receipts.single().issueCodes.first())
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().single().text.contains("20 participants"))
        val details = requireNotNull(events.filterIsInstance<ProviderEvent.Failed>().single().failureDetails)
        assertEquals(JsonPrimitive("retrieval"), details["failed_stage"])
        assertEquals(JsonPrimitive(7), details["research_searches"])
        assertEquals(JsonPrimitive(9), details["research_attempts"])
        assertEquals(JsonPrimitive(3), details["research_discovered_sources"])
        assertEquals(JsonPrimitive(2), details["research_unread_sources"])
        assertEquals(JsonPrimitive(1), details["research_writer_sources"])
        assertFalse(events.any { it == ProviderEvent.Completed })
    }

    @Test fun writingRetryResumesOnlyMissingChaptersAndCannotRestoreItsOldPartial() = runTest {
        val data = ResearchDeliveryPacket.build(ResearchSnapshot("Hydrogen inhalation clinical trials", sources = listOf(read), complete = true))
        val saved = mutableMapOf<String, String>()
        val requests = mutableListOf<String>()
        val old = "Old partial report"
        val receipt = ResearchDeliveryReceipt(
            ResearchReportValidity.EVIDENCE_ONLY,
            true,
            dev.chungjungsoo.gptmobile.data.research.researchHash(data.json().toString()),
            dev.chungjungsoo.gptmobile.data.research.researchHash(old),
            sourceIds = listOf(read.id)
        )
        val writer = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                assertTrue(tools.isEmpty())
                assertTrue(exchanges.isEmpty())
                val part = when (requests.size) {
                    1 -> data.sections.take(4)
                    2 -> {
                        emit(ProviderEvent.Failed("Unavailable"))
                        return@flow
                    }
                    else -> data.sections.drop(4)
                }
                val body = part.joinToString("\n\n") { heading ->
                    val sentence = if (heading == "References") "[S1] ${read.url}" else "The trial enrolled 20 participants. [S1]"
                    "## $heading\n\n$sentence"
                }
                emit(ProviderEvent.TextDelta(body))
                emit(ProviderEvent.Completed)
            }
        }
        fun session() = ResearchDeliverySession(
            writer,
            { data },
            expectResearch = true,
            writingRetry = true,
            restorePublication = { old to receipt },
            loadSections = { saved.toMap() },
            saveSection = { _, heading, body -> saved[heading] = body }
        ) { prompt, textOnly ->
            assertTrue(textOnly)
            requests += prompt
            writer
        }
        val tools = listOf(AgentToolDefinition("read_url", "Network", JsonObject(emptyMap())))
        val initial = session().streamRound(tools, emptyList()).toList()
        assertTrue(initial.any { it is ProviderEvent.Failed })
        assertEquals(4, saved.size)
        val resumed = session().streamRound(tools, emptyList()).toList()
        assertEquals(3, requests.size)
        assertTrue(requests.last().substringBefore("Use the exact headings.").contains("References"))
        assertFalse(requests.last().substringBefore("Use the exact headings.").contains("Executive findings"))
        assertEquals(8, saved.size)
        assertTrue(resumed.any { it == ProviderEvent.Completed })
        val report = resumed.filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertFalse(old in report)
        data.sections.forEach { assertTrue(report.contains("## $it")) }
    }
}
