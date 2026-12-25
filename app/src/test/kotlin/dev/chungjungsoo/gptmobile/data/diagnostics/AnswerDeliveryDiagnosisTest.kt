package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation
import dev.chungjungsoo.gptmobile.data.accounting.ProviderCallReceipt
import dev.chungjungsoo.gptmobile.data.agent.AnswerDeliveryReceipt
import dev.chungjungsoo.gptmobile.data.agent.AnswerOutputOwner
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerDeliveryDiagnosisTest {
    private val digest = researchHash("answer")
    private val receipt = AnswerDeliveryReceipt(runId = "run", messageId = 4, ownershipFence = 8, persistedRevisionDigest = digest, persistedOutcome = "COMPLETED", outputOwners = listOf(AnswerOutputOwner(OutputOrigin.MODEL_TEXT, "model", digest)), outputOwnersComplete = true)
    private val invocation = ModelInvocation("model", "run", "turn", "LLAMA", "", "primary", 12, 2, status = "COMPLETED", usageEvidenceJson = buildJsonObject { put("provider_receipt", ProviderCallReceipt("model", generationCompleted = true).json()) }.toString())
    private fun event(kind: RunDiagnosticKind, at: Long, boundary: OutputTraceBoundary? = null, part: String? = null) = RunDiagnosticEvent(
        eventId = "event-$at", processSession = "process", runId = "run", streamId = "stream", sequence = at, capturedAtMillis = at, monotonicNanos = at, kind = kind, role = RunDiagnosticRole.PRIMARY, invocationId = "model", fence = 8,
        measured = if (kind == RunDiagnosticKind.FIRST_VISIBLE_TEXT) true else null, outputBoundary = boundary, outputPartId = part, outputOrigin = OutputOrigin.MODEL_TEXT, outputFingerprint = if (boundary != null) OutputFingerprint(6, digest) else null
    )
    private val commit = event(RunDiagnosticKind.OUTPUT_CHECKPOINT, 1, OutputTraceBoundary.COMMITTED)
    private val input = event(RunDiagnosticKind.OUTPUT_CHECKPOINT, 2, OutputTraceBoundary.RENDER_INPUT, "part")
    private val draw = event(RunDiagnosticKind.FIRST_VISIBLE_TEXT, 3, part = "part")
    private fun diagnosis(saved: AnswerDeliveryReceipt = receipt, records: List<ModelInvocation> = listOf(invocation), events: List<RunDiagnosticEvent> = listOf(commit, input, draw)) = AnswerDeliveryDiagnosis.inspect("run", 8, digest, saved, records, events)

    @Test fun generationPublicationAndDrawMustBelongToTheSameBytesAndFence() {
        assertEquals("OWNED_ANSWER_DRAWN", diagnosis().stage)
        for (changed in listOf(receipt.copy(runId = "other"), receipt.copy(ownershipFence = 9), receipt.copy(persistedRevisionDigest = researchHash("other")), receipt.copy(version = 2))) {
            assertEquals("PUBLICATION_OWNER_UNVERIFIED", diagnosis(saved = changed).stage)
        }
        assertEquals("GENERATION_LINEAGE_INCOMPLETE", diagnosis(records = listOf(invocation.copy(id = "other"))).stage)
        assertEquals("GENERATION_LINEAGE_INCOMPLETE", diagnosis(saved = receipt.copy(outputOwnersOmitted = 1)).stage)
    }

    @Test fun unrelatedDrawAndClockCannotBeAssignedToTheSavedAnswer() {
        for (bad in listOf(draw.copy(fence = 9), draw.copy(processSession = "other"), draw.copy(invocationId = "other"), draw.copy(outputPartId = "other"), draw.copy(measured = null), draw.copy(monotonicNanos = 0))) {
            assertEquals("DRAW_NOT_OBSERVED", diagnosis(events = listOf(commit, input, bad)).stage)
        }
        assertEquals("DRAW_NOT_OBSERVED", diagnosis(events = listOf(commit.copy(outputFingerprint = OutputFingerprint(7, researchHash("changed"))), input, draw)).stage)
        assertEquals("DRAW_NOT_OBSERVED", diagnosis(events = listOf(commit, input.copy(outputFingerprint = OutputFingerprint(7, researchHash("changed"))), draw)).stage)
    }

    @Test fun appReportDoesNotAcquireAnUnrelatedSuccessfulModelOrAuthorizeRegeneration() {
        val app = receipt.copy(outputOwners = listOf(AnswerOutputOwner(OutputOrigin.APPLICATION_REPORT, null, digest)))
        val result = diagnosis(saved = app, events = emptyList())
        assertEquals("DRAW_NOT_OBSERVED", result.stage)
        assertTrue(result.lines.any { it.contains("No model invocation") })
        assertTrue(result.lines.any { it.contains("must not be regenerated") })
    }
}
