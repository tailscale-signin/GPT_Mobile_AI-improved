package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMemoryWaitDiagnosticsTest {
    @Test fun localWaitRefusalKeepsItsClosedReasonAndActualPersistenceState() {
        val details = Json.parseToJsonElement("""{"memory_wait_no_wait_reason":"RESEARCH_MEMORY_CHECKPOINT_REQUIRED","memory_wait_scheduler_state":"NOT_SCHEDULED","memory_wait_persisted":false,"message":"private text"}""").jsonObject
        assertEquals(
            mapOf("memory_wait_no_wait_reason" to "RESEARCH_MEMORY_CHECKPOINT_REQUIRED", "memory_wait_scheduler_state" to "NOT_SCHEDULED", "memory_wait_persisted" to false),
            localMemoryWaitDiagnosticFields(details)
        )
    }

    @Test fun invalidOrStringlyTypedValuesCannotBecomeTerminalEvidence() {
        for (payload in listOf(
            """{"memory_wait_no_wait_reason":"private text","memory_wait_scheduler_state":"private text","memory_wait_persisted":"false"}""",
            """{"memory_wait_no_wait_reason":false,"memory_wait_scheduler_state":{},"memory_wait_persisted":1}""",
            """{"memory_wait_persisted":null}"""
        )) {
            assertTrue(localMemoryWaitDiagnosticFields(Json.parseToJsonElement(payload).jsonObject).isEmpty())
        }
        assertTrue(localMemoryWaitDiagnosticFields(null).isEmpty())
    }

    @Test fun uncertainPersistenceDoesNotInventFalseOrAnEnqueuedWake() {
        val details = Json.parseToJsonElement("""{"memory_wait_no_wait_reason":"PERSISTENCE_OUTCOME_UNKNOWN","memory_wait_scheduler_state":"PENDING_RECONCILIATION"}""").jsonObject
        val fields = localMemoryWaitDiagnosticFields(details)
        assertEquals("PERSISTENCE_OUTCOME_UNKNOWN", fields["memory_wait_no_wait_reason"])
        assertEquals("PENDING_RECONCILIATION", fields["memory_wait_scheduler_state"])
        assertTrue("memory_wait_persisted" !in fields)
    }
}
