package dev.chungjungsoo.gptmobile.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SendAttemptTraceTest {
    @Test fun acceptanceLinksAllRunsAndHasOneSubmissionOutcome() {
        val events = mutableListOf<String>()
        val trace = SendAttemptTrace("request-1", events::add)
        trace.accepted(listOf("run-1", "run-2"), 10, 20)
        trace.finish("LATE_FAILURE")
        assertEquals(1, events.count { it.startsWith("SEND_TAPPED") })
        assertEquals(2, events.count { it.startsWith("SEND_DURABLY_ACCEPTED") })
        assertEquals(1, events.count { it.startsWith("SEND_SUBMISSION_OUTCOME") })
        assertTrue(events.all { "requestId=request-1" in it })
        assertTrue(events.last().endsWith("DURABLY_ACCEPTED"))
    }

    @Test fun preflightStagesShareOneAttemptAndStopWhenItFinishes() {
        val events = mutableListOf<String>()
        val trace = SendAttemptTrace("request-3", events::add)
        trace.stage(SendAttemptTrace.Stage.ROUTING)
        trace.stage(SendAttemptTrace.Stage.MODEL_CHECK)
        trace.finish("REASONING_CAPABILITY_TIMEOUT")
        trace.stage(SendAttemptTrace.Stage.READY_TO_SUBMIT)
        val stages = events.filter { it.startsWith("SEND_PREFLIGHT") }
        assertEquals(listOf("ROUTING", "MODEL_CHECK"), stages.map { it.substringAfter("stage=").substringBefore(" ·") })
        assertTrue(stages.all { "requestId=request-3" in it && it.substringAfter("elapsedMs=").toLong() >= 0 })
        assertEquals(1, events.count { it.startsWith("SEND_SUBMISSION_OUTCOME") })
    }

    @Test fun rejectionIsExplicitAndIdempotent() {
        val events = mutableListOf<String>()
        val trace = SendAttemptTrace("request-2", events::add)
        trace.finish("ATTACHMENT_PREPARING")
        trace.finish("PREPARATION_FAILED")
        assertEquals(2, events.size)
        assertTrue(events.last().endsWith("ATTACHMENT_PREPARING"))
    }

    @Test fun queueResumeKeepsOneTapAndMeasuresFromTheOriginalSubmission() {
        var now = 1_000_000L
        val events = mutableListOf<String>()
        val outcomes = mutableListOf<String>()
        val trace = SendAttemptTrace("request-4", events::add, outcomes::add, nowNanos = { now })
        now += 25_000_000
        trace.finish("SESSION_QUEUED")
        now += 600_000_000
        val resumed = trace.queuedContinuation()
        now += 100_000_000
        resumed.stage(SendAttemptTrace.Stage.READY_TO_SUBMIT)
        resumed.accepted(listOf("run-1"), 10, 20)
        resumed.finish("LATE_FAILURE")
        assertEquals(listOf("SESSION_QUEUED"), outcomes)
        assertEquals(1, events.count { it.startsWith("SEND_TAPPED") })
        assertTrue(events.single { it.startsWith("SEND_QUEUE_RESUMED") }.endsWith("elapsedMs=625"))
        assertTrue(events.single { it.startsWith("SEND_PREFLIGHT") }.endsWith("elapsedMs=725"))
        assertTrue(events.last().endsWith("elapsedMs=725 · reason=DURABLY_ACCEPTED"))
        assertTrue(events.all { "requestId=request-4" in it })
    }

    @Test fun queuedContinuationRetainsFrozenVoicePresentationAndRequestIdentity() {
        val trace = SendAttemptTrace("voice-request", record = {}, voiceResponsePolicy = dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy.CONVERSATIONAL)
        trace.finish("SESSION_QUEUED")
        val resumed = trace.queuedContinuation()
        assertEquals("voice-request", resumed.requestId)
        assertEquals(dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy.CONVERSATIONAL, resumed.voiceResponsePolicy)
    }
}
