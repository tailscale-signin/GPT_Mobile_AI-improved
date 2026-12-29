package dev.chungjungsoo.gptmobile.data.research.delivery

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.model.ResearchReportDetail
import dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot
import dev.chungjungsoo.gptmobile.data.research.ResearchSource
import dev.chungjungsoo.gptmobile.data.research.researchHash
import java.io.IOException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchDeliveryPublicationTest {
    private fun evidence() = ResearchDeliveryPacket.build(
        ResearchSnapshot("Research fixture outcome", sources = listOf(ResearchSource("S1", "https://example.org/fixture", "Fixture outcome", "Read", "The fixture outcome is a retained observation with explicitly limited scope.", versionId = "v1"))),
        ResearchReportDetail.BRIEF
    )

    private fun receipt(text: String, packet: ResearchDeliveryPacket) = ResearchDeliveryReceipt(
        ResearchReportValidity.EVIDENCE_ONLY,
        packet.studies.isNotEmpty(),
        researchHash(packet.json().toString()),
        researchHash(text),
        sourceIds = (packet.studies + packet.unread).map { it.id },
        claimIds = packet.claims.map { researchHash(it.sourceId + it.text + it.quote) }
    )

    private class ForbiddenWriter : AgentProviderSession {
        var streams = 0
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
            streams++
            error("No writer inference is permitted in this terminal path")
        }
    }

    @Test fun noEvidenceProducesNonemptyDeterministicReportWithoutInference() = runBlocking {
        val packet = ResearchDeliveryPacket.build(ResearchSnapshot("Research an unresolved task", phase = "No acquisition evidence retained"), ResearchReportDetail.BRIEF)
        val writer = ForbiddenWriter()
        var created = 0
        var publication: Pair<String, ResearchDeliveryReceipt>? = null
        val session = ResearchDeliverySession(writer, { packet }, expectResearch = true, savePublication = { text, receipt -> publication = text to receipt }) { _, _ ->
            created++
            writer
        }
        val events = session.streamRound(emptyList(), emptyList()).toList()
        val text = events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }
        assertTrue(text.isNotBlank())
        assertFalse(text.contains("No searches ran."))
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().all { it.lineage.origin == dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.APPLICATION_REPORT && it.lineage.invocationId == null })
        assertTrue(text.contains("No verified conclusion is available"))
        assertEquals(0, writer.streams)
        assertEquals(0, created)
        assertTrue(publication?.second?.matchesRevision(text) == true)
        assertEquals(ResearchReportValidity.INCOMPLETE, publication?.second?.reportValidity)
        assertFalse(events.any { it is ProviderEvent.Completed })
    }

    @Test fun emptyCollectionWithoutAnAcquisitionRouteSkipsWriterAndPreservesTheRetrievalFailure() = runBlocking {
        val writer = ForbiddenWriter()
        val empty = ResearchDeliveryPacket.build(ResearchSnapshot("No matches", searches = 2, attempts = 2), ResearchReportDetail.BRIEF)
        for (packet in listOf(null, empty)) {
            val session = ResearchDeliverySession(writer, { packet }, expectResearch = true) { _, _ -> error("No writer can collect sources") }
            val events = session.streamRound(emptyList(), emptyList()).toList()
            val text = events.filterIsInstance<ProviderEvent.TextDelta>().single().text
            assertTrue(text.contains("No readable sources were saved."))
            assertTrue(text.contains("resume collection"))
            assertFalse(text.contains("No searches ran."))
            val failed = events.filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals("RESEARCH_PARTIAL", failed.errorCode)
            val criterion = if (packet == null) "NO_ACQUISITION_PACKET" else "NO_READABLE_SOURCES"
            assertEquals(kotlinx.serialization.json.JsonPrimitive(criterion), failed.failureDetails?.get("research_delivery_criterion"))
            assertEquals(kotlinx.serialization.json.JsonPrimitive("retrieval"), failed.failureDetails?.get("failed_stage"))
            assertEquals(kotlinx.serialization.json.JsonPrimitive("APPLICATION_REPORT"), failed.failureDetails?.get("research_output_origin"))
            assertEquals(packet?.let { kotlinx.serialization.json.JsonPrimitive(2) }, failed.failureDetails?.get("research_searches"))
            assertEquals(packet?.let { kotlinx.serialization.json.JsonPrimitive(2) }, failed.failureDetails?.get("research_attempts"))
            assertFalse(events.any { it is ProviderEvent.Completed })
        }
        assertEquals(0, writer.streams)
    }

    @Test fun emptyNativeSearchUsesTheSameRetrievalStatusAsAnEmptySavedCollection() = runBlocking {
        val empty = ResearchDeliveryPacket.build(ResearchSnapshot("No matches", searches = 2, attempts = 2), ResearchReportDetail.BRIEF)
        var calls = 0
        var publication: Pair<String, ResearchDeliveryReceipt>? = null
        val native = object : AgentProviderSession {
            override val handlesToolsInternally = true
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                calls++
                emit(ProviderEvent.TextDelta("Unsupported findings."))
                emit(ProviderEvent.Completed)
            }
        }
        val session = ResearchDeliverySession(
            native,
            { if (calls == 0) null else empty },
            expectResearch = true,
            savePublication = { text, saved -> publication = text to saved }
        ) { _, _ -> error("No repair without sources") }
        val events = session.streamRound(emptyList(), emptyList()).toList()
        val text = events.filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertEquals(ResearchStatusReport.render(empty, "NO_READABLE_SOURCES"), text)
        assertEquals(text, publication?.first)
        assertEquals(ResearchReportValidity.INCOMPLETE, publication?.second?.reportValidity)
        assertEquals(false, publication?.second?.retryEligible)
        assertTrue(text.contains("resume collection"))
        assertFalse(text.contains("Unsupported findings"))
        val details = events.filterIsInstance<ProviderEvent.Failed>().single().failureDetails
        assertEquals(kotlinx.serialization.json.JsonPrimitive("retrieval"), details?.get("failed_stage"))
        assertEquals(kotlinx.serialization.json.JsonPrimitive(2), details?.get("research_searches"))
        assertFalse(events.any { it is ProviderEvent.Completed })
        assertEquals(1, calls)
    }

    @Test fun blockedBeforeFirstSearchShowsRecoveryWithoutAnEmptyReportOrSavedEvidenceClaim() = runBlocking {
        val packet = ResearchDeliveryPacket.build(ResearchSnapshot("Unresolved question", phase = "Completion needs attention"), ResearchReportDetail.BRIEF)
        val writer = ForbiddenWriter()
        val blockers = listOf(
            "RESEARCH_WORKER_UNAVAILABLE" to "Processing",
            "RESEARCH_WORKER_PRICE_UNKNOWN" to "prices",
            "RESEARCH_COMPLETION_PRICE_UNKNOWN" to "writer and reviewer",
            "RESEARCH_ROOT_UNAVAILABLE" to "Research history",
            "NO_ACQUISITION_PACKET" to "resume collection",
            "RESEARCH_WRITER_UNAVAILABLE" to "Who answers"
        )
        for ((reason, step) in blockers) {
            val session = ResearchDeliverySession(writer, { packet }, expectResearch = true, inferenceBlocker = { reason }) { _, _ -> error("No writer") }
            val events = session.streamRound(emptyList(), emptyList()).toList()
            val text = events.filterIsInstance<ProviderEvent.TextDelta>().single().text
            assertTrue(text.contains("No searches ran."))
            assertTrue(text.contains(step))
            assertFalse(text.contains("Executive findings"))
            assertFalse(text.contains("Saved sources"))
            val failed = events.filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals("RESEARCH_PARTIAL", failed.errorCode)
            assertFalse(failed.message.contains("Saved evidence"))
            assertEquals(reason, (failed.failureDetails?.get("research_delivery_criterion") as kotlinx.serialization.json.JsonPrimitive).content)
            assertFalse(events.any { it is ProviderEvent.Completed })
        }
        assertEquals(0, writer.streams)
    }

    @Test fun finishNowRetainsExactEvidenceAndSavesBeforeAnyVisibleBytes() = runBlocking {
        val packet = evidence()
        val writer = ForbiddenWriter()
        val order = mutableListOf<String>()
        var savedText = ""
        val session = ResearchDeliverySession(
            writer,
            { packet },
            expectResearch = true,
            inferenceBlocker = { "RESEARCH_FINISH_REQUESTED" },
            savePublication = { text, saved ->
                assertTrue(saved.matchesRevision(text))
                savedText = text
                order += "publication"
            },
            saveReceipt = { order += "receipt" }
        ) { _, _ -> error("Finish now must not create a writer") }
        val events = mutableListOf<ProviderEvent>()
        session.streamRound(emptyList(), emptyList()).collect { event ->
            events += event
            if (event is ProviderEvent.TextDelta) {
                assertEquals(savedText, event.text)
                order += "text"
            }
        }
        assertEquals(listOf("publication", "receipt", "text"), order)
        assertTrue(savedText.contains("https://example.org/fixture"))
        assertEquals(0, writer.streams)
        assertTrue(events.filterIsInstance<ProviderEvent.Notice>().any { it.researchDelivery?.partial == true })
        assertFalse(events.any { it is ProviderEvent.Completed })
    }

    @Test fun newAuthorizedAttemptMustNotReplayItsPreviousPartialAsTheResult() {
        val partial = receipt("Partial", evidence())
        assertTrue(partial.canRestoreForAttempt(4L, 4L))
        assertFalse(partial.canRestoreForAttempt(4L, 5L))
        assertFalse(partial.canRestoreForAttempt(4L, null))
        val accepted = partial.copy(reportValidity = ResearchReportValidity.ACCEPTED)
        assertTrue(accepted.canRestoreForAttempt(4L, 5L))
        assertFalse(accepted.canRestoreForAttempt(5L, 4L))
    }

    @Test fun exactSavedReportRestoresWithoutWriterAndWrongCorpusOrIdentitiesNeverRestore() = runBlocking {
        val packet = evidence()
        val text = ResearchStatusReport.render(packet, "RESEARCH_FINISH_REQUESTED")
        val saved = receipt(text, packet)
        val writer = ForbiddenWriter()
        val restored = ResearchDeliverySession(writer, { packet }, expectResearch = true, restorePublication = { requested ->
            assertEquals(saved.packetDigest, requested)
            text to saved
        }) { _, _ -> error("A matching saved report must not create a writer") }
        val events = restored.streamRound(emptyList(), emptyList()).toList()
        assertEquals(text, events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertEquals(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.RETAINED_CONTENT, events.filterIsInstance<ProviderEvent.TextDelta>().single().lineage.origin)
        assertEquals(0, writer.streams)
        val diagnostics = events.filterIsInstance<ProviderEvent.Failed>().single().failureDetails
        assertEquals(kotlinx.serialization.json.JsonPrimitive("RETAINED_CONTENT"), diagnostics?.get("research_output_origin"))
        assertEquals(kotlinx.serialization.json.JsonPrimitive(1), diagnostics?.get("research_discovered_sources"))
        assertEquals(kotlinx.serialization.json.JsonPrimitive(1), diagnostics?.get("research_readable_sources"))
        assertTrue(events.filterIsInstance<ProviderEvent.Notice>().any { it.message.contains("without repeating model work") })

        val forgedText = "Untrusted saved report from a different task."
        val variants = listOf(
            saved.copy(revisionId = researchHash(forgedText), packetDigest = "different-packet"),
            saved.copy(revisionId = researchHash(forgedText), sourceIds = listOf("S-other")),
            saved.copy(revisionId = researchHash(forgedText), claimIds = listOf("invented-claim")),
            saved.copy(revisionId = "changed-report-bytes")
        )
        for (invalid in variants) {
            val session = ResearchDeliverySession(writer, { packet }, expectResearch = true, restorePublication = { forgedText to invalid }, inferenceBlocker = { "RESEARCH_FINISH_REQUESTED" }) { _, _ -> error("Deterministic fallback must not create a writer") }
            val rejected = session.streamRound(emptyList(), emptyList()).toList()
            assertFalse(rejected.filterIsInstance<ProviderEvent.TextDelta>().any { forgedText in it.text })
            assertFalse(rejected.filterIsInstance<ProviderEvent.Notice>().any { it.message.contains("Restored the saved") })
        }
    }

    @Test fun revocationAndFailedPersistencePreventVisibleReportBytes() = runBlocking {
        val packet = evidence()
        for (failure in listOf("publication", "receipt", "revoked")) {
            var allowed = true
            val events = mutableListOf<ProviderEvent>()
            val session = ResearchDeliverySession(
                ForbiddenWriter(),
                { packet },
                expectResearch = true,
                inferenceBlocker = { "RESEARCH_FINISH_REQUESTED" },
                validateAccess = { check(allowed) { "RESEARCH_AUTHORIZATION_REVOKED" } },
                savePublication = { _, _ ->
                    if (failure == "publication") {
                        throw IOException("Synthetic storage failure")
                    } else if (failure == "revoked") {
                        allowed = false
                    }
                },
                saveReceipt = { if (failure == "receipt") throw IOException("Synthetic receipt failure") }
            ) { _, _ -> error("A blocked terminal path must not create a writer") }
            assertTrue(runCatching { session.streamRound(emptyList(), emptyList()).collect { events += it } }.isFailure)
            assertFalse(events.any { it is ProviderEvent.TextDelta })
            assertFalse(events.any { it is ProviderEvent.Completed })
        }
    }

    @Test fun authorizationIsRecheckedAfterSavedReportLookup() = runBlocking {
        val packet = evidence()
        val text = ResearchStatusReport.render(packet, "RESEARCH_FINISH_REQUESTED")
        var allowed = true
        var writes = 0
        val events = mutableListOf<ProviderEvent>()
        val session = ResearchDeliverySession(
            ForbiddenWriter(),
            { packet },
            expectResearch = true,
            validateAccess = { check(allowed) { "RESEARCH_AUTHORIZATION_REVOKED" } },
            restorePublication = {
                allowed = false
                text to receipt(text, packet)
            },
            savePublication = { _, _ -> writes++ }
        ) { _, _ -> error("Restoration never creates a writer") }
        assertTrue(runCatching { session.streamRound(emptyList(), emptyList()).collect { events += it } }.isFailure)
        assertEquals(0, writes)
        assertFalse(events.any { it is ProviderEvent.TextDelta })
    }
}
