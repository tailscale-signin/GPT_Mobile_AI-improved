package dev.chungjungsoo.gptmobile.data.diagnostics

import android.app.Application
import dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot
import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
import dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext
import dev.chungjungsoo.gptmobile.data.context.RequestMeasurement
import dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint
import dev.chungjungsoo.gptmobile.data.context.TokenMeasurementKind
import dev.chungjungsoo.gptmobile.data.network.HttpAttemptTrace
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ProviderTransportCaptureOwnershipTest {
    private val owner = "provider-transport-capture-test"

    @Before fun reset() {
        AppLogRecorder.setPrivateSession(owner, false)
        AppLogRecorder.setEnabled(false)
    }

    @After fun release() {
        AppLogRecorder.setPrivateSession(owner, false)
        AppLogRecorder.setEnabled(false)
    }

    @Test fun delayedPhysicalBoundariesCannotEnterTheCaptureAfterTrackingRestarts() {
        val untracked = trace("untracked")
        AppLogRecorder.setEnabled(true)
        val original = trace("original")
        AppLogRecorder.setEnabled(false)
        AppLogRecorder.setEnabled(true)
        for (old in listOf(untracked, original)) {
            old.mark(RunDiagnosticKind.HTTP_CALL_START)
            old.mark(RunDiagnosticKind.RESPONSE_HEADERS)
        }
        assertTrue(pending().isEmpty())
        val current = trace("current")
        current.mark(RunDiagnosticKind.HTTP_CALL_START)
        current.mark(RunDiagnosticKind.REQUEST_BODY_END)
        current.mark(RunDiagnosticKind.RESPONSE_HEADERS)
        val records = pending()
        assertEquals(3, records.size)
        assertTrue(records.all { "physicalAttemptId=current" in it.message && "inferenceSuccess=unverified" in it.message })
    }

    @Test fun physicalCallbacksArmedBeforeOrDuringPrivacyCannotPublishAfterPrivacyEnds() {
        AppLogRecorder.setEnabled(true)
        val original = trace("before-private")
        AppLogRecorder.setPrivateSession(owner, true)
        val inside = trace("inside-private")
        AppLogRecorder.setPrivateSession(owner, false)
        for (old in listOf(original, inside)) old.mark(RunDiagnosticKind.HTTP_CALL_START)
        assertTrue(pending().isEmpty())
        trace("after-private").mark(RunDiagnosticKind.HTTP_CALL_START)
        assertEquals(1, pending().size)
        assertTrue("physicalAttemptId=after-private" in pending().single().message)
    }

    @Test fun terminalCallbacksRetainTheOriginalCaptureAuthorityAndOnlyReportTransportCompletion() {
        val untracked = trace("untracked-terminal")
        AppLogRecorder.setEnabled(true)
        val previous = trace("previous-terminal")
        AppLogRecorder.setPrivateSession(owner, true)
        val inside = trace("private-terminal")
        AppLogRecorder.setPrivateSession(owner, false)
        for (old in listOf(untracked, previous, inside)) old.completed(false)
        assertTrue(terminals().isEmpty())
        val current = trace("current-terminal")
        current.mark(RunDiagnosticKind.REQUEST_BODY_END, 42)
        current.completed(true)
        current.completed(false)
        val event = terminals().single()
        assertEquals(JsonPrimitive("current-terminal"), event.fields["physicalAttemptId"])
        assertEquals(JsonPrimitive(42L), event.fields["http_request_body_bytes"])
        assertEquals(JsonPrimitive("COMPLETED"), event.fields["transport_outcome"])
        assertEquals(JsonPrimitive("NOT_MEASURED"), event.fields["inference_success"])
    }

    private fun trace(id: String): HttpAttemptTrace {
        val runtime = RuntimeFingerprint("connection", "route", "credential", "model", "model", "epoch", "template", "allocation")
        val receipt = RequestAdmission.prepare("payload", "primary", CapacitySnapshot(runtime, 10_000), RequestMeasurement(1, 1, TokenMeasurementKind.UTF8_ESTIMATE), 1, "permissions").receipt
        val context = RequestDispatchContext(emptySet(), runId = "run", invocationId = "invocation")
        context.receipts += receipt.copy(physicalAttemptId = id)
        context.armHttp()
        return requireNotNull(context.takeHttpTrace())
    }

    @Suppress("UNCHECKED_CAST")
    private fun allPending(): List<AppLogEntry> {
        val queue = AppLogRecorder.javaClass.getDeclaredField("queue").apply { isAccessible = true }.get(AppLogRecorder) as BoundedDiagnosticPendingQueue<Pair<Long, AppLogEntry>>
        return queue.snapshot().map { it.second }
    }

    private fun pending(): List<AppLogEntry> = allPending().filter { it.message.startsWith("PROVIDER_TRANSPORT_RECEIPT") }

    private fun terminals(): List<StructuredDiagnosticEvent> = allPending().mapNotNull { parseStructuredDiagnosticEvent(it.message) }.filter { it.name == "PROVIDER_TRANSPORT_TERMINAL" }
}
