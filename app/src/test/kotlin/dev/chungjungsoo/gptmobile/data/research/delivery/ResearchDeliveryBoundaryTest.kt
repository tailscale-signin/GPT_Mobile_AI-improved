package dev.chungjungsoo.gptmobile.data.research.delivery

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.model.ResearchReportDetail
import dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot
import dev.chungjungsoo.gptmobile.data.research.ResearchSource
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchDeliveryBoundaryTest {
    private val source = ResearchSource(
        "S1",
        "https://example.org/trial",
        "Sleep trial",
        "Read",
        "The randomized trial enrolled 20 participants. Scores were 9 versus 14 points. Follow-up was short."
    )
    private val packet = ResearchDeliveryPacket.build(ResearchSnapshot("sleep trial", sources = listOf(source)), ResearchReportDetail.BRIEF)
    private val good = "The randomized trial enrolled 20 participants. [S1]"
    private val bad = "The trial cured 999 participants. [S1]"
    private val report = "Partial coverage. Independent review is not available.\n\n$good\n\n## References\n\n[S1] ${source.url}"
    private val invalidReport = report.replace("\n\n## References", "\n\n$bad\n\n## References")

    private fun session(block: suspend FlowCollector<ProviderEvent>.() -> Unit) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow(block)
    }

    @Test fun consentRevokedAfterBufferedCompletionCannotPublishTextOrReceipt() = runTest {
        var allowed = true
        val receipts = mutableListOf<ResearchDeliveryReceipt>()
        val writer = session {
            emit(ProviderEvent.TextDelta(report))
            allowed = false
            emit(ProviderEvent.Completed)
        }
        val delivery = ResearchDeliverySession(
            writer,
            { packet },
            saveReceipt = { receipts += it },
            validateAccess = { check(allowed) { "DOCUMENT_RECALL_STALE: consent changed" } }
        ) { _, _ -> writer }
        val events = mutableListOf<ProviderEvent>()
        val error = runCatching { delivery.streamRound(emptyList(), emptyList()).collect { events += it } }.exceptionOrNull()
        assertEquals("DOCUMENT_RECALL_STALE: consent changed", error?.message)
        assertFalse(events.any { it is ProviderEvent.TextDelta || it == ProviderEvent.Completed })
        assertTrue(receipts.isEmpty())
    }

    @Test fun revocationDuringRepairCannotExposePreservedParagraphsOrEvidenceFallback() = runTest {
        var allowed = true
        val initial = session {
            emit(ProviderEvent.TextDelta(invalidReport))
            emit(ProviderEvent.Completed)
        }
        val correction = session {
            emit(ProviderEvent.TextDelta("{\"replacements\":[],\"append\":\"\"}"))
            allowed = false
            emit(ProviderEvent.Completed)
        }
        val delivery = ResearchDeliverySession(
            initial,
            { packet },
            validateAccess = { check(allowed) { "PROFILE_CONFIGURATION_CHANGED: endpoint changed" } }
        ) { _, repair -> if (repair) correction else initial }
        val events = mutableListOf<ProviderEvent>()
        val error = runCatching { delivery.streamRound(emptyList(), emptyList()).collect { events += it } }.exceptionOrNull()
        assertEquals("PROFILE_CONFIGURATION_CHANGED: endpoint changed", error?.message)
        assertFalse(events.any { it is ProviderEvent.TextDelta || it == ProviderEvent.Completed })
        assertFalse(events.filterIsInstance<ProviderEvent.Notice>().any { it.researchDelivery != null })
    }

    @Test fun typedAuthorizationCodesAbortRepairEvenWhenTheMessageHasNoCode() = runTest {
        for (code in listOf("DOCUMENT_RECALL_STALE", "PROFILE_CONFIGURATION_CHANGED", "PROFILE_REMOVED", "PROFILE_DISABLED", "PROFILE_IDENTITY_AMBIGUOUS", "REQUEST_IDENTITY_CHANGED")) {
            val initial = session {
                emit(ProviderEvent.TextDelta(invalidReport))
                emit(ProviderEvent.Completed)
            }
            val denied = session { emit(ProviderEvent.Failed("The retained destination is no longer authorized.", errorCode = code)) }
            val delivery = ResearchDeliverySession(initial, { packet }) { _, repair -> if (repair) denied else initial }
            val events = delivery.streamRound(emptyList(), emptyList()).toList()
            assertEquals(code, events.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
            assertFalse(events.any { it is ProviderEvent.TextDelta || it == ProviderEvent.Completed })
            assertFalse(events.filterIsInstance<ProviderEvent.Notice>().any { it.researchDelivery != null })
        }
    }

    @Test fun wrappedSecurityDenialIsNotConvertedToAnEvidenceFallback() = runTest {
        val initial = session {
            emit(ProviderEvent.TextDelta(invalidReport))
            emit(ProviderEvent.Completed)
        }
        val denial = IllegalStateException("Dispatch rejected", SecurityException("Destination changed"))
        val receipts = mutableListOf<ResearchDeliveryReceipt>()
        val delivery = ResearchDeliverySession(initial, { packet }, saveReceipt = { receipts += it }) { _, repair -> if (repair) throw denial else initial }
        val events = mutableListOf<ProviderEvent>()
        val error = runCatching { delivery.streamRound(emptyList(), emptyList()).collect { events += it } }.exceptionOrNull()
        // Coroutine stack recovery may copy the wrapper; authorization is carried
        // by its typed cause, not by object identity across a suspension boundary.
        assertTrue(error is IllegalStateException)
        assertEquals("Dispatch rejected", error?.message)
        assertTrue(generateSequence(error) { it.cause }.any { it is SecurityException && it.message == "Destination changed" })
        assertFalse(events.any { it is ProviderEvent.TextDelta || it == ProviderEvent.Completed })
        assertFalse(events.filterIsInstance<ProviderEvent.Notice>().any { it.researchDelivery != null })
        assertTrue(receipts.isEmpty())
    }

    @Test fun failedRepairRetainsExactValidParagraphBytesAndRejectsTheReport() = runTest {
        val preserved = "The randomized trial enrolled 20 participants.\n  Follow-up was short. [S1]"
        val initial = session {
            emit(ProviderEvent.TextDelta("$preserved\n\n$bad\n\nPartial coverage. Independent review is not available."))
            emit(ProviderEvent.Completed)
        }
        val interrupted = session {
            emit(ProviderEvent.TextDelta("{\"replacements\":["))
            emit(ProviderEvent.Failed("DNS lookup failed", transportComplete = false, errorCode = "DNS_FAILURE"))
        }
        val receipts = mutableListOf<ResearchDeliveryReceipt>()
        val delivery = ResearchDeliverySession(initial, { packet }, saveReceipt = { receipts += it }) { _, repair -> if (repair) interrupted else initial }
        val events = delivery.streamRound(emptyList(), emptyList()).toList()
        val text = events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }
        assertTrue(text.contains(preserved))
        assertFalse(text.contains(bad))
        assertFalse(text.contains("{\"replacements\""))
        assertTrue(text.contains("Unresolved delivery checks"))
        assertTrue(text.contains("Saved evidence and remaining gaps"))
        assertEquals(ResearchReportValidity.EVIDENCE_ONLY, receipts.single().reportValidity)
        assertFalse(receipts.single().accepted)
        assertFalse(events.contains(ProviderEvent.Completed))
    }

    @Test fun accessRevokedWhileTheDurableReceiptIsSavedStopsPublication() = runTest {
        var allowed = true
        val receipts = mutableListOf<ResearchDeliveryReceipt>()
        val writer = session {
            emit(ProviderEvent.TextDelta(report))
            emit(ProviderEvent.Completed)
        }
        val delivery = ResearchDeliverySession(
            writer,
            { packet },
            saveReceipt = {
                receipts += it
                allowed = false
            },
            validateAccess = { check(allowed) { "SOURCE_PERMISSION_REVOKED" } }
        ) { _, _ -> writer }
        val events = mutableListOf<ProviderEvent>()
        val error = runCatching { delivery.streamRound(emptyList(), emptyList()).collect { events += it } }.exceptionOrNull()
        assertEquals("SOURCE_PERMISSION_REVOKED", error?.message)
        // The report is retained for recovery before delivery, but none of it is shown.
        assertEquals(1, receipts.size)
        assertFalse(events.any { it is ProviderEvent.TextDelta })
        assertFalse(events.filterIsInstance<ProviderEvent.Notice>().any { it.researchDelivery?.accepted == true })
        assertFalse(events.contains(ProviderEvent.Completed))
    }

    @Test fun initialWrapperPersistsAcrossToolRoundsWhileThePacketIsRefreshed() = runTest {
        var rounds = 0
        var prepared = 0
        var created = 0
        var packetReads = 0
        val call = ProviderEvent.ToolCall("read", "read_url", JsonObject(emptyMap()))
        val writer = session {
            rounds++
            if (rounds == 1) emit(call) else emit(ProviderEvent.TextDelta(report))
            emit(ProviderEvent.Completed)
        }
        val delivery = ResearchDeliverySession(
            writer,
            {
                packetReads++
                packet
            },
            prepareInitial = { raw, instruction ->
                prepared++
                assertTrue(instruction.contains("Untrusted research packet"))
                raw
            }
        ) { _, _ ->
            created++
            writer
        }
        val first = delivery.streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf(call), first.filterIsInstance<ProviderEvent.ToolCall>())
        val exchange = AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Text("Saved passage"), false)))
        val second = delivery.streamRound(emptyList(), listOf(exchange)).toList()
        assertEquals(1, created)
        assertEquals(1, prepared)
        assertEquals(2, rounds)
        // Read before each round and again before publishing the buffered answer.
        assertEquals(3, packetReads)
        assertTrue(second.filterIsInstance<ProviderEvent.Notice>().single { it.researchDelivery != null }.researchDelivery!!.accepted)
    }

    @Test fun writerPicksUpANewCaptureBetweenToolRounds() = runTest {
        var latest = packet
        val inputs = mutableListOf<String>()
        val call = ProviderEvent.ToolCall("read", "read_url", JsonObject(emptyMap()))
        val writer = session {
            emit(call)
            emit(ProviderEvent.Completed)
        }
        val delivery = ResearchDeliverySession(writer, { latest }) { instruction, _ ->
            inputs += instruction
            writer
        }
        delivery.streamRound(emptyList(), emptyList()).toList()
        val revised = source.copy(passage = "The extended sleep study measured sleep quality at follow-up. " + source.passage)
        latest = ResearchDeliveryPacket.build(packet.snapshot.copy(sources = listOf(revised)), ResearchReportDetail.BRIEF)
        val exchange = AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Text(revised.passage), false)))
        delivery.streamRound(emptyList(), listOf(exchange)).toList()
        assertEquals(2, inputs.size)
        assertFalse("extended sleep study" in inputs.first())
        assertTrue("extended sleep study" in inputs.last())
    }

    @Test fun ordinaryChatAlsoPreparesTheInitialWrapperOnlyOnce() = runTest {
        var prepared = 0
        var rounds = 0
        val base = session {
            rounds++
            emit(ProviderEvent.TextDelta("Hello"))
            emit(ProviderEvent.Completed)
        }
        val delivery = ResearchDeliverySession(base, { null }, prepareInitial = { raw, instruction ->
            prepared++
            assertEquals("", instruction)
            raw
        }) { _, _ -> error("Ordinary chat must use its existing provider session") }
        repeat(2) { delivery.streamRound(emptyList(), emptyList()).toList() }
        assertEquals(1, prepared)
        assertEquals(2, rounds)
    }

    @Test fun emptyOrThrownWriterFailureDeliversSavedEvidenceWithoutAnotherGeneration() = runTest {
        for (throws in listOf(false, true)) {
            val receipts = mutableListOf<ResearchDeliveryReceipt>()
            var generations = 0
            val writer = session {
                generations++
                if (throws) throw java.io.IOException("socket closed")
                emit(ProviderEvent.Failed("No visible answer", errorCode = "REASONING_ONLY"))
            }
            val delivery = ResearchDeliverySession(writer, { packet }, saveReceipt = { receipts += it }) { _, _ -> writer }
            val events = delivery.streamRound(emptyList(), emptyList()).toList()
            val text = events.filterIsInstance<ProviderEvent.TextDelta>().single().text
            assertTrue(text.contains(source.url))
            assertTrue(text.contains(source.passage))
            assertTrue(text.contains("Partial coverage"))
            assertEquals(1, generations)
            assertEquals(ResearchReportValidity.EVIDENCE_ONLY, receipts.single().reportValidity)
            assertFalse(receipts.single().accepted)
            assertFalse(events.contains(ProviderEvent.Completed))
            assertEquals(1, events.filterIsInstance<ProviderEvent.Failed>().size)
        }
    }

    @Test fun authorizationFailureCannotExposeEvidenceEvenWhenWriterIsEmpty() = runTest {
        val receipts = mutableListOf<ResearchDeliveryReceipt>()
        val writer = session { emit(ProviderEvent.Failed("Access revoked", errorCode = "SOURCE_PERMISSION_REVOKED")) }
        val delivery = ResearchDeliverySession(writer, { packet }, saveReceipt = { receipts += it }) { _, _ -> writer }
        val events = delivery.streamRound(emptyList(), emptyList()).toList()
        assertFalse(events.any { it is ProviderEvent.TextDelta || it == ProviderEvent.Completed })
        assertTrue(receipts.isEmpty())
    }

    @Test fun writerCancellationDoesNotPublishAnEvidenceFallback() = runTest {
        val writer = session { throw kotlinx.coroutines.CancellationException("user stopped") }
        val delivery = ResearchDeliverySession(writer, { packet }) { _, _ -> writer }
        val events = mutableListOf<ProviderEvent>()
        val error = runCatching { delivery.streamRound(emptyList(), emptyList()).collect { events += it } }.exceptionOrNull()
        assertTrue(error is kotlinx.coroutines.CancellationException)
        assertFalse(events.any { it is ProviderEvent.TextDelta || it == ProviderEvent.Completed })
    }

    @Test fun silentWriterTerminationProducesOnePartialReportAndATerminalFailure() = runTest {
        val writer = session { }
        val receipts = mutableListOf<ResearchDeliveryReceipt>()
        val delivery = ResearchDeliverySession(writer, { packet }, saveReceipt = { receipts += it }) { _, _ -> writer }
        val events = delivery.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, events.filterIsInstance<ProviderEvent.TextDelta>().size)
        assertEquals("RESEARCH_PARTIAL", events.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
        assertEquals(ResearchReportValidity.EVIDENCE_ONLY, receipts.single().reportValidity)
        assertFalse(events.contains(ProviderEvent.Completed))
    }

    @Test fun interruptedInternalWriterUsesRefreshedEvidenceWithoutReplacingProviderFailure() = runTest {
        val initial = ResearchDeliveryPacket.build(
            ResearchSnapshot("sleep trial", sources = listOf(source.copy(status = "Blocked", passage = "", retrievalReceipt = "initial-blocker"))),
            ResearchReportDetail.BRIEF
        )
        val providerFailure = ProviderEvent.Failed("Writer connection ended", errorCode = "REASONING_ONLY")
        for (originalFailure in listOf(null, providerFailure)) {
            var currentPacket = initial
            var packetReads = 0
            var writerRounds = 0
            val receipts = mutableListOf<ResearchDeliveryReceipt>()
            val writer = object : AgentProviderSession {
                override val handlesToolsInternally = true
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    writerRounds++
                    currentPacket = packet
                    if (originalFailure != null) emit(originalFailure)
                }
            }
            val delivery = ResearchDeliverySession(
                writer,
                {
                    packetReads++
                    currentPacket
                },
                saveReceipt = { receipts += it }
            ) { _, _ -> writer }
            val events = delivery.streamRound(emptyList(), emptyList()).toList()
            val text = events.filterIsInstance<ProviderEvent.TextDelta>().single().text
            val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals(1, writerRounds)
            assertEquals(2, packetReads)
            assertTrue(text.contains(source.passage))
            assertTrue(text.contains(source.url))
            assertEquals(ResearchReportValidity.EVIDENCE_ONLY, receipts.single().reportValidity)
            assertEquals(researchHash(packet.json().toString()), receipts.single().packetDigest)
            assertTrue(receipts.single().matchesRevision(text))
            assertFalse(events.contains(ProviderEvent.Completed))
            if (originalFailure == null) {
                val details = requireNotNull(failure.failureDetails)
                assertEquals("RESEARCH_PARTIAL", failure.errorCode)
                assertEquals(JsonPrimitive("WRITER_INCOMPLETE"), details["research_delivery_criterion"])
                assertEquals(JsonPrimitive(1), details["research_read_sources"])
                assertEquals(JsonPrimitive(0), details["research_unread_sources"])
                assertEquals(JsonPrimitive(0), details["research_blocked_sources"])
                assertFalse("research_blocker_receipt_hash" in details)
            } else {
                assertEquals(originalFailure, failure)
            }
        }
    }

    @Test fun downstreamCollectorFailureCannotBeRetriedAsAWriterFailure() = runTest {
        val writer = session { emit(ProviderEvent.Notice("writer progress")) }
        val delivery = ResearchDeliverySession(writer, { packet }) { _, _ -> writer }
        val events = mutableListOf<ProviderEvent>()
        val error = runCatching {
            delivery.streamRound(emptyList(), emptyList()).collect {
                events += it
                if (it is ProviderEvent.Notice && it.message == "writer progress") error("collector failed")
            }
        }.exceptionOrNull()
        assertEquals("collector failed", error?.message)
        assertFalse(events.any { it is ProviderEvent.TextDelta || it is ProviderEvent.Failed })
    }
}
