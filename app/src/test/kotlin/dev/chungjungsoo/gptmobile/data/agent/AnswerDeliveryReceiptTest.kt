package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerDeliveryReceiptTest {
    @Test fun aPersistedExplanationRetainsUnexecutedDiagnosticOutcome() {
        val diagnostics = buildJsonObject {
            put("schema", "gptmobile.source-diagnostics.v1")
            put("task_outcome", "NOT_EXECUTED")
            put("task_verification", "NOT_MEASURED")
            put("response_delivered", true)
        }
        val initial = MessageV2(
            id = 2,
            chatId = 1,
            content = "Search and crawler probes were not executed.",
            platformType = "p",
            currentRunId = "run",
            ownershipFence = 7,
            timeline = listOf(AssistantTimelineItem(AssistantTimelineItemType.NOTICE, answerDelivery = AnswerDeliveryReceipt(runId = "run", streamCompleted = true, sourceDiagnostics = diagnostics)))
        )
        val saved = requireNotNull(initial.withPersistedAnswerDelivery("run", "COMPLETED").timeline.last().answerDelivery)
        assertEquals("COMPLETED", saved.persistedOutcome)
        assertEquals(diagnostics, saved.sourceDiagnostics)
        assertEquals(JsonPrimitive("NOT_EXECUTED"), saved.sourceDiagnostics?.get("task_outcome"))
        assertNull(saved.providerCompleted)
    }

    @Test fun reasoningAndProgressNeverBecomeAnswerBytesOrRenderProof() {
        val observed = AnswerDeliveryObservation("run")
        observed.reasoning("private thinking")
        observed.providerText("Progress: checking")
        observed.progress("Progress: checking")
        observed.emitted("Status: incomplete", dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.APPLICATION_REPORT)
        val receipt = observed.receipt(completed = true, bufferFlushed = true)
        assertEquals(0, receipt.emittedAnswerBytes)
        assertEquals(18, receipt.emittedReportBytes)
        assertNull(receipt.providerCompleted)
        assertEquals(true, receipt.streamCompleted)
        assertEquals(18, receipt.filteredProgressBytes)
        assertNull(receipt.persistedRevisionDigest)
        assertNull(receipt.renderAcknowledged)
        assertFalse(receipt.toString().contains("private thinking"))
    }

    @Test fun byteCountsAreBoundedAndFollowUtf8WithoutRetainingText() {
        val observed = AnswerDeliveryObservation("run")
        observed.emitted("Aé😀", dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.MODEL_TEXT)
        assertEquals(7, observed.receipt(true, true).emittedAnswerBytes)
        observed.emitted("a".repeat(AnswerDeliveryObservation.MAX_BYTES), dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.MODEL_TEXT)
        val receipt = observed.receipt(true, true)
        assertTrue(receipt.countsCapped)
        assertEquals(AnswerDeliveryObservation.MAX_BYTES, receipt.emittedAnswerBytes)
    }

    @Test fun persistedAnswerIsBoundToOriginalRunFenceAndBodyWithoutClaimingUiDraw() {
        val initial = MessageV2(id = 2, chatId = 1, currentRunId = "run", ownershipFence = 7, content = "Saved answer", platformType = "p")
        val message = initial.withPersistedAnswerDelivery("run", "COMPLETED")
        val receipt = requireNotNull(message.timeline.single().answerDelivery)
        assertTrue(receipt.matchesPersisted(initial, "run", "COMPLETED"))
        assertFalse(receipt.matchesPersisted(initial.copy(ownershipFence = 8), "run", "COMPLETED"))
        assertFalse(receipt.matchesPersisted(initial.copy(content = "changed"), "run", "COMPLETED"))
        assertFalse(receipt.matchesPersisted(initial, "another-run", "COMPLETED"))
        assertFalse(receipt.matchesPersisted(initial, "run", "FAILED"))
        assertNull(receipt.providerCompleted)
        assertNull(receipt.renderAcknowledged)
        assertEquals(message, message.withPersistedAnswerDelivery("run", "COMPLETED"))
    }

    @Test fun committedOwnerManifestMustMatchTheEntirePersistedTextAndStayBounded() {
        val body = AssistantTimelineItem(AssistantTimelineItemType.TEXT, content = "answer", outputLineage = dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.MODEL_TEXT, "selected"))
        val initial = MessageV2(id = 2, content = "answer", platformType = "p", currentRunId = "run", ownershipFence = 7, timeline = listOf(body))
        val receipt = requireNotNull(initial.withPersistedAnswerDelivery("run", "COMPLETED").timeline.last().answerDelivery)
        assertTrue(receipt.outputOwnersComplete)
        assertEquals("selected", receipt.outputOwners.single().invocationId)
        assertEquals(dev.chungjungsoo.gptmobile.data.research.researchHash("answer"), receipt.outputOwners.single().partDigest)
        val mismatch = requireNotNull(initial.copy(content = "other").withPersistedAnswerDelivery("run", "COMPLETED").timeline.last().answerDelivery)
        assertFalse(mismatch.outputOwnersComplete)
        val many = (1..70).map { body.copy(content = "part-$it") }
        val bounded = requireNotNull(initial.copy(content = many.joinToString("") { it.content }, timeline = many).withPersistedAnswerDelivery("run", "COMPLETED").timeline.last().answerDelivery)
        assertEquals(64, bounded.outputOwners.size)
        assertEquals(6, bounded.outputOwnersOmitted)
        assertFalse(bounded.outputOwnersComplete)
    }

    @Test fun emptyStatusAndNewerReceiptRemainDistinctFromSuccessfulAnswerDelivery() {
        val pending = MessageV2(id = 2, content = "", platformType = "p", currentRunId = "run", ownershipFence = 7)
        val saved = pending.withPersistedAnswerDelivery("run", "FAILED")
        assertEquals("FAILED", saved.timeline.single().answerDelivery?.persistedOutcome)
        assertEquals("", saved.content)
        val newer = pending.copy(timeline = listOf(AssistantTimelineItem(AssistantTimelineItemType.NOTICE, answerDelivery = AnswerDeliveryReceipt(version = 2, runId = "run"))))
        assertEquals(newer, newer.withPersistedAnswerDelivery("run", "COMPLETED"))
        assertFalse(requireNotNull(newer.timeline.single().answerDelivery).matchesPersisted(pending, "run", "COMPLETED"))
    }
}
