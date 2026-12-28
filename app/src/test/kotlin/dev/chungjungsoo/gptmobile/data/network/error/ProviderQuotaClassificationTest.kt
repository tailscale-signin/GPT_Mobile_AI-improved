package dev.chungjungsoo.gptmobile.data.network.error

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderQuotaClassificationTest {
    @Test fun quotaCodeAndTypeRemainTerminalAfterASuccessfulHttpHandshake() {
        for (status in listOf(200, 429)) {
            for ((code, type) in listOf("insufficient_quota" to null, null to "insufficient_quota")) {
                val failure = ProviderFailure.fromValues(status, code, "Private account details", type)
                assertEquals(status, failure.status)
                assertEquals(ProviderFailureKind.BUDGET, failure.kind)
                assertEquals(ProviderBudgetKind.PROVIDER_QUOTA, failure.budget?.kind)
                assertEquals("insufficient_quota", failure.code)
                assertFalse(failure.retryable)
                assertTrue(failure.message().contains("insufficient API quota"))
                assertEquals(status != 200, failure.message().startsWith("HTTP $status"))
                assertFalse(failure.blockedMessage().contains("HTTP 200"))
                assertFalse(failure.message().contains("Private account details"))
            }
        }
    }

    @Test fun undocumentedMetadataCannotTurnQuotaFailureIntoAGuessedCreditDiagnosis() {
        val metadata = JsonObject(mapOf("limit_source" to JsonPrimitive("private account"), "reason" to JsonPrimitive("private reason")))
        val failure = ProviderFailure.fromValues(200, null, "Private account details", "insufficient_quota", metadata = metadata)
        assertEquals(ProviderFailureKind.BUDGET, failure.kind)
        assertEquals(ProviderBudgetKind.UNKNOWN, failure.budget?.kind)
        assertFalse(failure.retryable)
        assertFalse(requireNotNull(failure.budget).fields().toString().contains("private", ignoreCase = true))
        assertFalse(failure.message().contains("private", ignoreCase = true))
    }
}
