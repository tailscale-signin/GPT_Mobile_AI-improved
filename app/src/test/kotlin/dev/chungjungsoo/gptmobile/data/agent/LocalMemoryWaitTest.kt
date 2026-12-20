package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.CapturedProviderAuthority
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkDeferred
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMemoryWaitTest {
    private val authority = CapturedProviderAuthority("profile", "model", "registered", "policy", "permission", "route")
    private val checkpoint = LocalMemoryWaitCheckpoint("tool_replay", 32, 16, 8, authority, taskDeadlineMillis = 200, createdAtMillis = 100)

    @Test fun deadlineAttemptsAndRequiredCapacityAreNeverRenewedByValidation() {
        assertTrue(checkpoint.valid(199))
        assertFalse(checkpoint.valid(200))
        assertFalse(checkpoint.copy(taskDeadlineMillis = 99).valid(98))
        assertFalse(checkpoint.copy(estimatedAllocationBytes = 0).valid(101))
        assertFalse(checkpoint.copy(requiredHeadroomBytes = 0).valid(101))
        assertFalse(checkpoint.copy(attempts = 9).valid(101))
        assertFalse(checkpoint.copy(observedHeadroomBytes = -1).valid(101))
        val encoded = Json.encodeToString(checkpoint)
        assertEquals(checkpoint, Json.decodeFromString<LocalMemoryWaitCheckpoint>(encoded))
        assertFalse(encoded.contains("providerLimit"))
    }

    @Test fun inputHashStreamsTheExactMessageEncodingAndIgnoresOnlyUiRevisionSelection() {
        val original = MessageV2(id = 1, chatId = 2, content = "Saved input π".repeat(1000), platformType = null)
        val codec = Json { encodeDefaults = true }
        val expected = MessageDigest.getInstance("SHA-256").digest((codec.encodeToString(original.copy(activeRevisionIndex = -1)) + "\u0000").toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals(expected, memoryWaitInputDigest(listOf(original)))
        assertEquals(expected, memoryWaitInputDigest(listOf(original.copy(activeRevisionIndex = 3))))
        assertFalse(expected == memoryWaitInputDigest(listOf(original.copy(content = "Changed task"))))
    }

    @Test fun streamingClaimMatchesTheParkedOrderAndRejectsMissingOrSubstitutedInputs() = runBlocking {
        val inputs = (1..4).map { MessageV2(id = it, chatId = 2, content = "Input $it π".repeat(1024), platformType = null) }
        val order = inputs.map { it.id }
        val digest = memoryWaitInputDigest(inputs)
        assertEquals(digest, memoryWaitInputDigest(order) { id -> inputs[id - 1] })
        assertFalse(digest == memoryWaitInputDigest(order.reversed()) { id -> inputs[id - 1] })
        assertNull(memoryWaitInputDigest(order) { id -> inputs[id - 1].takeUnless { id == 3 } })
        assertNull(memoryWaitInputDigest(order) { inputs.first() })
    }

    @Test fun outputDigestIsCanonicalAndWrappedDeferralKeepsTheOriginalResourceCause() {
        val value = buildJsonObject {
            put("state", "TOOL_RESULTS_READY")
            put("retained", "π source")
        }
        val expected = MessageDigest.getInstance("SHA-256").digest(value.toString().toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals(expected, memoryOutputDigest(value))
        val original = JavaHeapWorkDeferred(operation = "tool_replay", requiredHeadroomBytes = 32, estimatedAllocationBytes = 16, observedHeadroomBytes = 8)
        assertSame(original, memoryDeferred(IllegalStateException("wrapped", original)))
        assertEquals("tool_replay", memoryDeferred(original)?.operation)
    }
}
