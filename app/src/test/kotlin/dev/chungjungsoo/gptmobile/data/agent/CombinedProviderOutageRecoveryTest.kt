package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedProviderOutageRecoveryTest {
    @Test fun billingAndTransportDenialsMayElectAnotherAcceptedWriter() {
        for (code in listOf("BILLING_UNAVAILABLE", "SOURCE_PAYMENT_REQUIRED", "TLS_FAILURE", "PROVIDER_UNAVAILABLE")) {
            assertTrue(code, CombinedRecoveryFailure.from(ProviderEvent.Failed("Saved writer failed", errorCode = code)).rotateWriter)
        }
    }

    @Test fun reconcilableJobsAndRevokedAuthorityNeverAuthorizeAnotherWriter() {
        val failure = CombinedRecoveryFailure.from(
            ProviderEvent.Failed("Unknown remote outcome", errorCode = "PROVIDER_UNAVAILABLE", failureDetails = buildJsonObject { put("requires_reconciliation", true) })
        )
        assertFalse(failure.rotateWriter)
        assertEquals("RECONCILIATION_REQUIRED", failure.remoteJobStatus)
        for (code in listOf("QUEUE_JOB_PENDING", "DISPATCH_POLICY_CHANGED", "AUTHENTICATION_REJECTED", "COMBINED_SUCCESSOR_TRANSFER_DENIED", "CLIENT_CANCELLED")) {
            assertFalse(code, CombinedRecoveryFailure.fromCode(code).rotateWriter)
        }
    }
}
