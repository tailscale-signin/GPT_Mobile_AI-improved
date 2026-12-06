package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary
import dev.chungjungsoo.gptmobile.data.context.PromptTextOrigin
import dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard
import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext
import dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalNativeRequestAdmissionTest {
    @Test fun candidatePlanningNeverSpendsAnAttemptAndRejectedFollowupKeepsEarlierDispatchProvenance() = runBlocking {
        var attempts = 0
        var delivered = 0
        var allowed = true
        val diagnostics = RequestDispatchContext(emptySet())
        val owner = LocalNativeRequestAdmission(RuntimeFingerprint("profile", "local", "local", "model", "model", "runtime", "template", "8192"), 8192, "template", "a".repeat(64), "fallback", "primary") { delivered++ }
        fun envelope(schema: String): LocalNativeRequestAdmission.Envelope {
            val input = "Read current branch status"
            return LocalNativeRequestAdmission.Envelope(
                buildJsonObject {
                    put("system", "Policy")
                    put("input", input + schema)
                }.toString(),
                512, 0, 3000, schema, null,
                emptyList(), listOf(PromptTextOrigin("current_request", input), PromptTextOrigin("tool_schemas", schema)), emptyMap()
            )
        }
        withContext(diagnostics + RequestAuthorizationGuard("current-authority") { check(allowed) { "revoked" } } + PhysicalAttemptBoundary { attempts++ }) {
            val tooLarge = envelope("schema".repeat(4000))
            val small = envelope("bounded schema")
            assertTrue(runCatching { owner.admit(tooLarge, false, dispatch = false) }.exceptionOrNull() is RequestCapacityException)
            owner.admit(small, false, dispatch = false)
            assertEquals(0, attempts)
            assertEquals(0, delivered)
            assertTrue(diagnostics.receipts.isEmpty())
            owner.admit(small, false, dispatch = true)
            assertEquals(1, attempts)
            assertEquals(1, delivered)
            assertEquals("current-authority", diagnostics.receipts.single().permissionRevision)
            assertTrue(runCatching { owner.admit(tooLarge, true, dispatch = false) }.exceptionOrNull() is RequestCapacityException)
            assertEquals(1, attempts)
            assertEquals(listOf(1L, 2L), diagnostics.rejectedRequestReceipts.map { it.physicalRound })
            assertFalse(diagnostics.rejectedRequestReceipts.first().earlierRoundDispatched)
            assertTrue(diagnostics.rejectedRequestReceipts.last().earlierRoundDispatched)
            assertTrue(diagnostics.rejectedRequestReceipts.all { !it.dispatched })
            allowed = false
            assertEquals("revoked", runCatching { owner.admit(small, true, dispatch = true) }.exceptionOrNull()?.message)
            assertEquals(1, attempts)
        }
    }
}
