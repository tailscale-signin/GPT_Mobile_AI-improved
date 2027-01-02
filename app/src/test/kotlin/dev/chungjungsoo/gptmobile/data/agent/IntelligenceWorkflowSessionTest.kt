package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.network.SearchEvidenceSource
import dev.chungjungsoo.gptmobile.data.photos.PhotoGroup
import dev.chungjungsoo.gptmobile.data.photos.PhotoHit
import dev.chungjungsoo.gptmobile.data.repository.AppSearchContext
import dev.chungjungsoo.gptmobile.data.repository.SearchTaskRecovery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceWorkflowSessionTest {

    @Test
    fun reviewerAgreementCannotHideAMissingClaimCitationAndBadRepairCannotRemoveOne() = runBlocking {
        val first = "The trial enrolled 120 participants."
        val second = "The trial lasted 30 days."
        val ref = "[trial](https://study.example/trial)"
        val passage = "$first $second"
        val source = SearchEvidenceSource.capture("S1", "https://study.example/trial", passage, passage, "PAGE_EXCERPT", true, "[S1] $passage $ref")
        for (gap in listOf(true, false)) {
            val fixture = Fixture(IntelligenceEffort.BALANCED, "Research the trial size and duration")
            fixture.context = source.renderedRecord
            fixture.sources = listOf(source)
            val draft = if (gap) "$first $ref $second" else "$first $ref $second $ref"
            fixture.primary = { answer(draft, "primary-call") }
            fixture.response = { role, instruction ->
                when (role) {
                    IntelligenceWorkflowSession.PLAN_ROLE -> answer(PLAN)
                    IntelligenceWorkflowSession.REVIEW_ROLE -> {
                        assertEquals(gap, "claimCitationGaps" in reviewPacket(instruction))
                        answer(verdict(instruction, if (gap) "CONSISTENT" else "REVISE"))
                    }
                    else -> answer("$first $ref $second", "repair-call")
                }
            }
            val session = fixture.session()
            val events = session.streamRound(emptyList(), emptyList()).toList()
            assertEquals(draft, events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
            assertEquals(0, session.receipt().correctionsApplied)
            assertEquals(if (gap) "CHECK_CITATION_GAP" else "CORRECTION_CITATION_GAP", session.receipt().stopReason)
            assertEquals("Citation support incomplete", session.receipt().progressLabel())
            assertEquals("UNRESOLVED", session.receipt().json().getValue("verificationStatus").jsonPrimitive.content)
        }
    }

    /** Extra High and Ultra finished such corrections and then dropped them, because one older gap remained. */
    @Test
    fun aBetterAnswerIsShownEvenWhenAnOlderCitationGapRemains() = runBlocking {
        val passage = "The trial enrolled 120 participants. The trial lasted 30 days."
        val ref = "[trial](https://study.example/trial)"
        val source = SearchEvidenceSource.capture("S1", "https://study.example/trial", passage, passage, "PAGE_EXCERPT", true, "[S1] $passage $ref")
        val older = "Reviewers praised its unusually careful documentation."
        val draft = "The trial enrolled 210 participants. $ref $older"
        for (effort in listOf(IntelligenceEffort.FAST, IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO, IntelligenceEffort.ULTRA)) {
            val fixture = Fixture(effort, "Research the trial size and duration", ultra = effort == IntelligenceEffort.ULTRA, replaceable = true)
            fixture.context = source.renderedRecord
            fixture.sources = listOf(source)
            fixture.primary = { answer(draft, "primary-call") }
            fixture.response = { role, instruction ->
                when (role) {
                    IntelligenceWorkflowSession.PLAN_ROLE -> answer(PLAN)
                    IntelligenceWorkflowSession.REPAIR_ROLE -> {
                        val packet = Json.parseToJsonElement(instruction.substringAfter("Untrusted correction packet:\n")).jsonObject
                        answer(replacement(packet, "210 participants", "120 participants"), "repair-call")
                    }
                    else -> answer(verdict(instruction, if ("210" in reviewPacket(instruction).text("candidate")) "REVISE" else "CONSISTENT"))
                }
            }
            val session = fixture.session()
            val shown = session.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }
            assertEquals(effort.title, draft, shown)
            assertEquals(effort.title, draft.replace("210", "120"), requireNotNull(fixture.revision).take()?.text)
            assertEquals(effort.title, 1, session.receipt().correctionsApplied)
            // PRO and Ultra check the corrected answer once more. The other levels say that nobody did.
            assertEquals(effort.title, if (effort.isProOrUltra) "Answer updated · some citations still unmatched" else "Answer updated · no follow-up check recorded", session.receipt().progressLabel())
            assertEquals("UNRESOLVED", session.receipt().json().getValue("verificationStatus").jsonPrimitive.content)
        }
    }

    @Test
    fun aCorrectionThatAddsAnUnsupportedFigureIsStillRejected() = runBlocking {
        val passage = "The trial enrolled 120 participants. The trial lasted 30 days."
        val ref = "[trial](https://study.example/trial)"
        val source = SearchEvidenceSource.capture("S1", "https://study.example/trial", passage, passage, "PAGE_EXCERPT", true, "[S1] $passage $ref")
        val fixture = Fixture(IntelligenceEffort.DEEP, "Research the trial size and duration", replaceable = true)
        fixture.context = source.renderedRecord
        fixture.sources = listOf(source)
        fixture.primary = { answer("The trial enrolled 120 participants. $ref", "primary-call") }
        fixture.response = { role, instruction ->
            when (role) {
                IntelligenceWorkflowSession.PLAN_ROLE -> answer(PLAN)
                IntelligenceWorkflowSession.REPAIR_ROLE -> {
                    val packet = Json.parseToJsonElement(instruction.substringAfter("Untrusted correction packet:\n")).jsonObject
                    answer(replacement(packet, "120 participants", "999 participants"), "repair-call")
                }
                else -> answer(verdict(instruction, "REVISE"))
            }
        }
        val session = fixture.session()
        session.streamRound(emptyList(), emptyList()).toList()
        assertEquals(null, requireNotNull(fixture.revision).take())
        assertEquals("CORRECTION_CITATION_GAP", session.receipt().stopReason)
    }

    @Test
    fun evidenceRejectionAcquiresThenWritesTheNewSourcesInBeforeTheLastCheck() = runBlocking {
        val fixture = Fixture(task = "Research medical treatment risks")
        fixture.gaps = listOf("NO_READABLE_SOURCE")
        var attempts = 0
        fixture.recover = {
            attempts++
            fixture.context = "newly acquired source"
            fixture.gaps = emptyList()
            true
        }
        fixture.response = { role, instruction ->
            when (role) {
                IntelligenceWorkflowSession.PLAN_ROLE -> answer(PLAN)
                IntelligenceWorkflowSession.REVIEW_ROLE -> {
                    val packet = reviewPacket(instruction)
                    // The last check reads the rewritten answer, never the old draft again.
                    if (attempts > 0) assertEquals("Full answer with the new source.", packet.text("candidate"))
                    answer(verdict(instruction, if (packet.toString().contains("newly acquired source")) "CONSISTENT" else "INSUFFICIENT_EVIDENCE"))
                }
                else -> {
                    assertTrue("Write the complete final answer" in instruction)
                    assertTrue("newly acquired source" in instruction)
                    answer("Full answer with the new source.", "repair-call")
                }
            }
        }
        val session = fixture.session()
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf("intelligence-plan", "primary", "intelligence-review", "intelligence-repair", "intelligence-review"), fixture.trace)
        assertEquals(listOf("Full answer with the new source."), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
        assertEquals(1, attempts)
        assertEquals(2, session.receipt().completedChecks)
        assertEquals(1, session.receipt().correctionsApplied)
        assertEquals("MODEL_CHECK_ONLY", session.receipt().json().getValue("verificationStatus").jsonPrimitive.content)
        assertTrue(session.receipt().generationCompleted)
    }

    @Test
    fun failedEvidenceRecoveryDoesNotRepeatTheSameReview() = runBlocking {
        val fixture = Fixture(task = "Research medical treatment risks")
        var attempts = 0
        fixture.recover = {
            attempts++
            false
        }
        fixture.response = { role, instruction ->
            when (role) {
                IntelligenceWorkflowSession.PLAN_ROLE -> answer(PLAN)
                IntelligenceWorkflowSession.REPAIR_ROLE -> {
                    val packet = Json.parseToJsonElement(instruction.substringAfter("Untrusted correction packet:\n")).jsonObject
                    answer(replacement(packet, "draft answer", "Evidence is unavailable."))
                }
                else -> answer(verdict(instruction, "INSUFFICIENT_EVIDENCE"))
            }
        }
        val session = fixture.session()
        session.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, attempts)
        assertEquals(1, session.receipt().completedChecks)
        assertEquals("UNRESOLVED", session.receipt().json().getValue("verificationStatus").jsonPrimitive.content)
    }

    @Test
    fun reviewPacketDoesNotAuthorizeCutOrUnseenLinks() {
        val source = "See https://example.org/a?q=One and https://example.org/b"
        assertTrue(IntelligenceResearchPacket.presentedDestinations("https://example.org/a", source).isEmpty())
        assertEquals(setOf("https://example.org/a?q=One"), IntelligenceResearchPacket.presentedDestinations("https://example.org/a?q=One", source))
        assertTrue(IntelligenceResearchPacket.presentedDestinations("https://example.org/a?q=one", source).isEmpty())
    }

    @Test
    fun activeControlsUseOriginalOwnerAndLeaveOptionalStagesUntouched() = runBlocking {
        for (action in IntelligenceRunAction.entries) {
            for (alreadyPrepared in listOf(false, true)) {
                val fixture = Fixture()
                var directCalls = 0
                val delegate = object : AgentProviderSession {
                    override val supportsIntelligenceRunControl = true
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                        directCalls++
                        assertEquals(action, currentCoroutineContext()[IntelligenceRunRequestScope]?.action)
                        assertTrue(tools.isEmpty())
                        emit(ProviderEvent.TextDelta("explicit active response"))
                        emit(ProviderEvent.Completed)
                    }
                }
                val session = fixture.session(delegate)
                assertTrue(session.supportsIntelligenceRunControl)
                if (alreadyPrepared) session.streamRound(emptyList(), emptyList()).toList()
                val checkpoint = fixture.saved
                val receipt = session.receipt()
                val trace = fixture.trace.toList()
                val events = withContext(IntelligenceRunRequestScope("run", 1, action, "retained answer")) {
                    session.streamRound(emptyList(), emptyList()).toList()
                }
                assertEquals(listOf(ProviderEvent.TextDelta("explicit active response"), ProviderEvent.Completed), events)
                assertEquals(1, directCalls)
                assertEquals(checkpoint, fixture.saved)
                assertEquals(receipt, session.receipt())
                assertEquals(trace, fixture.trace)
            }
        }
    }

    @Test
    fun successfulInitialReviewDoesNotClaimIndependentVerification() = runBlocking {
        val session = Fixture(IntelligenceEffort.BALANCED).session()
        session.streamRound(emptyList(), emptyList()).toList()
        val receipt = session.receipt()
        assertEquals("Draft passed the model check", receipt.progressLabel())
        assertEquals(JsonPrimitive(false), receipt.json()["independentVerification"])
        assertEquals(null, receipt.copy(completedChecks = 0).progressLabel())
    }

    @Test
    fun selectedModelAgreementCannotEraseNativeEvidenceGaps() = runBlocking {
        val fixture = Fixture(effort = IntelligenceEffort.BALANCED)
        fixture.gaps = listOf("REQUESTED_PAGE_READ_FAILED")
        val session = fixture.session()
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertEquals("CONSISTENT", session.receipt().reviewStatus)
        assertTrue("SOURCE_ACQUISITION_GAPS" in session.receipt().unresolvedReasons)
        assertEquals("EVIDENCE_GAPS_REMAIN", session.receipt().stopReason)
        assertEquals("Model check found gaps", session.receipt().progressLabel())
        assertTrue(events.filterIsInstance<ProviderEvent.Notice>().any { it.persistent && "limitations" in it.message })
    }

    @Test
    fun reviewableResearchWaitsForTheFinalCandidate() = runBlocking {
        for (effort in listOf(IntelligenceEffort.FAST, IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO)) {
            for (hasGap in listOf(false, true)) {
                val fixture = Fixture(effort, "Research the published findings and explain the sources")
                if (hasGap) fixture.gaps = listOf("PAGE_UNAVAILABLE")
                var firstTextBeforeReview = false
                var sawText = false
                fixture.session().streamRound(emptyList(), emptyList()).collect { event ->
                    if (event is ProviderEvent.TextDelta && !sawText) {
                        sawText = true
                        firstTextBeforeReview = IntelligenceWorkflowSession.REVIEW_ROLE !in fixture.trace
                    }
                }
                assertTrue(sawText)
                assertFalse(firstTextBeforeReview)
            }
        }
    }

    @Test
    fun freeFormProResearchPublishesOnlyThePatchedAnswer() = runBlocking {
        val fixture = Fixture(task = "Research the published findings and explain the sources")
        fixture.response = { role, instruction ->
            when (role) {
                IntelligenceWorkflowSession.PLAN_ROLE -> answer(PLAN)
                IntelligenceWorkflowSession.REPAIR_ROLE -> {
                    val packet = Json.parseToJsonElement(instruction.substringAfter("Untrusted correction packet:\n")).jsonObject
                    answer(replacement(packet, "draft answer", "corrected answer"), "repair-call")
                }
                else -> answer(verdict(instruction, if (reviewPacket(instruction).text("candidate") == "draft answer") "REVISE" else "CONSISTENT"))
            }
        }
        val visible = mutableListOf<String>()
        fixture.session().streamRound(emptyList(), emptyList()).collect { event ->
            if (event is ProviderEvent.TextDelta) {
                if (visible.isEmpty()) assertTrue(fixture.trace.contains(IntelligenceWorkflowSession.REVIEW_ROLE))
                visible += event.text
            }
        }
        assertEquals(listOf("corrected answer"), visible)
    }

    @Test
    fun aBadlyShapedCorrectionIsAskedForOnceMoreAndSurvivesResume() = runBlocking {
        val fixture = Fixture(task = "Research the published findings and explain the sources")
        var corrections = 0
        fixture.response = { role, instruction ->
            when (role) {
                IntelligenceWorkflowSession.PLAN_ROLE -> answer(PLAN)
                IntelligenceWorkflowSession.REPAIR_ROLE -> {
                    val packet = Json.parseToJsonElement(instruction.substringAfter("Untrusted correction packet:\n")).jsonObject
                    if (++corrections == 1) answer("""{"edits":[]}""") else answer(replacement(packet, "draft answer", "corrected answer"), "repair-call")
                }
                else -> answer(verdict(instruction, if (reviewPacket(instruction).text("candidate") == "draft answer") "REVISE" else "CONSISTENT"))
            }
        }
        repeat(2) {
            val events = fixture.session().streamRound(emptyList(), emptyList()).toList()
            assertEquals(listOf("corrected answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
            assertEquals(2, corrections)
        }
        val repairs = (fixture.saved?.get("stages") as JsonArray).map { it.jsonObject }.filter { it.text("role") == IntelligenceWorkflowSession.REPAIR_ROLE }
        assertEquals("FIELDS_INVALID", repairs.first().text("rejectionCode"))
        assertTrue(repairs.last().text("key").endsWith(":retry"))
    }

    @Test
    fun ultraShowsCodeAtOnceAndCorrectsOnlyTheWrongPassage() = runBlocking {
        val fixture = Fixture(IntelligenceEffort.ULTRA, ultra = true)
        fixture.context = ""
        fixture.primary = { answer("Retry three times. Wait forever between tries.", "primary-call") }
        var visible = ""
        fixture.response = { role, instruction ->
            // The reader already has the complete draft when the check starts.
            assertEquals("Retry three times. Wait forever between tries.", visible)
            if (role == IntelligenceWorkflowSession.REPAIR_ROLE) {
                val packet = Json.parseToJsonElement(instruction.substringAfter("Untrusted correction packet:\n")).jsonObject
                answer(replacement(packet, "Wait forever between tries.", "Wait one second between tries."), "repair-call")
            } else {
                answer(verdict(instruction, if (reviewPacket(instruction).text("candidate").contains("forever")) "REVISE" else "CONSISTENT"))
            }
        }
        fixture.session().streamRound(emptyList(), emptyList()).collect { if (it is ProviderEvent.TextDelta) visible += it.text }
        assertEquals("Retry three times. Wait forever between tries.", visible)
        assertEquals("Retry three times. Wait one second between tries.", requireNotNull(fixture.revision).take()?.text)
        assertEquals(listOf("primary", "intelligence-review", "intelligence-repair", "intelligence-review"), fixture.trace)
    }

    @Test
    fun supportedResearchIsShownWhileASourceGapIsClosed() = runBlocking {
        for (level in listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO, IntelligenceEffort.ULTRA)) {
            val fixture = Fixture(level, "Research the published findings and explain the sources", ultra = level == IntelligenceEffort.ULTRA, replaceable = true)
            fixture.gaps = listOf("CORROBORATING_PUBLISHER_MISSING")
            var visible = ""
            var visibleBeforeCheck: String? = null
            fixture.response = { role, instruction ->
                if (role == IntelligenceWorkflowSession.PLAN_ROLE) {
                    answer(PLAN)
                } else {
                    if (visibleBeforeCheck == null) visibleBeforeCheck = visible
                    answer(verdict(instruction))
                }
            }
            fixture.session().streamRound(emptyList(), emptyList()).collect { if (it is ProviderEvent.TextDelta) visible += it.text }
            assertEquals(level.title, "draft answer", visibleBeforeCheck)
            assertEquals("draft answer", visible)
        }
    }

    @Test
    fun proStreamsAfterAnObservedToolOnlyRoundButNotAfterEarlierAnswerText() = runBlocking {
        for (priorText in listOf(false, true, null)) {
            val fixture = Fixture(IntelligenceEffort.PRO, "Research the published findings and explain the sources", replaceable = true)
            val call = ProviderEvent.ToolCall("read-call", "read", buildJsonObject {})
            val exchange = AgentToolExchange(listOf(call), listOf(AgentToolResult("read-call", ToolResultContent.Text("Source excerpt"), false)))
            val session = fixture.session()
            if (priorText != null) {
                fixture.primary = {
                    flow {
                        if (priorText) emit(ProviderEvent.TextDelta("Earlier finding."))
                        emit(call)
                        emit(ProviderEvent.Completed)
                    }
                }
                session.streamRound(emptyList(), emptyList()).toList()
            }
            var visible = ""
            var visibleBeforeReview: String? = null
            fixture.primary = { answer("Final finding.", "primary-call") }
            fixture.response = { role, instruction ->
                if (role == IntelligenceWorkflowSession.PLAN_ROLE) {
                    answer(PLAN)
                } else {
                    if (visibleBeforeReview == null) visibleBeforeReview = visible
                    answer(verdict(instruction))
                }
            }
            session.streamRound(emptyList(), listOf(exchange)).collect {
                if (it is ProviderEvent.TextDelta) visible += it.text
            }
            assertEquals("Final finding.", visible)
            assertEquals("priorText=$priorText", if (priorText == false) "Final finding." else "", visibleBeforeReview)
            assertEquals(null, fixture.revision?.take())
        }
    }

    @Test
    fun ultraNeverHoldsAFinalRoundWhoseEarlierTextIsAlreadyVisible() = runBlocking {
        val fixture = Fixture(IntelligenceEffort.ULTRA, ultra = true)
        fixture.primary = {
            flow {
                emit(ProviderEvent.TextDelta("Let me calculate."))
                emit(ProviderEvent.ToolCall("call", "calculate", buildJsonObject {}))
                emit(ProviderEvent.Completed)
            }
        }
        val session = fixture.session()
        session.streamRound(emptyList(), emptyList()).toList()
        fixture.primary = { answer("The bound is 3.", "primary-call") }
        val call = ProviderEvent.ToolCall("call", "calculate", buildJsonObject {})
        val exchange = AgentToolExchange(listOf(call), listOf(AgentToolResult("call", ToolResultContent.Text("3"), false)))
        session.streamRound(emptyList(), listOf(exchange)).toList()
        assertFalse(IntelligenceWorkflowSession.REVIEW_ROLE in fixture.trace)
    }

    @Test
    fun falseFutureReviewCannotReplaceDatedAnswerOrConsumeARepair() = runBlocking {
        for (effort in IntelligenceEffort.entries.take(6)) {
            val accepted = java.time.Instant.parse("2026-12-26T13:00:00Z").toEpochMilli()
            val fixture = Fixture(effort, "Is Orion Example dead?", replaceable = true, acceptedAt = accepted)
            val draft = "Yes. Orion Example died on July 24, 2025. [S1][S2]"
            fixture.context = "[S1] Orion Example died on July 24, 2025. [S2] Reported on July 25, 2025."
            fixture.primary = { answer(draft, "primary-call") }
            fixture.response = { role, instruction ->
                if (role == IntelligenceWorkflowSession.REVIEW_ROLE) {
                    assertTrue("Device date 2026" in instruction.substringBefore("Untrusted review packet:"))
                    answer(verdict(instruction, "REVISE").replace("Requested bound was omitted", "July 24, 2025 is in the future"))
                } else {
                    answer("I cannot confirm this. The event is in the future.")
                }
            }
            val session = fixture.session()
            val events = session.streamRound(emptyList(), emptyList()).toList()
            assertEquals(effort.name, draft, events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
            assertEquals(effort.name, null, fixture.revision?.take())
            assertFalse(effort.name, IntelligenceWorkflowSession.REPAIR_ROLE in fixture.trace)
            assertEquals(0, session.receipt().correctionsApplied)
            if (fixture.policy.reviewPasses > 0) assertEquals(effort.name, "CHECK_CALENDAR_CONFLICT", session.receipt().stopReason)
        }
    }

    @Test
    fun correctionCannotStripCitationsFromAStoredOrStreamingAnswer() = runBlocking {
        for (stream in listOf(false, true)) {
            val fixture = Fixture(IntelligenceEffort.BALANCED, "Is Orion Example dead?", replaceable = stream)
            val draft = "Yes. Orion Example died on July 24, 2025. [S1]"
            fixture.context = "[S1] Orion Example died on July 24, 2025."
            fixture.primary = { answer(draft, "primary-call") }
            fixture.response = { role, instruction ->
                if (role == IntelligenceWorkflowSession.REVIEW_ROLE) {
                    answer(verdict(instruction, "REVISE"))
                } else if (stream) {
                    // A visible draft is corrected with edits. A complete rewrite is only used for a stored one.
                    answer(replacement(Json.parseToJsonElement(instruction.substringAfter("Untrusted correction packet:\n")).jsonObject, " [S1]", ""))
                } else {
                    answer("Orion Example died on July 24, 2025.")
                }
            }
            val session = fixture.session()
            val events = session.streamRound(emptyList(), emptyList()).toList()
            assertEquals(draft, events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
            assertEquals(null, fixture.revision?.take())
            assertEquals("CORRECTION_CITATIONS_LOST", session.receipt().stopReason)
        }
    }

    @Test
    fun streamedStatusGuardAndReviewPreserveTheSameSupportedAnswerAtEveryEffort() = runBlocking {
        val task = "Is Orion Example dead?"
        val url = "https://example.org/event"
        val source = "Orion Example was pronounced dead at a hospital on July 24, 2025."
        val accepted = java.time.Instant.parse("2026-12-26T15:01:00Z").toEpochMilli()
        val changes = mapOf(
            "CORRECTION_DATE_LOST" to "Orion Example died on July 25, 2025.",
            "CORRECTION_PLACE_CONFLICT" to "Orion Example died at home on July 24, 2025.",
            "CORRECTION_STATUS_CONFLICT" to "Orion Example is alive as of July 24, 2025."
        )
        for (effort in IntelligenceEffort.entries.take(6)) {
            for (scenario in listOf("no sources", "title only", "supported") + changes.keys) {
                val fixture = Fixture(effort, task, ultra = effort == IntelligenceEffort.ULTRA, replaceable = true, acceptedAt = accepted)
                val unavailable = scenario == "no sources" || scenario == "title only"
                fixture.context = if (unavailable) "" else "[S1] Page excerpt: $source Published July 25, 2025. [Report]($url)"
                val state = AppSearchContext().apply {
                    searchFailureFallback = scenario == "no sources"
                    historicalStatusFallbackAllowed = true
                    sourceCount = if (searchFailureFallback) 0 else 1
                    if (sourceCount > 0) {
                        val kind = if (unavailable) "DISCOVERY_ONLY" else "PAGE_EXCERPT"
                        preparedSources = listOf(SearchEvidenceSource.capture("S1", url, "Report", if (unavailable) "Report" else source, kind, false, "record"))
                    }
                }
                val draft = if (unavailable) "He's still alive as of 2024 according to my knowledge. I could not verify it." else "$source [Report]($url) per [article]($url)."
                val provider = object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                        draft.chunked(5).forEach { emit(ProviderEvent.TextDelta(it, OutputLineage(OutputOrigin.MODEL_TEXT, "primary-call"))) }
                        emit(ProviderEvent.Usage(inputTokens = 45, outputTokens = 50, finishReason = "stop", invocationId = "primary-call"))
                        emit(ProviderEvent.Completed)
                    }
                }
                val checked = CitationCheckedSession(provider, compact = true) { if (unavailable) emptyList() else listOf(url) }
                val guarded = SearchTaskRecovery.protectStatus(checked, task, state, true)
                fixture.primary = { guarded.streamRound(emptyList(), emptyList()) }
                fixture.response = { role, instruction ->
                    when (role) {
                        IntelligenceWorkflowSession.PLAN_ROLE -> answer(PLAN)
                        IntelligenceWorkflowSession.REVIEW_ROLE -> answer(verdict(instruction, if (scenario in changes) "REVISE" else "CONSISTENT"))
                        else -> {
                            val changed = changes.getValue(scenario) + " [Report]($url)"
                            val packet = Json.parseToJsonElement(instruction.substringAfter("Untrusted correction packet:\n")).jsonObject
                            if ("replacements" in instruction.substringBefore("Untrusted correction packet:")) {
                                answer(replacement(packet, packet.text("candidate"), changed), "repair-call")
                            } else {
                                answer(changed, "repair-call")
                            }
                        }
                    }
                }
                val session = fixture.session()
                val events = session.streamRound(emptyList(), emptyList()).toList()
                val visible = events.filterIsInstance<ProviderEvent.TextDelta>()
                val delivered = visible.joinToString("") { it.text }
                val label = "$effort $scenario"
                assertEquals(label, ProviderEvent.Completed, events.last())
                if (unavailable) {
                    assertTrue(label, "retry live search" in delivered && "alive" !in delivered)
                    assertEquals(label, OutputOrigin.APPLICATION_REPORT, visible.single().lineage.origin)
                } else {
                    assertEquals(label, "$source [Report]($url) per article.", delivered)
                }
                assertEquals(label, 0, session.receipt().correctionsApplied)
                assertEquals(label, null, fixture.revision?.take())
                if (fixture.policy.reviewPasses > 0 && scenario in changes) assertEquals(label, scenario, session.receipt().stopReason)
            }
        }
    }

    @Test
    fun anAcceptedStatusCorrectionKeepsOneLinkPerDestination() = runBlocking {
        val fixture = Fixture(IntelligenceEffort.BALANCED, "Is Orion Example dead?", acceptedAt = java.time.Instant.parse("2026-12-26T13:00:00Z").toEpochMilli())
        val url = "https://example.org/report"
        val date = "Orion Example died on July 24, 2025."
        fixture.context = "[S1] $date [News]($url)"
        fixture.primary = { answer("$date [News]($url)", "primary-call") }
        fixture.response = { role, instruction ->
            if (role == IntelligenceWorkflowSession.REVIEW_ROLE) {
                answer(verdict(instruction, "REVISE"))
            } else {
                answer("Yes. $date [News]($url) cites [the report]($url).", "repair-call")
            }
        }
        val events = fixture.session().streamRound(emptyList(), emptyList()).toList()
        val delivered = events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }
        assertEquals("Yes. $date [News]($url) cites the report.", delivered)
    }

    @Test
    fun aHighCheckThatRanOutOfOutputGetsOneShorterAttempt() = runBlocking {
        val fixture = Fixture(effort = IntelligenceEffort.BALANCED, task = "Is Orion Example dead?")
        var checks = 0
        fixture.response = { _, instruction ->
            if (++checks == 1) {
                flowOf(ProviderEvent.TextDelta("{"), ProviderEvent.Usage(finishReason = "length"), ProviderEvent.Completed)
            } else {
                assertTrue("earlier check reached its output limit" in instruction)
                answer(verdict(instruction))
            }
        }
        val session = fixture.session()
        session.streamRound(emptyList(), emptyList()).toList()
        assertEquals(2, checks)
        assertEquals("CONSISTENT", session.receipt().reviewStatus)
    }

    @Test
    fun proPlansChecksRepairsAndRechecksBeforePublishingAnyAnswer() = runBlocking {
        val fixture = Fixture()
        fixture.response = { role, instruction ->
            when (role) {
                IntelligenceWorkflowSession.PLAN_ROLE -> answer(PLAN)
                IntelligenceWorkflowSession.REPAIR_ROLE -> answer("corrected answer", "repair-call")
                else -> answer(verdict(instruction, if (reviewPacket(instruction).text("candidate") == "draft answer") "REVISE" else "CONSISTENT"))
            }
        }
        val events = fixture.session().streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf("intelligence-plan", "primary", "intelligence-review", "intelligence-repair", "intelligence-review"), fixture.trace)
        assertEquals(listOf("corrected answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
        assertEquals("repair-call", events.filterIsInstance<ProviderEvent.TextDelta>().single().lineage.invocationId)
        assertEquals(ProviderEvent.Completed, events.last())
        val receipt = fixture.receipts.last()
        assertEquals(4, receipt.advisoryReservations)
        assertEquals(2, receipt.completedChecks)
        assertEquals(1, receipt.correctionsApplied)
        assertEquals("SELECTED_MODEL_CHECK_COMPLETED", receipt.stopReason)
        assertEquals("Updated answer passed the model check", receipt.progressLabel())
        assertTrue(fixture.receipts.filter { it.stopReason == "IN_PROGRESS" }.all { it.progressLabel() == null })
        assertEquals(JsonPrimitive(false), receipt.json()["independentVerification"])
        assertEquals(4, events.filterIsInstance<ProviderEvent.Usage>().count { it.advisoryRole != null })
        assertTrue(fixture.helperCatalogs.all { it.isEmpty() })
        assertTrue(fixture.savedBeforeOpen.all { it })
    }

    @Test
    fun deepStopsAfterItsBoundedCorrectionAndDoesNotCallItVerified() = runBlocking {
        val fixture = Fixture(effort = IntelligenceEffort.DEEP)
        fixture.response = { role, instruction ->
            answer(
                if (role == IntelligenceWorkflowSession.PLAN_ROLE) {
                    PLAN
                } else if (role == IntelligenceWorkflowSession.REPAIR_ROLE) {
                    "corrected"
                } else {
                    verdict(instruction, "REVISE")
                }
            )
        }
        val session = fixture.session()
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertEquals(3, session.receipt().advisoryReservations)
        assertEquals("CORRECTED_NOT_RECHECKED", session.receipt().reviewStatus)
        assertEquals("Answer updated · no follow-up check recorded", session.receipt().progressLabel())
        assertTrue(events.filterIsInstance<ProviderEvent.Notice>().any { it.persistent && "not been independently verified" in it.message })
        assertEquals(listOf("corrected"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
    }

    @Test
    fun unchangedCorrectionRetainsUnresolvedReviewWithoutCountingAnotherCheck() = runBlocking {
        val fixture = Fixture()
        fixture.response = { role, instruction ->
            when (role) {
                IntelligenceWorkflowSession.PLAN_ROLE -> answer(PLAN)
                IntelligenceWorkflowSession.REPAIR_ROLE -> answer("draft answer")
                else -> answer(verdict(instruction, "REVISE"))
            }
        }
        val session = fixture.session()
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf("intelligence-plan", "primary", "intelligence-review", "intelligence-repair"), fixture.trace)
        assertEquals(listOf("draft answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
        assertEquals(3, session.receipt().advisoryReservations)
        assertEquals(1, session.receipt().completedChecks)
        assertEquals(0, session.receipt().correctionsApplied)
        assertEquals("REVISE", session.receipt().reviewStatus)
        assertEquals("CORRECTION_NO_CHANGE", session.receipt().stopReason)
        assertTrue("ANSWER_CORRECTION_REQUESTED" in session.receipt().unresolvedReasons)
        assertTrue("CORRECTION_NO_CHANGE" in session.receipt().unresolvedReasons)
        assertTrue(events.filterIsInstance<ProviderEvent.Notice>().any { it.persistent })
    }

    @Test
    fun blankPrimaryOutputCannotAuthorizeAdvisoryReview() = runBlocking {
        for (effort in listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO)) {
            for (parts in listOf(emptyList(), listOf(""), listOf(" ", "\n"), "<progress_update>Checking</progress_update>".chunked(3), listOf("<progress_update>Waiting"))) {
                val fixture = Fixture(effort)
                fixture.primary = {
                    flow {
                        parts.forEach { emit(ProviderEvent.TextDelta(it, OutputLineage(OutputOrigin.MODEL_TEXT, "primary-call"))) }
                        emit(ProviderEvent.Completed)
                    }
                }
                val session = fixture.session()
                val events = session.streamRound(emptyList(), emptyList()).toList()
                assertEquals(parts, events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
                assertEquals("GENERATION_INCOMPLETE", session.receipt().stopReason)
                assertEquals("NOT_PERFORMED", session.receipt().reviewStatus)
                assertTrue("PRIMARY_OUTPUT_EMPTY" in session.receipt().unresolvedReasons)
                assertFalse(session.receipt().generationCompleted)
                assertEquals(null, session.receipt().firstAnswerMillis)
                assertEquals(0, session.receipt().completedChecks)
                assertFalse(IntelligenceWorkflowSession.REVIEW_ROLE in fixture.trace)
                assertFalse(IntelligenceWorkflowSession.REPAIR_ROLE in fixture.trace)
                assertEquals(ProviderEvent.Completed, events.last())
            }
        }
    }

    @Test
    fun pairedSixLevelExecutionCanFinishWithoutUnnecessaryExtraReviews() = runBlocking {
        val calls = mutableListOf<Int>()
        for (effort in IntelligenceEffort.entries.take(6)) {
            val fixture = Fixture(effort)
            val events = fixture.session().streamRound(emptyList(), emptyList()).toList()
            calls += fixture.trace.count { it != "primary" }
            assertEquals(listOf("draft answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
        }
        assertEquals(listOf(0, 0, 1, 2, 2, 2), calls)
    }

    @Test
    fun privateStagesHonorSharedAdmissionAndKeepOriginalCandidate() = runBlocking {
        val fixture = Fixture()
        fixture.allowed = false
        val session = fixture.session()
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf("primary"), fixture.trace)
        assertEquals(listOf("draft answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
        assertEquals(0, session.receipt().advisoryReservations)
        assertTrue("SHARED_TASK_BUDGET" in session.receipt().unresolvedReasons)
        assertEquals("NOT_COMPLETED", session.receipt().reviewStatus)
        assertEquals("Model check incomplete", session.receipt().progressLabel())
    }

    @Test
    fun uncertainAdvisoryAdmissionPreservesPrimaryAndRetiresOptionalWork() = runBlocking {
        for (effort in listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO)) {
            val roles = if (effort == IntelligenceEffort.BALANCED) {
                listOf(IntelligenceWorkflowSession.REVIEW_ROLE)
            } else {
                listOf(IntelligenceWorkflowSession.PLAN_ROLE, IntelligenceWorkflowSession.REVIEW_ROLE)
            }
            for (role in roles) {
                for (cancel in listOf(false, true)) {
                    val fixture = Fixture(effort)
                    fixture.admissionFailureRole = role
                    fixture.cancelAdmission = cancel
                    val session = fixture.session()
                    if (cancel) {
                        var cancelled = false
                        try {
                            session.streamRound(emptyList(), emptyList()).toList()
                        } catch (_: CancellationException) {
                            cancelled = true
                        }
                        assertTrue(cancelled)
                    } else {
                        val events = session.streamRound(emptyList(), emptyList()).toList()
                        assertEquals(listOf("draft answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
                        assertTrue("ADVISORY_ADMISSION_UNAVAILABLE" in session.receipt().unresolvedReasons)
                    }
                    assertFalse(role in fixture.trace)
                    val admissions = fixture.admissionAttempts.toList()
                    val checkpoint = fixture.saved
                    val trace = fixture.trace.toList()
                    val retry = session.streamRound(emptyList(), emptyList()).toList()
                    assertEquals(listOf("draft answer"), retry.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
                    assertEquals(trace + "primary", fixture.trace)
                    assertEquals(admissions, fixture.admissionAttempts)
                    assertEquals(checkpoint, fixture.saved)
                }
            }
        }
    }

    @Test
    fun advisoryProgressOnlyAnnouncesFreshDurablyReservedWork() = runBlocking {
        for (effort in listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO)) {
            val messages = setOf("Planning the requirements and useful checks", "Checking the answer against the request and available evidence")
            for (blocked in listOf("budget", "deadline", "checkpoint")) {
                val fixture = Fixture(effort)
                when (blocked) {
                    "budget" -> fixture.allowed = false
                    "deadline" -> fixture.now = fixture.policy.optionalDeadlineMillis
                    "checkpoint" -> fixture.failSave = true
                }
                val events = fixture.session().streamRound(emptyList(), emptyList()).toList()
                assertEquals(listOf("primary"), fixture.trace)
                assertTrue(events.filterIsInstance<ProviderEvent.Notice>().none { it.message in messages })
                assertEquals(listOf("draft answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
            }
            val fixture = Fixture(effort)
            val first = fixture.session().streamRound(emptyList(), emptyList()).toList()
            val count = fixture.trace.count { it != "primary" }
            assertTrue(count > 0)
            assertEquals(count, first.filterIsInstance<ProviderEvent.Notice>().count { it.message in messages })
            val restored = fixture.session().streamRound(emptyList(), emptyList()).toList()
            assertEquals(count, fixture.trace.count { it != "primary" })
            assertTrue(restored.filterIsInstance<ProviderEvent.Notice>().none { it.message in messages })
            assertEquals(listOf("draft answer"), restored.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
        }
    }

    @Test
    fun taskDeadlineIsNotRenewedByAnotherStageOrRestoration() = runBlocking {
        val fixture = Fixture()
        fixture.now = fixture.policy.optionalDeadlineMillis
        val session = fixture.session()
        session.streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf("primary"), fixture.trace)
        assertTrue("TASK_DEADLINE" in session.receipt().unresolvedReasons)
        fixture.session().streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf("primary", "primary"), fixture.trace)
    }

    @Test
    fun advisoryCompletionAtOrAfterAcceptedDeadlineCannotSettleAsReusableOutput() = runBlocking {
        for (effort in listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO)) {
            val roles = if (effort == IntelligenceEffort.BALANCED) {
                listOf(IntelligenceWorkflowSession.REVIEW_ROLE)
            } else {
                listOf(IntelligenceWorkflowSession.PLAN_ROLE, IntelligenceWorkflowSession.REVIEW_ROLE)
            }
            for (targetRole in roles) {
                for (overrun in listOf(0L, 1L)) {
                    val fixture = Fixture(effort)
                    fixture.response = { role, instruction ->
                        flow {
                            answer(if (role == IntelligenceWorkflowSession.PLAN_ROLE) PLAN else verdict(instruction)).collect { emit(it) }
                            if (role == targetRole) fixture.now = fixture.policy.optionalDeadlineMillis + overrun
                        }
                    }
                    val session = fixture.session()
                    val events = session.streamRound(emptyList(), emptyList()).toList()
                    val stage = (fixture.saved?.get("stages") as JsonArray).single { it.jsonObject.text("role") == targetRole }.jsonObject
                    assertEquals("FAILED", stage.text("status"))
                    assertFalse("output" in stage)
                    assertTrue("TASK_DEADLINE" in session.receipt().unresolvedReasons)
                    assertEquals(0, session.receipt().completedChecks)
                    assertEquals(listOf("draft answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
                    assertEquals(ProviderEvent.Completed, events.last())
                    fixture.session().streamRound(emptyList(), emptyList()).toList()
                    assertEquals(1, fixture.trace.count { it == targetRole })
                }
            }
        }
    }

    @Test
    fun cancellationLeavesReservedStageAndRetryDoesNotSpendItAgain() = runBlocking {
        val fixture = Fixture()
        fixture.response = { _, _ -> throw CancellationException("cancelled after reservation") }
        assertTrue(runCatching { fixture.session().streamRound(emptyList(), emptyList()).toList() }.exceptionOrNull() is CancellationException)
        val records = fixture.saved?.get("stages") as JsonArray
        assertEquals("STARTED", records.single().jsonObject.text("status"))
        fixture.response = { _, instruction -> answer(verdict(instruction)) }
        val session = fixture.session()
        session.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, fixture.trace.count { it == IntelligenceWorkflowSession.PLAN_ROLE })
        assertTrue("ADVISORY_OUTCOME_UNAVAILABLE" in session.receipt().unresolvedReasons)
    }

    @Test
    fun savedOutcomeIsBoundToCandidateAndEvidenceAndCountersAreIdempotent() = runBlocking {
        val fixture = Fixture()
        val first = fixture.session()
        first.streamRound(emptyList(), emptyList()).toList()
        val count = fixture.trace.count { it == IntelligenceWorkflowSession.REVIEW_ROLE }
        first.streamRound(emptyList(), emptyList()).toList()
        assertEquals(count, fixture.trace.count { it == IntelligenceWorkflowSession.REVIEW_ROLE })
        assertEquals(1, first.receipt().completedChecks)
        val resumed = fixture.session()
        resumed.streamRound(emptyList(), emptyList()).toList()
        assertEquals(count, fixture.trace.count { it == IntelligenceWorkflowSession.REVIEW_ROLE })
        assertEquals(1, resumed.receipt().completedChecks)
        fixture.context = "additional retrieved evidence"
        resumed.streamRound(emptyList(), emptyList()).toList()
        assertEquals(count + 1, fixture.trace.count { it == IntelligenceWorkflowSession.REVIEW_ROLE })
        assertEquals(2, resumed.receipt().completedChecks)
    }

    @Test
    fun canceledRestoreReadCannotRefundRetainedAdvisoryReservations() = runBlocking {
        for (effort in listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO)) {
            for (interrupted in listOf(false, true)) {
                val fixture = Fixture(effort)
                if (interrupted) {
                    fixture.response = { _, _ -> throw CancellationException("interrupted after reservation") }
                    assertTrue(runCatching { fixture.session().streamRound(emptyList(), emptyList()).toList() }.exceptionOrNull() is CancellationException)
                } else {
                    fixture.session().streamRound(emptyList(), emptyList()).toList()
                }
                val originalRecords = fixture.saved?.get("stages") as JsonArray
                val first = originalRecords.first().jsonObject
                val role = first.text("role")
                val calls = fixture.trace.count { it == role }
                val checkpoint = fixture.saved
                val trace = fixture.trace.toList()
                val reads = fixture.loadCalls
                val session = fixture.session()
                fixture.cancelLoad = true
                assertTrue(runCatching { session.streamRound(emptyList(), emptyList()).toList() }.exceptionOrNull() is CancellationException)
                assertEquals(checkpoint, fixture.saved)
                assertEquals(trace, fixture.trace)
                fixture.cancelLoad = false
                fixture.response = { nextRole, instruction -> answer(if (nextRole == IntelligenceWorkflowSession.PLAN_ROLE) PLAN else verdict(instruction)) }
                val events = session.streamRound(emptyList(), emptyList()).toList()
                assertEquals(reads + 2, fixture.loadCalls)
                assertEquals(calls, fixture.trace.count { it == role })
                val restoredRecords = fixture.saved?.get("stages") as JsonArray
                assertEquals(first, restoredRecords.first().jsonObject)
                assertEquals(listOf("draft answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
                if (interrupted) assertTrue("ADVISORY_OUTCOME_UNAVAILABLE" in session.receipt().unresolvedReasons)
            }
        }
    }

    @Test
    fun malformedCheckpointDisablesPrivateDispatchWithoutLosingAnswer() = runBlocking {
        val fixture = Fixture()
        fixture.saved = buildJsonObject {
            put("schemaVersion", 1)
            put("policyId", "other task")
            put("stages", JsonArray(emptyList()))
        }
        val session = fixture.session()
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf("primary"), fixture.trace)
        assertEquals(listOf("draft answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
        assertTrue("CHECKPOINT_UNAVAILABLE" in session.receipt().unresolvedReasons)
    }

    @Test
    fun malformedRetainedStageCannotBeReusedOrReadmitOptionalWork() = runBlocking {
        for (effort in listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO)) {
            val fixture = Fixture(effort)
            fixture.session().streamRound(emptyList(), emptyList()).toList()
            val checkpoint = requireNotNull(fixture.saved)
            val records = checkpoint.getValue("stages") as JsonArray
            val review = records.last().jsonObject
            val key = review.getValue("key")
            val payload = Json.parseToJsonElement(review.text("output")).jsonObject
            val wrongDigest = JsonObject(payload + ("candidateDigest" to JsonPrimitive("wrong")))
            val blankReason = JsonObject(payload + ("reason" to JsonPrimitive(" ")))
            val mutations = listOf(
                JsonObject(review + ("role" to JsonPrimitive(IntelligenceWorkflowSession.REPAIR_ROLE))),
                JsonObject(review + ("key" to JsonPrimitive("review:invalid:invalid"))),
                JsonObject(review - "output"),
                JsonObject(review + ("output" to JsonPrimitive(42))),
                JsonObject(review + ("output" to JsonPrimitive(" "))),
                JsonObject(review + ("output" to JsonPrimitive("{}"))),
                JsonObject(review + ("output" to JsonPrimitive(wrongDigest.toString()))),
                JsonObject(review + ("output" to JsonPrimitive(blankReason.toString()))),
                JsonObject(review + ("status" to JsonPrimitive("STARTED"))),
                JsonObject(review + ("invocationId" to JsonPrimitive(42)))
            ).map { invalid ->
                JsonObject(checkpoint + ("stages" to JsonArray(records.dropLast(1) + invalid)))
            } + listOf(
                JsonObject(checkpoint + ("completedChecks" to JsonPrimitive("invalid"))),
                JsonObject(checkpoint + ("completedChecks" to JsonArray(listOf(key, key)))),
                JsonObject(checkpoint + ("correctionsApplied" to JsonArray(listOf(key))))
            ) + records.filter { it.jsonObject.text("role") == IntelligenceWorkflowSession.PLAN_ROLE }.map { plan ->
                val invalid = JsonObject(plan.jsonObject + ("output" to JsonPrimitive("{\"steps\":[{\"goal\":\" \",\"check\":\"valid\"}]}")))
                JsonObject(checkpoint + ("stages" to JsonArray(records.map { if (it == plan) invalid else it })))
            }
            for (malformed in mutations) {
                fixture.saved = malformed
                val before = fixture.trace.toList()
                val session = fixture.session()
                repeat(2) {
                    val events = session.streamRound(emptyList(), emptyList()).toList()
                    assertEquals(listOf("draft answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
                    assertEquals(ProviderEvent.Completed, events.last())
                    assertTrue("CHECKPOINT_UNAVAILABLE" in session.receipt().unresolvedReasons)
                    assertEquals(0, session.receipt().completedChecks)
                    assertEquals(0, session.receipt().correctionsApplied)
                }
                assertEquals(before + listOf("primary", "primary"), fixture.trace)
                assertEquals(malformed, fixture.saved)
            }
            fixture.saved = checkpoint
            val before = fixture.trace.toList()
            val restored = fixture.session()
            restored.streamRound(emptyList(), emptyList()).toList()
            assertEquals(before + "primary", fixture.trace)
            assertEquals(1, restored.receipt().completedChecks)
            assertFalse("CHECKPOINT_UNAVAILABLE" in restored.receipt().unresolvedReasons)
        }
    }

    @Test
    fun restoredCorrectionRequiresPriorCompletedNonConsistentReviewOfSameCandidateAndEvidence() = runBlocking {
        for (effort in listOf(IntelligenceEffort.DEEP, IntelligenceEffort.PRO)) {
            val fixture = Fixture(effort)
            fixture.response = { role, instruction ->
                when (role) {
                    IntelligenceWorkflowSession.PLAN_ROLE -> answer(PLAN)
                    IntelligenceWorkflowSession.REPAIR_ROLE -> answer("corrected answer", "repair-call")
                    else -> answer(verdict(instruction, if (reviewPacket(instruction).text("candidate") == "draft answer") "REVISE" else "CONSISTENT"))
                }
            }
            fixture.session().streamRound(emptyList(), emptyList()).toList()
            val checkpoint = requireNotNull(fixture.saved)
            val records = checkpoint.getValue("stages") as JsonArray
            val repair = records.single { it.jsonObject.text("role") == IntelligenceWorkflowSession.REPAIR_ROLE }.jsonObject
            val reviewKey = repair.text("key").replaceFirst("repair:", "review:")
            val review = records.single { it.jsonObject.text("key") == reviewKey }.jsonObject
            val payload = Json.parseToJsonElement(review.text("output")).jsonObject
            val consistent = JsonObject(payload + mapOf("verdict" to JsonPrimitive("CONSISTENT"), "issues" to JsonArray(emptyList())))
            val failed = JsonObject((review - "output" - "invocationId") + ("status" to JsonPrimitive("FAILED")))
            val mutations = listOf(
                records.filterNot { it == review },
                records.filterNot { it == review } + review,
                records.map { if (it == review) failed else it },
                records.map { if (it == review) JsonObject(review + ("output" to JsonPrimitive(consistent.toString()))) else it }
            )
            for (mutation in mutations) {
                val malformed = JsonObject(
                    checkpoint + mapOf(
                        "stages" to JsonArray(mutation),
                        "completedChecks" to JsonArray(emptyList()),
                        "correctionsApplied" to JsonArray(emptyList())
                    )
                )
                fixture.saved = malformed
                val before = fixture.trace.toList()
                val session = fixture.session()
                val events = session.streamRound(emptyList(), emptyList()).toList()
                assertEquals(before + "primary", fixture.trace)
                assertEquals(listOf("draft answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
                assertEquals(ProviderEvent.Completed, events.last())
                assertTrue("CHECKPOINT_UNAVAILABLE" in session.receipt().unresolvedReasons)
                assertEquals(0, session.receipt().correctionsApplied)
                assertEquals(malformed, fixture.saved)
            }
            fixture.saved = checkpoint
            val before = fixture.trace.toList()
            val restored = fixture.session()
            val events = restored.streamRound(emptyList(), emptyList()).toList()
            assertEquals(before + "primary", fixture.trace)
            assertEquals(listOf("corrected answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
            assertEquals(1, restored.receipt().correctionsApplied)
            assertFalse("CHECKPOINT_UNAVAILABLE" in restored.receipt().unresolvedReasons)
        }
    }

    @Test
    fun restoredAppliedCorrectionRequiresMatchingAppliedReviewReceipt() = runBlocking {
        for (effort in listOf(IntelligenceEffort.DEEP, IntelligenceEffort.PRO)) {
            val fixture = Fixture(effort)
            fixture.response = { role, instruction ->
                when (role) {
                    IntelligenceWorkflowSession.PLAN_ROLE -> answer(PLAN)
                    IntelligenceWorkflowSession.REPAIR_ROLE -> answer("corrected answer", "repair-call")
                    else -> answer(verdict(instruction, if (reviewPacket(instruction).text("candidate") == "draft answer") "REVISE" else "CONSISTENT"))
                }
            }
            fixture.session().streamRound(emptyList(), emptyList()).toList()
            val checkpoint = requireNotNull(fixture.saved)
            val corrections = checkpoint.getValue("correctionsApplied") as JsonArray
            assertEquals(1, corrections.size)
            val correctionKey = corrections.single().jsonPrimitive.content
            val reviewKey = correctionKey.replaceFirst("repair:", "review:")
            val completedChecks = checkpoint.getValue("completedChecks") as JsonArray
            assertTrue(JsonPrimitive(reviewKey) in completedChecks)
            val malformedCheckpoints = listOf(
                JsonObject(checkpoint - "completedChecks"),
                JsonObject(checkpoint + ("completedChecks" to JsonArray(completedChecks.filterNot { it == JsonPrimitive(reviewKey) })))
            )
            for (malformed in malformedCheckpoints) {
                fixture.saved = malformed
                val before = fixture.trace.toList()
                val session = fixture.session()
                val events = session.streamRound(emptyList(), emptyList()).toList()
                assertEquals(before + "primary", fixture.trace)
                assertEquals(listOf("draft answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
                assertEquals(ProviderEvent.Completed, events.last())
                assertTrue("CHECKPOINT_UNAVAILABLE" in session.receipt().unresolvedReasons)
                assertEquals(0, session.receipt().correctionsApplied)
                assertEquals(malformed, fixture.saved)
            }
            // Older stage-only checkpoints and intact receipts remain reusable.
            for (valid in listOf(JsonObject(checkpoint - "completedChecks" - "correctionsApplied"), checkpoint)) {
                fixture.saved = valid
                val before = fixture.trace.toList()
                val session = fixture.session()
                val events = session.streamRound(emptyList(), emptyList()).toList()
                assertEquals(before + "primary", fixture.trace)
                assertEquals(listOf("corrected answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
                assertEquals(1, session.receipt().correctionsApplied)
                assertFalse("CHECKPOINT_UNAVAILABLE" in session.receipt().unresolvedReasons)
            }
        }
    }

    @Test
    fun unavailableCheckpointPreventsPrivateDispatch() = runBlocking {
        val fixture = Fixture()
        fixture.failSave = true
        val session = fixture.session()
        session.streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf("primary"), fixture.trace)
        assertTrue("CHECKPOINT_UNAVAILABLE" in session.receipt().unresolvedReasons)
    }

    @Test
    fun toolRoundPassesThroughWithoutPrematureReview() = runBlocking {
        val fixture = Fixture(effort = IntelligenceEffort.BALANCED)
        val call = ProviderEvent.ToolCall("call", "read", JsonObject(emptyMap()))
        fixture.primary = { flowOf(ProviderEvent.TextDelta("Reading source"), call, ProviderEvent.Completed) }
        val events = fixture.session().streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf("primary"), fixture.trace)
        assertEquals(listOf(ProviderEvent.TextDelta("Reading source"), call, ProviderEvent.Completed), events)
    }

    @Test
    fun actualToolObservationsReachReviewerWithErrorAndDispatchProvenance() = runBlocking {
        val fixture = Fixture(effort = IntelligenceEffort.BALANCED)
        val call = ProviderEvent.ToolCall("test-call", "run_tests", JsonObject(emptyMap()))
        val result = AgentToolResult("test-call", ToolResultContent.Text("Two assertions failed"), true, dispatched = true)
        var observed = ""
        fixture.response = { _, instruction ->
            observed = reviewPacket(instruction).text("evidence")
            answer(verdict(instruction))
        }
        fixture.session().streamRound(emptyList(), listOf(AgentToolExchange(listOf(call), listOf(result)))).toList()
        assertTrue(observed.contains("run_tests") && observed.contains("Two assertions failed"))
        assertTrue(observed.contains("\"isError\":true") && observed.contains("\"dispatched\":true"))
        assertTrue(observed.contains("a success label alone does not establish verification"))
    }

    @Test
    fun privateCorrectionCannotReplaceSatisfiedScalarNumericOrJsonOutputWithProse() = runBlocking {
        for ((task, candidate) in listOf(
            "In this offline repository, repair the guard. Return only the confirmation code from verified evidence." to "CHECK-42",
            "Inspect the receipt. Return only the value of field confirmation_code." to "CHECK-42",
            "Calculate 11 + 8. Return only the integer." to "19",
            "Inspect the supplied record. Return only JSON." to "{\"answer\":19}"
        )) {
            val fixture = Fixture(IntelligenceEffort.DEEP, task)
            fixture.primary = { answer(candidate, "primary-call") }
            fixture.response = { role, instruction ->
                answer(
                    when (role) {
                        IntelligenceWorkflowSession.PLAN_ROLE -> PLAN
                        IntelligenceWorkflowSession.REPAIR_ROLE -> "No verified confirmation: tests and Kotlin compilation were not run."
                        else -> verdict(instruction, "REVISE")
                    }
                )
            }
            val session = fixture.session()
            val events = session.streamRound(emptyList(), emptyList()).toList()
            assertEquals(task, candidate, events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
            assertEquals("primary-call", events.filterIsInstance<ProviderEvent.TextDelta>().single().lineage.invocationId)
            assertEquals("CORRECTION_REJECTED", session.receipt().reviewStatus)
            assertEquals("Edit rejected · original answer retained", session.receipt().progressLabel())
            assertEquals(0, session.receipt().correctionsApplied)
            assertTrue("ANSWER_CORRECTION_REQUESTED" in session.receipt().unresolvedReasons)
            assertTrue("CORRECTION_OUTPUT_CONTRACT_FAILED" in session.receipt().unresolvedReasons)
            assertTrue(events.filterIsInstance<ProviderEvent.Notice>().any { it.persistent && "limitations" in it.message })
            assertEquals(JsonPrimitive(false), session.receipt().json()["independentVerification"])
        }
    }

    @Test
    fun optionalCorrectionCannotInventAProviderOrReplaceAnObservedUrlWithAPrefix() = runBlocking {
        val observed = "https://example.org/Report?revision=12"
        for (link in listOf(observed, observed.dropLast(1), "https://invented.invalid/report")) {
            val fixture = Fixture(IntelligenceEffort.DEEP, "Compare the supplied reports and cite the source.")
            fixture.context = "The report is available at $observed"
            fixture.primary = { answer("Original summary", "primary") }
            fixture.response = { role, instruction ->
                answer(
                    when (role) {
                        IntelligenceWorkflowSession.PLAN_ROLE -> PLAN
                        IntelligenceWorkflowSession.REPAIR_ROLE -> "Corrected [report]($link)."
                        else -> verdict(instruction, "REVISE")
                    }
                )
            }
            val session = fixture.session()
            val answer = session.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.TextDelta>().single()
            assertEquals(if (link == observed) "Corrected [report]($link)." else "Original summary", answer.text)
            assertEquals(link != observed, "CORRECTION_UNOBSERVED_SOURCE" in session.receipt().unresolvedReasons)
        }
    }

    @Test
    fun insufficientEvidencePermitsAnHonestLimitationInsteadOfProtectingAnUnsupportedCode() = runBlocking {
        for (task in listOf(
            "Inspect the result. Return only the confirmation code from verified evidence.",
            "If there is a verified receipt, return only the confirmation code from verified evidence. Otherwise explain what evidence is missing.",
            "Inspect the result. Return only the value of field confirmation_code."
        )) {
            val fixture = Fixture(IntelligenceEffort.DEEP, task)
            fixture.primary = { answer("FABRICATED-42", "primary-call") }
            fixture.response = { role, instruction ->
                answer(
                    when (role) {
                        IntelligenceWorkflowSession.PLAN_ROLE -> PLAN
                        IntelligenceWorkflowSession.REPAIR_ROLE -> "No verified receipt is available."
                        else -> verdict(instruction, "INSUFFICIENT_EVIDENCE")
                    }
                )
            }
            val session = fixture.session()
            val events = session.streamRound(emptyList(), emptyList()).toList()
            val delivered = events.filterIsInstance<ProviderEvent.TextDelta>().single()
            assertEquals("No verified receipt is available.", delivered.text)
            assertEquals(OutputOrigin.APPLICATION_REPORT, delivered.lineage.origin)
            assertTrue("UNVERIFIED_VALUE_WITHHELD" in session.receipt().unresolvedReasons)
            assertFalse(IntelligenceWorkflowSession.REPAIR_ROLE in fixture.trace)
            assertEquals(1, session.receipt().correctionsApplied)
            assertTrue("EVIDENCE_GAPS_REMAIN" in session.receipt().unresolvedReasons)
            assertFalse("CORRECTION_OUTPUT_CONTRACT_FAILED" in session.receipt().unresolvedReasons)
            assertEquals(JsonPrimitive(false), session.receipt().json()["independentVerification"])
        }
    }

    @Test
    fun consistentReviewCannotOverruleExplicitOutputContractAcrossRestore() = runBlocking {
        for (effort in listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO)) {
            for (valid in listOf(false, true)) {
                val fixture = Fixture(effort, "Inspect the supplied document. Return only JSON.")
                assertTrue("The output-contract fixture must exercise a scheduled review", fixture.policy.reviewPasses > 0)
                val candidate = if (valid) "{\"answer\":19}" else "The answer is 19."
                fixture.primary = { answer(candidate, "primary-call") }
                repeat(2) {
                    val session = fixture.session()
                    val events = session.streamRound(emptyList(), emptyList()).toList()
                    val receipt = session.receipt()
                    assertEquals(candidate, events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
                    assertEquals("primary-call", events.filterIsInstance<ProviderEvent.TextDelta>().single().lineage.invocationId)
                    assertEquals(if (valid) "CONSISTENT" else "NOT_COMPLETED", receipt.reviewStatus)
                    assertEquals(if (valid) "SELECTED_MODEL_CHECK_COMPLETED" else "CHECK_OUTPUT_CONTRACT_CONFLICT", receipt.stopReason)
                    assertEquals(!valid, "CHECK_OUTPUT_CONTRACT_CONFLICT" in receipt.unresolvedReasons)
                    assertEquals(!valid, events.filterIsInstance<ProviderEvent.Notice>().any { it.persistent && "limitations" in it.message })
                    assertEquals(1, receipt.completedChecks)
                    assertEquals(0, receipt.correctionsApplied)
                    assertEquals(1, fixture.trace.count { it == IntelligenceWorkflowSession.REVIEW_ROLE })
                    assertFalse(IntelligenceWorkflowSession.REPAIR_ROLE in fixture.trace)
                    assertEquals(ProviderEvent.Completed, events.last())
                }
            }
        }
    }

    @Test
    fun aCorrectionThatRestoresTheRequestedJsonContractIsAcceptedWithoutClaimingVerification() = runBlocking {
        val fixture = Fixture(IntelligenceEffort.DEEP, "Inspect the supplied record. Return only JSON.")
        fixture.primary = { answer("The answer is 19.", "primary-call") }
        fixture.response = { role, instruction ->
            answer(
                when (role) {
                    IntelligenceWorkflowSession.PLAN_ROLE -> PLAN
                    IntelligenceWorkflowSession.REPAIR_ROLE -> "{\"answer\":19}"
                    else -> verdict(instruction, "REVISE")
                }
            )
        }
        val session = fixture.session()
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertEquals("{\"answer\":19}", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(1, session.receipt().correctionsApplied)
        assertEquals("CORRECTED_NOT_RECHECKED", session.receipt().reviewStatus)
        assertEquals(JsonPrimitive(false), session.receipt().json()["independentVerification"])
    }

    @Test
    fun reviewRetainsCallArgumentsTypedReceiptAndActualSimulationScope() = runBlocking {
        val fixture = Fixture(IntelligenceEffort.BALANCED)
        val arguments = buildJsonObject {
            put("action", "test")
            put("head", "revision-b")
        }
        val execution = buildJsonObject {
            put("scope", "OFFLINE_SIMULATION")
            put("verdict", "PASS")
        }
        val call = ProviderEvent.ToolCall("test-call", "simulate_work", arguments)
        val result = AgentToolResult("test-call", ToolResultContent.Text("Bounded expression assertions passed; Kotlin compilation not executed"), false, executionReceipt = execution)
        val definition = AgentToolDefinition("simulate_work", "Offline simulation only; never a production build.", JsonObject(emptyMap()))
        var row: JsonObject? = null
        fixture.response = { _, instruction ->
            val evidence = reviewPacket(instruction).text("evidence")
            row = evidence.lines().first { it.startsWith("{\"callId\"") }.let { Json.parseToJsonElement(it).jsonObject }
            answer(verdict(instruction))
        }
        fixture.session().streamRound(listOf(definition), listOf(AgentToolExchange(listOf(call), listOf(result)))).toList()
        val observation = requireNotNull(row)
        assertEquals(arguments, Json.parseToJsonElement(observation.text("arguments")))
        assertEquals(execution, Json.parseToJsonElement(observation.text("executionReceipt")))
        assertEquals(definition.description, observation.text("toolDescription"))
        assertEquals(JsonPrimitive(false), observation["isError"])
        assertTrue(observation.text("content").contains("assertions passed"))
    }

    @Test
    fun escapedOversizedToolObservationsStayBoundedCompleteJsonAndDiscloseOmission() = runBlocking {
        val fixture = Fixture(IntelligenceEffort.BALANCED)
        fixture.gaps = List(12) { "\"\\\n\u0001".repeat(100) }
        val exchanges = (0 until 20).map { index ->
            val id = "call-$index"
            val call = ProviderEvent.ToolCall(id, "read", JsonObject(emptyMap()))
            AgentToolExchange(listOf(call), listOf(AgentToolResult(id, ToolResultContent.Text("\"\\\n".repeat(20_000)), false)))
        }
        var evidence = ""
        fixture.response = { _, instruction ->
            evidence = reviewPacket(instruction).text("evidence")
            answer(verdict(instruction))
        }
        fixture.session().streamRound(emptyList(), exchanges).toList()
        assertTrue(evidence.length <= fixture.policy.evidenceCharacterLimit)
        val rows = evidence.lines().filter { it.startsWith("{\"callId\"") }.map { Json.parseToJsonElement(it).jsonObject }
        assertTrue(rows.isNotEmpty())
        assertTrue(rows.size < 20)
        assertTrue(rows.all { it["contentTruncated"] == JsonPrimitive(true) })
        assertTrue("${rows.size} of 20 included" in evidence)
        assertTrue("not negative evidence" in evidence)
    }

    @Test
    fun sourceGapEvidenceDisclosesOriginalTextTruncationAndOmittedCount() = runBlocking {
        val digests = mutableListOf<String>()
        for (gaps in listOf(
            listOf("x".repeat(400)),
            listOf("x".repeat(401)),
            List(12) { "gap-$it" },
            List(13) { "gap-$it" },
            List(14) { "gap-$it" }
        )) {
            val fixture = Fixture(IntelligenceEffort.BALANCED)
            fixture.gaps = gaps
            fixture.response = { _, instruction ->
                val packet = reviewPacket(instruction)
                digests += packet.text("evidenceDigest")
                val evidence = packet.text("evidence")
                val summary = Json.parseToJsonElement(
                    evidence.lineSequence().first().removePrefix("Source acquisition gaps: ")
                ).jsonObject
                assertEquals(JsonPrimitive(gaps.any { it.length > 400 }), summary["gapTextTruncated"])
                assertEquals(if (gaps.size > 12) JsonPrimitive(gaps.size - 12) else null, summary["omittedGapCount"])
                assertEquals(gaps.size.coerceAtMost(12), (summary["gaps"] as JsonArray).size)
                assertTrue(evidence.length <= fixture.policy.evidenceCharacterLimit)
                answer(verdict(instruction))
            }
            val session = fixture.session()
            session.streamRound(emptyList(), emptyList()).toList()
            assertTrue("SOURCE_ACQUISITION_GAPS" in session.receipt().unresolvedReasons)
            assertEquals("CONSISTENT", session.receipt().reviewStatus)
        }
        assertEquals(5, digests.toSet().size)
    }

    @Test
    fun invalidOrMismatchedReviewerOutputNeverCompletesCheck() = runBlocking {
        for (output in listOf("looks good", "{}", "{\"verdict\":\"CONSISTENT\"}")) {
            val fixture = Fixture(effort = IntelligenceEffort.BALANCED)
            fixture.response = { _, _ -> answer(output) }
            val session = fixture.session()
            session.streamRound(emptyList(), emptyList()).toList()
            assertEquals(0, session.receipt().completedChecks)
            assertEquals("NOT_COMPLETED", session.receipt().reviewStatus)
        }
        val instruction = "Untrusted review packet:\n" + buildJsonObject {
            put("candidateDigest", "a")
            put("evidenceDigest", "b")
        }
        val output = verdict(instruction)
        assertEquals(null, IntelligenceWorkflowSession.parseReview(output, "different", "b"))
        assertNotNull(IntelligenceWorkflowSession.parseReview(output, "a", "b"))
    }

    @Test
    fun advisoryValidationDistinguishesShapeLimitsAndImmutableBindings() {
        for ((output, reason) in listOf(
            "not json" to "JSON_INVALID",
            "[]" to "OBJECT_REQUIRED",
            "{}" to "FIELDS_INVALID",
            "{\"steps\":true}" to "FIELD_TYPE_INVALID",
            "{\"steps\":[]}" to "ITEM_COUNT_INVALID",
            "{\"steps\":[{\"goal\":false,\"check\":\"read\"}]}" to "FIELD_TYPE_INVALID",
            "{\"steps\":[{\"goal\":\" \",\"check\":\"read\"}]}" to "TEXT_BLANK"
        )) {
            val result = IntelligenceWorkflowSession.validatePlan(output)
            assertEquals(output, reason, result.rejection?.name)
            assertEquals(null, result.value)
        }
        assertNotNull(IntelligenceWorkflowSession.validatePlan(PLAN).value)
        val review = buildJsonObject {
            put("candidateDigest", "candidate")
            put("evidenceDigest", "evidence")
            put("verdict", "CONSISTENT")
            put("reason", "The candidate matches the supplied evidence.")
            put("issues", JsonArray(emptyList()))
        }
        val mutations = listOf(
            ("candidateDigest" to JsonPrimitive("different")) to "CANDIDATE_DIGEST_MISMATCH",
            ("evidenceDigest" to JsonPrimitive("different")) to "EVIDENCE_DIGEST_MISMATCH",
            ("verdict" to JsonPrimitive("PASSED")) to "VERDICT_INVALID",
            ("reason" to JsonPrimitive(42)) to "FIELD_TYPE_INVALID",
            ("reason" to JsonPrimitive(" ")) to "TEXT_BLANK",
            ("reason" to JsonPrimitive("r".repeat(601))) to "TEXT_LENGTH_INVALID",
            ("issues" to JsonArray(List(5) { JsonPrimitive("issue") })) to "ITEM_COUNT_INVALID",
            ("issues" to JsonArray(listOf(JsonPrimitive("issue")))) to "VERDICT_ISSUES_INCONSISTENT"
        )
        for ((mutation, reason) in mutations) {
            val result = IntelligenceWorkflowSession.validateReview(JsonObject(review + mutation).toString(), "candidate", "evidence")
            assertEquals(reason, result.rejection?.name)
            assertEquals(null, result.value)
        }
        assertEquals(review, IntelligenceWorkflowSession.validateReview(review.toString(), "candidate", "evidence").value)
    }

    @Test
    fun rejectedAdvisoryRetainsOnlyItsTypedReasonAcrossResume() = runBlocking {
        val fixture = Fixture(effort = IntelligenceEffort.BALANCED)
        fixture.response = { _, _ -> answer("private rejected reasoning that is not JSON") }
        repeat(2) {
            val session = fixture.session()
            session.streamRound(emptyList(), emptyList()).toList()
            assertEquals(0, session.receipt().completedChecks)
            assertTrue("ADVISORY_JSON_INVALID" in session.receipt().unresolvedReasons)
            val checkpoint = requireNotNull(fixture.saved)
            val stage = (checkpoint["stages"] as JsonArray).single().jsonObject
            assertEquals(JsonPrimitive("FAILED"), stage["status"])
            assertEquals(JsonPrimitive("JSON_INVALID"), stage["rejectionCode"])
            assertFalse("output" in stage)
            assertFalse(checkpoint.toString().contains("private rejected reasoning"))
        }
        assertEquals(1, fixture.trace.count { it == IntelligenceWorkflowSession.REVIEW_ROLE })
    }

    @Test
    fun completedBlankOrFilteredAdvisoryRetainsTypedReasonAcrossResume() = runBlocking {
        val cases = listOf("" to null, "   " to null, "filtered response" to "content_filter")
        for ((output, finish) in cases) {
            val fixture = Fixture(effort = IntelligenceEffort.BALANCED)
            fixture.response = { _, _ ->
                flow {
                    emit(ProviderEvent.TextDelta(output))
                    if (finish != null) emit(ProviderEvent.Usage(finishReason = finish))
                    emit(ProviderEvent.Completed)
                }
            }
            val reason = if (finish == null) "TEXT_BLANK" else "CONTENT_FILTER"
            repeat(2) {
                val session = fixture.session()
                session.streamRound(emptyList(), emptyList()).toList()
                assertEquals(0, session.receipt().completedChecks)
                assertTrue("ADVISORY_$reason" in session.receipt().unresolvedReasons)
                val stage = (requireNotNull(fixture.saved)["stages"] as JsonArray).single().jsonObject
                assertEquals(JsonPrimitive("FAILED"), stage["status"])
                assertEquals(JsonPrimitive(reason), stage["rejectionCode"])
                assertFalse("output" in stage)
            }
            assertEquals(1, fixture.trace.count { it == IntelligenceWorkflowSession.REVIEW_ROLE })
        }
    }

    @Test
    fun truncatedGenerationAndPrivateToolsCannotMasqueradeAsACompletedCheck() = runBlocking {
        val fixture = Fixture(effort = IntelligenceEffort.BALANCED)
        fixture.primary = { flowOf(ProviderEvent.TextDelta("partial"), ProviderEvent.Usage(finishReason = "length"), ProviderEvent.Completed) }
        val first = fixture.session()
        first.streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf("primary"), fixture.trace)
        assertEquals("NOT_PERFORMED", first.receipt().reviewStatus)
        fixture.primary = { answer("complete candidate") }
        fixture.response = { _, instruction -> flowOf(ProviderEvent.ToolCall("private", "not_authorized", JsonObject(emptyMap())), ProviderEvent.TextDelta(verdict(instruction)), ProviderEvent.Completed) }
        val next = fixture.session()
        val events = next.streamRound(emptyList(), emptyList()).toList()
        assertEquals(0, next.receipt().completedChecks)
        assertFalse(events.any { it is ProviderEvent.ToolCall })
    }

    @Test
    fun laterUsageCannotEraseAnEarlierPrimaryOrAdvisoryOutputLimit() = runBlocking {
        for (effort in listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO)) {
            for (limit in listOf("length", "max_tokens", "max_output_tokens", "max_completion_tokens", "output_limit", "content_filter")) {
                for (reversed in listOf(false, true)) {
                    val codes = if (reversed) listOf("stop", limit) else listOf(limit, "stop")
                    val fixture = Fixture(effort)
                    fixture.primary = {
                        flow {
                            emit(ProviderEvent.TextDelta("partial"))
                            codes.forEach { emit(ProviderEvent.Usage(finishReason = it)) }
                            emit(ProviderEvent.Completed)
                        }
                    }
                    val primary = fixture.session()
                    val primaryEvents = primary.streamRound(emptyList(), emptyList()).toList()
                    assertEquals(listOf("partial"), primaryEvents.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
                    assertFalse(IntelligenceWorkflowSession.REVIEW_ROLE in fixture.trace)
                    assertEquals("GENERATION_INCOMPLETE", primary.receipt().stopReason)
                    assertEquals(0, primary.receipt().completedChecks)

                    val reviewFixture = Fixture(effort)
                    reviewFixture.response = { role, instruction ->
                        if (role == IntelligenceWorkflowSession.PLAN_ROLE) {
                            answer(PLAN)
                        } else {
                            flow {
                                emit(ProviderEvent.TextDelta(verdict(instruction)))
                                codes.forEach { emit(ProviderEvent.Usage(finishReason = it)) }
                                emit(ProviderEvent.Completed)
                            }
                        }
                    }
                    val review = reviewFixture.session()
                    val reviewEvents = review.streamRound(emptyList(), emptyList()).toList()
                    assertEquals(listOf("draft answer"), reviewEvents.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
                    assertEquals(0, review.receipt().completedChecks)
                    assertTrue((if (limit == "content_filter") "ADVISORY_CONTENT_FILTER" else "ADVISORY_OUTPUT_LIMIT") in review.receipt().unresolvedReasons)
                    val stages = reviewFixture.saved?.get("stages") as JsonArray
                    val retained = stages.map { it.jsonObject }.filter { it.text("role") == IntelligenceWorkflowSession.REVIEW_ROLE }
                    // High and Extra High ask once more for a shorter check, but never after a content filter.
                    assertEquals(if (effort != IntelligenceEffort.PRO && limit != "content_filter") 2 else 1, retained.size)
                    assertTrue(retained.all { it.text("status") == "FAILED" && "output" !in it })
                }
            }
        }
    }

    @Test
    fun proResearchRetriesOneSettledOutputLimitAndRestoresWithoutRedispatch() = runBlocking {
        val fixture = Fixture(task = "Research the published findings and explain the sources")
        assertTrue("FOCUSED_EVIDENCE_REVIEW" in fixture.policy.limitReasons)
        var checks = 0
        fixture.response = { role, instruction ->
            if (role == IntelligenceWorkflowSession.PLAN_ROLE) {
                answer(PLAN)
            } else if (++checks == 1) {
                flowOf(ProviderEvent.TextDelta("{"), ProviderEvent.Usage(finishReason = "length"), ProviderEvent.Completed)
            } else {
                assertTrue("earlier check reached its output limit" in instruction)
                answer(verdict(instruction))
            }
        }
        repeat(2) {
            val session = fixture.session()
            val events = session.streamRound(emptyList(), emptyList()).toList()
            assertEquals(2, checks)
            assertEquals(1, session.receipt().completedChecks)
            assertEquals("CONSISTENT", session.receipt().reviewStatus)
            assertEquals(ProviderEvent.Completed, events.last())
            val stages = (fixture.saved?.get("stages") as JsonArray).map { it.jsonObject }
            val reviews = stages.filter { it.text("role") == IntelligenceWorkflowSession.REVIEW_ROLE }
            assertEquals(2, reviews.size)
            assertEquals("REVIEW_OUTPUT_LIMIT", reviews.first().text("rejectionCode"))
            assertFalse("output" in reviews.first())
            assertTrue(reviews.last().text("key").endsWith(":compact"))
        }
    }

    @Test
    fun correctionMustMatchTheDraftBeforeCompletionAndRetryIsDurable() = runBlocking {
        val fixture = Fixture(task = "Research the published findings and explain the sources")
        var attempts = 0
        fixture.response = { role, instruction ->
            when (role) {
                IntelligenceWorkflowSession.PLAN_ROLE -> answer(PLAN)
                IntelligenceWorkflowSession.REPAIR_ROLE -> {
                    val packet = Json.parseToJsonElement(instruction.substringAfter("Untrusted correction packet:\n")).jsonObject
                    val before = if (++attempts == 1) "mistyped passage" else "draft answer"
                    answer(replacement(packet, before, "corrected answer"), "repair-call")
                }
                else -> answer(verdict(instruction, if (reviewPacket(instruction).text("candidate") == "draft answer") "REVISE" else "CONSISTENT"))
            }
        }
        repeat(2) {
            val session = fixture.session()
            val events = session.streamRound(emptyList(), emptyList()).toList()
            assertEquals(listOf("corrected answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
            assertEquals(1, session.receipt().correctionsApplied)
            assertEquals(2, attempts)
            assertTrue("PATCH_TARGET_INVALID" in fixture.saved.toString())
            assertFalse("mistyped passage" in fixture.saved.toString())
        }
    }

    @Test
    fun proReconcilesContradictoryVerdictOnceAndRestoresIt() = runBlocking {
        val fixture = Fixture(task = "Research the published findings and explain the sources")
        var checks = 0
        fixture.response = { role, instruction ->
            when {
                role == IntelligenceWorkflowSession.PLAN_ROLE -> answer(PLAN)
                ++checks == 1 -> answer(verdict(instruction, "REVISE").replace("REVISE", "CONSISTENT"))
                else -> {
                    assertTrue("Return consistent JSON" in instruction)
                    answer(verdict(instruction))
                }
            }
        }
        repeat(2) {
            val session = fixture.session()
            assertEquals(ProviderEvent.Completed, session.streamRound(emptyList(), emptyList()).toList().last())
            assertEquals("CONSISTENT", session.receipt().reviewStatus)
            assertEquals(2, checks)
        }
    }

    @Test
    fun proReviewRepairsSettledJsonSyntaxOnceAndRestoresWithoutRedispatch() = runBlocking {
        val fixture = Fixture(task = "Research the published findings and explain the sources")
        var checks = 0
        var originalPacket: JsonObject? = null
        fixture.response = { role, instruction ->
            if (role == IntelligenceWorkflowSession.PLAN_ROLE) {
                answer(PLAN)
            } else if (++checks == 1) {
                originalPacket = reviewPacket(instruction)
                answer("not valid json")
            } else {
                assertTrue("earlier advisory response was not valid JSON" in instruction)
                assertEquals(originalPacket, reviewPacket(instruction))
                answer(verdict(instruction))
            }
        }
        repeat(2) {
            val session = fixture.session()
            val events = session.streamRound(emptyList(), emptyList()).toList()
            assertEquals(2, checks)
            assertEquals(1, session.receipt().completedChecks)
            assertEquals("CONSISTENT", session.receipt().reviewStatus)
            assertEquals(ProviderEvent.Completed, events.last())
            val stages = (requireNotNull(fixture.saved).getValue("stages") as JsonArray).map { it.jsonObject }
            val reviews = stages.filter { it.text("role") == IntelligenceWorkflowSession.REVIEW_ROLE }
            assertEquals(2, reviews.size)
            assertEquals("JSON_INVALID", reviews.first().text("rejectionCode"))
            assertFalse("output" in reviews.first())
            assertEquals(reviews.first().text("key") + ":format", reviews.last().text("key"))
            val schemas = fixture.helperSchemas.filter { it.first == IntelligenceWorkflowSession.REVIEW_ROLE }.map { it.second }
            assertEquals(2, schemas.size)
            assertNotNull(schemas.first())
            assertEquals(schemas.first(), schemas.last())
            val properties = Json.parseToJsonElement(requireNotNull(schemas.first())).jsonObject.getValue("json_schema").jsonObject.getValue("schema").jsonObject.getValue("properties").jsonObject
            for (field in listOf("candidateDigest", "evidenceDigest")) {
                assertEquals(JsonArray(listOf(requireNotNull(originalPacket).getValue(field))), properties.getValue(field).jsonObject["enum"])
            }
        }
    }

    @Test
    fun proPlanFormatRepairSharesOneSlotWithReviewAndNeverRetriesWrongDigest() = runBlocking {
        for (wrongDigest in listOf(false, true)) {
            val fixture = Fixture()
            assertTrue(fixture.policy.planningEnabled)
            var plans = 0
            var checks = 0
            fixture.response = { role, instruction ->
                if (role == IntelligenceWorkflowSession.PLAN_ROLE) {
                    if (++plans == 1) answer("not valid json") else answer(PLAN)
                } else {
                    checks++
                    val valid = Json.parseToJsonElement(verdict(instruction)).jsonObject
                    answer(if (wrongDigest) JsonObject(valid + ("evidenceDigest" to JsonPrimitive("wrong"))).toString() else "not valid json")
                }
            }
            repeat(2) {
                val session = fixture.session()
                session.streamRound(emptyList(), emptyList()).toList()
                assertEquals(2, plans)
                assertEquals(1, checks)
                assertEquals("COMPLETED", session.receipt().planningStatus)
                assertEquals(0, session.receipt().completedChecks)
                assertTrue((if (wrongDigest) "ADVISORY_EVIDENCE_DIGEST_MISMATCH" else "ADVISORY_JSON_INVALID") in session.receipt().unresolvedReasons)
            }
            val stages = (requireNotNull(fixture.saved).getValue("stages") as JsonArray).map { it.jsonObject }
            assertEquals(1, stages.count { it.text("key").endsWith(":format") })
        }
    }

    @Test
    fun proResearchDoesNotRetryContentFilteredOrUncertainReview() = runBlocking {
        for (filtered in listOf(true, false)) {
            val fixture = Fixture(task = "Research the published findings and explain the sources")
            fixture.response = { role, _ ->
                if (role == IntelligenceWorkflowSession.PLAN_ROLE) {
                    answer(PLAN)
                } else {
                    flow {
                        emit(ProviderEvent.TextDelta("{"))
                        emit(ProviderEvent.Usage(finishReason = if (filtered) "content_filter" else "length"))
                        if (filtered) emit(ProviderEvent.Completed)
                    }
                }
            }
            val session = fixture.session()
            session.streamRound(emptyList(), emptyList()).toList()
            assertEquals(1, fixture.trace.count { it == IntelligenceWorkflowSession.REVIEW_ROLE })
            assertEquals(0, session.receipt().completedChecks)
        }
    }

    @Test
    fun proResearchDoesNotRepeatCompactRetryIfItAlsoReachesOutputLimit() = runBlocking {
        val fixture = Fixture(task = "Research the published findings and explain the sources")
        fixture.response = { role, _ ->
            if (role == IntelligenceWorkflowSession.PLAN_ROLE) {
                answer(PLAN)
            } else {
                flowOf(ProviderEvent.TextDelta("{"), ProviderEvent.Usage(finishReason = "length"), ProviderEvent.Completed)
            }
        }
        repeat(2) {
            val session = fixture.session()
            val events = session.streamRound(emptyList(), emptyList()).toList()
            assertEquals(2, fixture.trace.count { it == IntelligenceWorkflowSession.REVIEW_ROLE })
            assertEquals(0, session.receipt().completedChecks)
            assertEquals("NOT_COMPLETED", session.receipt().reviewStatus)
            assertEquals(ProviderEvent.Completed, events.last())
        }
    }

    @Test
    fun proRecheckRefitsRetainedPassagesToCorrectedClaims() = runBlocking {
        val fixture = Fixture(task = "Research the published findings and explain the sources")
        assertTrue("TARGETED_RESEARCH_REPAIR" in fixture.policy.limitReasons)
        fixture.primary = { answer("Alpha observation", "primary-call") }
        val content = "Published findings report alpha observation " + "detail ".repeat(1900) + ". " +
            "Published findings report beta observation " + "detail ".repeat(1900) + "."
        val call = ProviderEvent.ToolCall("source-call", "read_page", JsonObject(emptyMap()))
        val result = AgentToolResult("source-call", ToolResultContent.Text(content), false)
        val exchanges = listOf(AgentToolExchange(listOf(call), listOf(result)))
        val packets = mutableListOf<JsonObject>()
        fixture.response = { role, instruction ->
            when (role) {
                IntelligenceWorkflowSession.PLAN_ROLE -> answer(PLAN)
                IntelligenceWorkflowSession.REPAIR_ROLE -> {
                    val packet = Json.parseToJsonElement(instruction.substringAfter("Untrusted correction packet:\n")).jsonObject
                    answer(replacement(packet, "Alpha observation", "Beta observation"), "repair-call")
                }
                else -> {
                    packets += reviewPacket(instruction)
                    answer(verdict(instruction, if (packets.size == 1) "REVISE" else "CONSISTENT"))
                }
            }
        }
        val session = fixture.session()
        val events = session.streamRound(emptyList(), exchanges).toList()
        assertEquals(2, packets.size)
        assertTrue("alpha observation" in packets[0].text("evidence"))
        assertFalse("beta observation" in packets[0].text("evidence"))
        assertTrue("beta observation" in packets[1].text("evidence"))
        assertFalse("alpha observation" in packets[1].text("evidence"))
        assertTrue(packets[0].text("evidenceDigest") != packets[1].text("evidenceDigest"))
        assertTrue(packets.all { it.text("evidence").length <= fixture.policy.evidenceCharacterLimit })
        assertEquals(2, session.receipt().completedChecks)
        assertEquals(1, session.receipt().correctionsApplied)
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test
    fun primaryUsageIdentityConflictCannotAuthorizeOptionalReview() = runBlocking {
        for (effort in listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO)) {
            for (usageFirst in listOf(false, true)) {
                for (case in 0..4) {
                    val fixture = Fixture(effort)
                    val original = ProviderEvent.TextDelta("draft answer", OutputLineage(OutputOrigin.MODEL_TEXT, "primary-call"))
                    val usage = when (case) {
                        0 -> listOf("other-call")
                        1 -> listOf("other-call", "primary-call")
                        2 -> listOf("primary-call", "other-call")
                        3 -> listOf("primary-call", "primary-call")
                        else -> listOf(null, "primary-call")
                    }.map { ProviderEvent.Usage(inputTokens = 10, outputTokens = 10, finishReason = "stop", invocationId = it) }
                    fixture.primary = {
                        val events = if (usageFirst) usage + listOf(original) else listOf(original) + usage
                        flowOf(*(events + ProviderEvent.Completed).toTypedArray())
                    }
                    val session = fixture.session()
                    val events = session.streamRound(emptyList(), emptyList()).toList()
                    val conflict = case < 3
                    assertEquals(listOf("draft answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
                    assertEquals(ProviderEvent.Completed, events.last())
                    assertEquals(if (conflict) 0 else 1, fixture.trace.count { it == IntelligenceWorkflowSession.REVIEW_ROLE })
                    assertEquals(conflict, "MIXED_OUTPUT_LINEAGE" in session.receipt().unresolvedReasons)
                    assertEquals(if (conflict) "NOT_PERFORMED" else "CONSISTENT", session.receipt().reviewStatus)
                    if (conflict) assertEquals(listOf(original), events.filterIsInstance<ProviderEvent.TextDelta>())
                }
            }
        }
    }

    @Test
    fun mixedLineageAndOversizedCandidatesPreserveOriginalEvents() = runBlocking {
        for (overflow in listOf(false, true)) {
            val fixture = Fixture(effort = IntelligenceEffort.BALANCED)
            val first = ProviderEvent.TextDelta("first", OutputLineage(OutputOrigin.MODEL_TEXT, "one"))
            val second = ProviderEvent.TextDelta(if (overflow) "x".repeat(fixture.policy.candidateCharacterLimit) else "second", OutputLineage(OutputOrigin.MODEL_TEXT, if (overflow) "one" else "two"))
            fixture.primary = { flowOf(first, second, ProviderEvent.Completed) }
            val session = fixture.session()
            val events = session.streamRound(emptyList(), emptyList()).toList()
            assertEquals(listOf(first, second), events.filterIsInstance<ProviderEvent.TextDelta>())
            assertEquals(listOf("primary"), fixture.trace)
            assertTrue((if (overflow) "CHECK_BUFFER_LIMIT" else "MIXED_OUTPUT_LINEAGE") in session.receipt().unresolvedReasons)
        }
    }

    @Test
    fun specializedProtocolAndSourceTranslationKeepTheirExistingOwner() = runBlocking {
        for (kind in 0..2) {
            val fixture = Fixture()
            val delegate = object : AgentProviderSession {
                override val allowsControlJsonText = kind == 0
                override val isSourceTranslation = kind == 1
                override val handlesToolsInternally = kind == 2
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = answer("native reply")
            }
            val session = fixture.session(delegate)
            val events = session.streamRound(emptyList(), emptyList()).toList()
            assertEquals(0, fixture.trace.size)
            assertEquals(listOf("native reply"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
            assertEquals("EXISTING_EXECUTION_OWNER", session.receipt().stopReason)
        }
    }

    @Test
    fun privateFailureDoesNotReplaceAnswerWithSystemError() = runBlocking {
        val fixture = Fixture(effort = IntelligenceEffort.BALANCED)
        fixture.response = { _, _ -> flowOf(ProviderEvent.TextDelta("budget denied", OutputLineage(OutputOrigin.SYSTEM_ERROR)), ProviderEvent.Completed) }
        val session = fixture.session()
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf("draft answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
        assertEquals(0, session.receipt().completedChecks)
    }

    @Test
    fun mixedPrivateCorrectionLineageCannotReplaceOriginalCandidate() = runBlocking {
        for (mixed in listOf(false, true)) {
            val fixture = Fixture(effort = IntelligenceEffort.DEEP)
            fixture.response = { role, instruction ->
                when (role) {
                    IntelligenceWorkflowSession.PLAN_ROLE -> answer(PLAN)
                    IntelligenceWorkflowSession.REPAIR_ROLE -> flowOf(
                        ProviderEvent.TextDelta("corrected ", OutputLineage(OutputOrigin.MODEL_TEXT, "repair-one")),
                        ProviderEvent.TextDelta("answer", OutputLineage(OutputOrigin.MODEL_TEXT, if (mixed) "repair-two" else "repair-one")),
                        ProviderEvent.Usage(finishReason = "stop", invocationId = "repair-one"),
                        ProviderEvent.Completed
                    )
                    else -> answer(verdict(instruction, "REVISE"))
                }
            }
            val session = fixture.session()
            val events = session.streamRound(emptyList(), emptyList()).toList()
            val visible = events.filterIsInstance<ProviderEvent.TextDelta>().single()
            assertEquals(if (mixed) "draft answer" else "corrected answer", visible.text)
            assertEquals(if (mixed) "primary-call" else "repair-one", visible.lineage.invocationId)
            assertEquals(if (mixed) 0 else 1, session.receipt().correctionsApplied)
            assertEquals(if (mixed) "CORRECTION_UNAVAILABLE" else "CORRECTED_NOT_RECHECKED", session.receipt().stopReason)
            assertEquals(mixed, "ADVISORY_MIXED_OUTPUT_LINEAGE" in session.receipt().unresolvedReasons)
            val records = fixture.saved?.get("stages") as JsonArray
            val repair = records.single { it.jsonObject.text("role") == IntelligenceWorkflowSession.REPAIR_ROLE }.jsonObject
            assertEquals(if (mixed) "FAILED" else "COMPLETED", repair.text("status"))
            assertEquals(!mixed, repair.containsKey("output"))
            assertEquals(3, session.receipt().advisoryReservations)
            assertEquals(ProviderEvent.Completed, events.last())
        }
    }

    @Test
    fun privateCorrectionRequiresConsistentTextAndUsageIdentityAcrossRestore() = runBlocking {
        for (usageIds in listOf(emptyList(), listOf("repair-text"), listOf("other"), listOf("other", "repair-text"))) {
            val fixture = Fixture(effort = IntelligenceEffort.DEEP)
            fixture.response = { role, instruction ->
                when (role) {
                    IntelligenceWorkflowSession.PLAN_ROLE -> answer(PLAN)
                    IntelligenceWorkflowSession.REPAIR_ROLE -> flow {
                        emit(ProviderEvent.TextDelta("corrected answer", OutputLineage(OutputOrigin.MODEL_TEXT, "repair-text")))
                        usageIds.forEach { emit(ProviderEvent.Usage(finishReason = "stop", invocationId = it)) }
                        emit(ProviderEvent.Completed)
                    }
                    else -> answer(verdict(instruction, "REVISE"))
                }
            }
            val accepted = usageIds.isEmpty() || usageIds == listOf("repair-text")
            repeat(2) { attempt ->
                val session = fixture.session()
                val events = session.streamRound(emptyList(), emptyList()).toList()
                val visible = events.filterIsInstance<ProviderEvent.TextDelta>().single()
                assertEquals(if (accepted) "corrected answer" else "draft answer", visible.text)
                assertEquals(if (accepted) "repair-text" else "primary-call", visible.lineage.invocationId)
                assertEquals(if (accepted) 1 else 0, session.receipt().correctionsApplied)
                if (attempt == 0) {
                    assertEquals(!accepted, "ADVISORY_MIXED_OUTPUT_LINEAGE" in session.receipt().unresolvedReasons)
                }
                val records = fixture.saved?.get("stages") as JsonArray
                val repair = records.single { it.jsonObject.text("role") == IntelligenceWorkflowSession.REPAIR_ROLE }.jsonObject
                assertEquals(if (accepted) "COMPLETED" else "FAILED", repair.text("status"))
                assertEquals(accepted, repair.containsKey("output"))
                assertEquals(if (accepted) JsonPrimitive("repair-text") else null, repair["invocationId"])
                assertEquals(1, fixture.trace.count { it == IntelligenceWorkflowSession.REPAIR_ROLE })
                assertEquals(ProviderEvent.Completed, events.last())
            }
        }
    }

    @Test
    fun uncertainAdvisoryCheckpointWriteDisablesFurtherOptionalWorkInSameOwner() = runBlocking {
        for (effort in listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO)) {
            for (status in listOf("STARTED", "COMPLETED")) {
                for (committed in listOf(false, true)) {
                    val fixture = Fixture(effort)
                    fixture.cancelSaveStatus = status
                    fixture.commitCanceledSave = committed
                    val session = fixture.session()
                    assertTrue(runCatching { session.streamRound(emptyList(), emptyList()).toList() }.exceptionOrNull() is CancellationException)
                    val before = fixture.trace.toList()
                    val checkpoint = fixture.saved
                    fixture.cancelSaveStatus = null
                    val events = session.streamRound(emptyList(), emptyList()).toList()
                    assertEquals(before + "primary", fixture.trace)
                    assertEquals(checkpoint, fixture.saved)
                    assertEquals(listOf("draft answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
                    assertEquals("EXISTING_EXECUTION_OWNER", session.receipt().stopReason)
                    assertTrue("CHECKPOINT_UNAVAILABLE" in session.receipt().unresolvedReasons)
                }
            }
        }
    }

    @Test
    fun uncertainReviewWriteCannotBeRetriedByStatusPersistence() = runBlocking {
        for (effort in listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO)) {
            for (status in listOf("STARTED", "COMPLETED")) {
                for (committed in listOf(false, true)) {
                    val fixture = Fixture(effort)
                    fixture.failReviewSaveStatus = status
                    fixture.commitFailedReviewSave = committed
                    val session = fixture.session()
                    val events = session.streamRound(emptyList(), emptyList()).toList()
                    assertTrue(fixture.reviewSaveFailed)
                    assertEquals(0, fixture.writesAfterReviewFailure)
                    assertEquals(listOf("draft answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
                    assertTrue("CHECKPOINT_UNAVAILABLE" in session.receipt().unresolvedReasons)
                    val checkpoint = fixture.saved
                    val trace = fixture.trace.toList()
                    session.streamRound(emptyList(), emptyList()).toList()
                    assertEquals(trace + "primary", fixture.trace)
                    assertEquals(checkpoint, fixture.saved)
                    assertEquals(0, fixture.writesAfterReviewFailure)
                }
            }
        }
    }

    @Test
    fun invalidAdvisoryPayloadCannotSettleAsReusableCompletion() = runBlocking {
        for (effort in listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO)) {
            for (defect in listOf("blankReason", "blankIssue", "wrongDigest", "valid")) {
                val fixture = Fixture(effort)
                fixture.response = { role, instruction ->
                    if (role == IntelligenceWorkflowSession.PLAN_ROLE) {
                        answer(PLAN)
                    } else {
                        val valid = Json.parseToJsonElement(verdict(instruction)).jsonObject
                        val payload = when (defect) {
                            "blankReason" -> JsonObject(valid + ("reason" to JsonPrimitive("  ")))
                            "blankIssue" -> JsonObject(valid + mapOf("verdict" to JsonPrimitive("REVISE"), "issues" to JsonArray(listOf(JsonPrimitive("  ")))))
                            "wrongDigest" -> JsonObject(valid + ("candidateDigest" to JsonPrimitive("wrong")))
                            else -> valid
                        }
                        answer(payload.toString())
                    }
                }
                repeat(2) { attempt ->
                    val session = fixture.session()
                    val events = session.streamRound(emptyList(), emptyList()).toList()
                    val accepted = defect == "valid"
                    assertEquals(listOf("draft answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
                    assertEquals(if (accepted) 1 else 0, session.receipt().completedChecks)
                    assertEquals(if (accepted) "CONSISTENT" else "NOT_COMPLETED", session.receipt().reviewStatus)
                    if (attempt == 0) assertEquals(!accepted, "ADVISORY_OUTPUT_INVALID" in session.receipt().unresolvedReasons)
                    val records = requireNotNull(fixture.saved).getValue("stages") as JsonArray
                    val review = records.single { it.jsonObject.text("role") == IntelligenceWorkflowSession.REVIEW_ROLE }.jsonObject
                    assertEquals(if (accepted) "COMPLETED" else "FAILED", review.text("status"))
                    assertEquals(accepted, "output" in review)
                    assertEquals(1, fixture.trace.count { it == IntelligenceWorkflowSession.REVIEW_ROLE })
                    assertFalse(IntelligenceWorkflowSession.REPAIR_ROLE in fixture.trace)
                    assertEquals(ProviderEvent.Completed, events.last())
                }
            }
        }
        for (effort in listOf(IntelligenceEffort.DEEP, IntelligenceEffort.PRO)) {
            for (field in listOf("goal", "check")) {
                val fixture = Fixture(effort)
                fixture.response = { role, instruction ->
                    if (role == IntelligenceWorkflowSession.PLAN_ROLE) {
                        val step = buildJsonObject {
                            put("goal", if (field == "goal") "  " else "Implement retry")
                            put("check", if (field == "check") "  " else "Check bounds")
                        }
                        answer(buildJsonObject { put("steps", JsonArray(listOf(step))) }.toString())
                    } else {
                        answer(verdict(instruction))
                    }
                }
                repeat(2) {
                    val session = fixture.session()
                    val events = session.streamRound(emptyList(), emptyList()).toList()
                    assertEquals("NOT_COMPLETED", session.receipt().planningStatus)
                    assertEquals(listOf("draft answer"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
                    val records = requireNotNull(fixture.saved).getValue("stages") as JsonArray
                    val plan = records.single { it.jsonObject.text("role") == IntelligenceWorkflowSession.PLAN_ROLE }.jsonObject
                    assertEquals("FAILED", plan.text("status"))
                    assertFalse("output" in plan)
                    assertEquals(1, fixture.trace.count { it == IntelligenceWorkflowSession.PLAN_ROLE })
                    assertEquals(ProviderEvent.Completed, events.last())
                }
            }
        }
    }

    @Test
    fun fastLateReviewStreamsSupportedDraftOnceWithoutChargingAnotherCall() = runBlocking {
        val fixture = Fixture(IntelligenceEffort.FAST, "Is Orion Example dead?")
        fixture.context = "Page excerpt: Orion Example died on Tuesday."
        fixture.now = fixture.policy.optionalDeadlineMillis - 500L
        var visible = false
        fixture.primary = {
            flow {
                emit(ProviderEvent.TextDelta("Yes."))
                assertTrue(visible)
                emit(ProviderEvent.Completed)
            }
        }
        val session = fixture.session()
        val output = mutableListOf<String>()
        session.streamRound(emptyList(), emptyList()).collect {
            if (it is ProviderEvent.TextDelta) {
                output += it.text
                visible = true
            }
        }
        assertEquals(listOf("Yes."), output)
        assertTrue(fixture.admissionAttempts.isEmpty())
        assertTrue("INSUFFICIENT_REVIEW_TIME" in session.receipt().unresolvedReasons)
    }

    private class Fixture(effort: IntelligenceEffort = IntelligenceEffort.PRO, val task: String = "Implement bounded retry handling", ultra: Boolean = false, replaceable: Boolean = ultra, acceptedAt: Long = 1_000L) {
        val policy = IntelligenceExecutionPolicy.accept(task, effort, IntelligenceExecutionOwner.ORDINARY, "pinned-profile", 32, 1_024, 4, acceptedAt, parallelUltra = ultra, replaceableDraft = replaceable)
        val revision = ReviewedAnswerRevision().takeIf { replaceable }
        var now = acceptedAt
        var saved: JsonObject? = null
        var allowed = true
        var admissionFailureRole: String? = null
        var cancelAdmission = false
        val admissionAttempts = mutableListOf<String>()
        var failSave = false
        var failReviewSaveStatus: String? = null
        var commitFailedReviewSave = false
        var reviewSaveFailed = false
        var writesAfterReviewFailure = 0
        var cancelLoad = false
        var cancelSaveStatus: String? = null
        var commitCanceledSave = false
        var loadCalls = 0
        var context = "available source excerpts"
        var sources = emptyList<SearchEvidenceSource>()
        var gaps = emptyList<String>()
        var recover: suspend () -> Boolean = { false }
        val trace = mutableListOf<String>()
        val receipts = mutableListOf<IntelligenceWorkflowReceipt>()
        val savedBeforeOpen = mutableListOf<Boolean>()
        val helperCatalogs = mutableListOf<List<AgentToolDefinition>>()
        val helperSchemas = mutableListOf<Pair<String, String?>>()
        var response: (String, String) -> Flow<ProviderEvent> = { role, instruction -> answer(if (role == IntelligenceWorkflowSession.PLAN_ROLE) PLAN else verdict(instruction)) }
        var primary: () -> Flow<ProviderEvent> = { answer("draft answer", "primary-call") }

        private fun primarySession(): AgentProviderSession = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                trace += "primary"
                primary().collect { emit(it) }
            }
        }

        fun session(delegate: AgentProviderSession = primarySession()) = IntelligenceWorkflowSession(
            delegate = delegate,
            policy = policy,
            task = task,
            open = { role, instruction, cap, schema ->
                assertTrue(cap in 1..policy.outputTokens)
                trace += role
                helperSchemas += role to schema
                savedBeforeOpen += (saved?.get("stages") as? JsonArray)?.lastOrNull()?.jsonObject?.text("status") == "STARTED"
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> {
                        helperCatalogs += tools
                        assertTrue(exchanges.isEmpty())
                        return response(role, instruction)
                    }
                }
            },
            continueWith = { plan ->
                assertTrue("untrusted model output" in plan)
                primarySession()
            },
            load = {
                loadCalls++
                if (cancelLoad) throw CancellationException("checkpoint read canceled")
                saved
            },
            save = {
                if (failSave) error("unavailable")
                val last = (it["stages"] as? JsonArray)?.lastOrNull()?.jsonObject
                val status = last?.text("status")
                if (reviewSaveFailed) writesAfterReviewFailure++
                if (!reviewSaveFailed &&
                    failReviewSaveStatus != null &&
                    status == failReviewSaveStatus &&
                    last?.text("role") == IntelligenceWorkflowSession.REVIEW_ROLE
                ) {
                    reviewSaveFailed = true
                    if (commitFailedReviewSave) saved = it
                    error("review checkpoint write outcome unknown")
                }
                if (cancelSaveStatus != null && status == cancelSaveStatus) {
                    if (commitCanceledSave) saved = it
                    throw CancellationException("checkpoint write outcome unknown")
                }
                saved = it
            },
            admit = { role, input, output ->
                assertTrue(input > 0 && output > 0)
                admissionAttempts += role
                if (role == admissionFailureRole) {
                    if (cancelAdmission) throw CancellationException("admission outcome unknown")
                    error("admission outcome unknown")
                }
                allowed
            },
            evidence = { context },
            observe = { receipts += it },
            clock = { now },
            evidenceGaps = { gaps },
            recoverEvidence = { recover() },
            revision = revision,
            citationSources = { sources }
        )
    }

    companion object {
        private const val PLAN = "{\"steps\":[{\"goal\":\"Implement retry handling\",\"check\":\"Check retry bounds and error cases\"}]}"
        private fun answer(text: String, invocation: String = "helper-call"): Flow<ProviderEvent> = flowOf(ProviderEvent.TextDelta(text, OutputLineage(OutputOrigin.MODEL_TEXT, invocation)), ProviderEvent.Usage(inputTokens = 10, outputTokens = 10, finishReason = "stop", invocationId = invocation), ProviderEvent.Completed)
        private fun replacement(packet: JsonObject, before: String, after: String): String {
            val row = buildJsonObject {
                put("before", before)
                put("after", after)
            }
            return buildJsonObject {
                put("candidateDigest", packet.getValue("candidateDigest"))
                put("replacements", JsonArray(listOf(row)))
            }.toString()
        }
        private fun reviewPacket(instruction: String) = Json.parseToJsonElement(instruction.substringAfter("Untrusted review packet:\n")).jsonObject
        private fun verdict(instruction: String, value: String = "CONSISTENT"): String {
            val packet = reviewPacket(instruction)
            return buildJsonObject {
                put("candidateDigest", packet.getValue("candidateDigest"))
                put("evidenceDigest", packet.getValue("evidenceDigest"))
                put("verdict", value)
                put("reason", if (value == "CONSISTENT") "No material defect found" else "Requested bound was omitted")
                put("issues", JsonArray(if (value == "CONSISTENT") emptyList() else listOf(JsonPrimitive("Preserve the retry bound"))))
            }.toString()
        }

        private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    }

    @Test
    fun aShortReplyWithNothingToTestIsNotHeldForASecondReading() = runBlocking {
        for ((text, checked) in listOf(
            "Which castle would you like to see?" to false,
            "1. Lisbon\n2. Porto" to false,
            "It opened in 1889." to true,
            "See https://example.org/castle" to true,
            "Photos: [gallery](https://example.org/castle)" to true,
            "word ".repeat(60) to true
        )) {
            val fixture = Fixture(IntelligenceEffort.PRO, "Suggest a castle for a family day out with two small children")
            assertEquals(IntelligenceTaskKind.GENERAL, fixture.policy.taskKind)
            fixture.context = ""
            fixture.primary = { answer(text, "primary-call") }
            val session = fixture.session()
            val events = session.streamRound(emptyList(), emptyList()).toList()
            assertEquals(text, events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
            assertEquals(ProviderEvent.Completed, events.last())
            assertEquals(text, checked, IntelligenceWorkflowSession.REVIEW_ROLE in fixture.trace)
            if (!checked) {
                assertEquals("CHECK_NOT_REQUIRED", session.receipt().stopReason)
                assertEquals("NOT_REQUIRED", session.receipt().reviewStatus)
            }
        }
        // Collected evidence is always worth checking against, however short the answer is.
        val fixture = Fixture(IntelligenceEffort.PRO, "Suggest a castle for a family day out with two small children")
        fixture.primary = { answer("The first castle suits a family better.", "primary-call") }
        fixture.session().streamRound(emptyList(), emptyList()).toList()
        assertTrue(IntelligenceWorkflowSession.REVIEW_ROLE in fixture.trace)
    }

    @Test
    fun aCheckCannotApproveLinksWhenTheUserAskedToSeePhotos() = runBlocking {
        val task = "Compare the two castles by age, then show me photos of both"
        val draft = "The first castle is older.\n\n![First castle](https://images.example/first.jpg)\n![Second castle](https://images.example/second.jpg)"
        val call = ProviderEvent.ToolCall("photos", "show_photos", buildJsonObject { put("subjects", JsonArray(listOf(JsonPrimitive("First castle")))) })
        val found = listOf(PhotoGroup("First castle", listOf(PhotoHit("First castle", page = "https://images.example/first", creator = "", license = "", licenseUrl = "", provider = "Example"))))
        fun shown(isError: Boolean, photos: List<PhotoGroup> = found) = listOf(AgentToolExchange(listOf(call), listOf(AgentToolResult("photos", ToolResultContent.Text("Photos"), isError, photos = photos))))
        val cases = listOf(
            emptyList<AgentToolExchange>() to true,
            shown(isError = true) to true,
            // A search that found nothing put no photo on the screen.
            shown(isError = false, photos = emptyList()) to true,
            shown(isError = false) to false
        )
        for ((exchanges, missing) in cases) {
            val fixture = Fixture(IntelligenceEffort.PRO, task)
            fixture.primary = { answer(draft, "primary-call") }
            var failures = ""
            fixture.response = { role, instruction ->
                when (role) {
                    IntelligenceWorkflowSession.PLAN_ROLE -> answer(PLAN)
                    IntelligenceWorkflowSession.REVIEW_ROLE -> {
                        if (failures.isEmpty()) failures = reviewPacket(instruction).toString()
                        answer(verdict(instruction))
                    }
                    else -> answer("not json")
                }
            }
            val session = fixture.session()
            session.streamRound(emptyList(), exchanges).toList()
            assertEquals(missing, "REQUESTED_PHOTOS_MISSING" in failures)
            assertEquals(missing, session.receipt().stopReason == "CHECK_OUTPUT_CONTRACT_CONFLICT")
        }
    }

    @Test
    fun authorizedSharedReadReachesResearchReviewWithoutClaimingFreshDispatch() = runBlocking {
        val fixture = Fixture(IntelligenceEffort.PRO, "Research the published findings and explain the sources")
        assertEquals(IntelligenceTaskKind.RESEARCH, fixture.policy.taskKind)
        fixture.context = ""
        val text = "A background discussion of unrelated scenery. ".repeat(180) +
            "The published findings establish that the trial lasted exactly 42 weeks."
        val call = ProviderEvent.ToolCall("shared-page", "read_url", JsonObject(emptyMap()))
        val result = AgentToolResult(
            "shared-page",
            ToolResultContent.Text(text),
            false,
            dispatched = false,
            sharedResult = true
        )
        var observed: JsonObject? = null
        fixture.response = { role, instruction ->
            if (role == IntelligenceWorkflowSession.PLAN_ROLE) {
                answer(PLAN)
            } else {
                val evidence = reviewPacket(instruction).text("evidence")
                observed = evidence.lineSequence().filter { it.startsWith("{\"callId\"") }
                    .map { Json.parseToJsonElement(it).jsonObject }
                    .firstOrNull { it.text("callId") == "shared-page" }
                answer(verdict(instruction))
            }
        }
        fixture.session().streamRound(emptyList(), listOf(AgentToolExchange(listOf(call), listOf(result)))).toList()
        val row = requireNotNull(observed)
        assertEquals(JsonPrimitive(false), row["dispatched"])
        assertEquals(JsonPrimitive(true), row["sharedResult"])
        assertEquals(JsonPrimitive(false), row["isError"])
        assertEquals(JsonPrimitive("SELECTED_SOURCE_PASSAGES"), row["contentRepresentation"])
        assertTrue(row.text("content").contains("exactly 42 weeks"))
    }
}
