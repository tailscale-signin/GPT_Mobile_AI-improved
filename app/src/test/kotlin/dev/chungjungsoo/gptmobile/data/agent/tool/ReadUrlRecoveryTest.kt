package dev.chungjungsoo.gptmobile.data.agent.tool

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadUrlRecoveryTest {
    @Test fun populatedPageLimitDoesNotBreakFreshWebReads() {
        for (limit in listOf(1, 8, 100)) {
            assertNull(ReadUrlRecovery.documentRefusal(null, false, 1, limit, 0, null))
        }
        assertEquals("INVALID_ARGUMENTS", ReadUrlRecovery.documentRefusal(null, true, 2, 8, 0, null)?.code)
        assertEquals("INVALID_ARGUMENTS", ReadUrlRecovery.documentRefusal("docx", true, 1, 8, 0, null)?.code)
    }

    @Test fun onlyKnownEmptyPlaceholdersAreInertOnAnInitialTextRead() {
        val emptyDigest = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        for (digest in listOf("0".repeat(64), emptyDigest)) {
            assertNull(ReadUrlRecovery.documentRefusal(null, false, 1, 20, 0, digest))
            assertEquals("SOURCE_CHANGED", ReadUrlRecovery.documentRefusal(null, true, 1, 20, 0, digest)?.code)
            assertEquals("SOURCE_CHANGED", ReadUrlRecovery.documentRefusal(null, false, 1, 20, 1, digest)?.code)
            assertEquals("SOURCE_CHANGED", ReadUrlRecovery.documentRefusal(null, false, 2, 20, 0, digest)?.code)
        }
    }

    @Test fun neverDropThePinEvenWhenNextPageStartsAtOffsetZero() {
        val pin = "b".repeat(64)
        for (offset in listOf(0, 9)) {
            for (extract in listOf(false, true)) {
                assertEquals("SOURCE_CHANGED", ReadUrlRecovery.documentRefusal(null, extract, 1, 8, offset, pin)?.code)
                assertEquals("SOURCE_CHANGED", ReadUrlRecovery.documentRefusal(null, extract, 2, 100, offset, pin)?.code)
                assertNull(ReadUrlRecovery.documentRefusal("pdf", extract, 2, 100, offset, pin))
            }
        }
    }

    @Test fun pageFailuresDoNotDisableASiteOrWeakenTheTransportCircuit() {
        val scope = "read_url|host=fixture.test"
        for (code in listOf("SOURCE_CHANGED", "INVALID_ARGUMENTS", "READER_FAILED", "SOURCE_UNAVAILABLE", "SOURCE_PAYMENT_REQUIRED")) {
            assertTrue(ReadUrlRecovery.pageFailure(scope, code))
            assertFalse(ReadUrlRecovery.pageFailure("github|operation=read", code))
        }
        for (code in listOf("TIMEOUT", "DNS_FAILED", "SOURCE_ACCESS_BLOCKED", "RATE_LIMITED", "SOURCE_SERVER_ERROR", null)) {
            assertFalse(ReadUrlRecovery.pageFailure(scope, code))
        }
    }

    @Test fun missingPageReceiptsGuideRecoveryWithoutPermittingReplay() {
        for (status in listOf(404, 405, 410)) {
            val receipt = readUrlFailureReceipt("missing", true, true, "SOURCE_UNAVAILABLE", status)
            assertEquals(JsonPrimitive(true), receipt["requestSent"])
            assertEquals(JsonPrimitive(false), receipt["request_replay_allowed"])
            assertEquals(JsonPrimitive("USE_RETAINED_EVIDENCE_OR_ANOTHER_AUTHORIZED_SOURCE"), receipt["recovery_action"])
            assertFalse(receipt.suppressedPage("missing", "SOURCE_UNAVAILABLE"))
        }
        assertNull(readUrlFailureReceipt("busy", true, true, "RATE_LIMITED", 429)["request_replay_allowed"])
    }

    @Test fun hostPauseRecordsBoundPrecheckWithoutInventingAnHttpRequest() {
        val receipt = readUrlHostPause("four")
        assertTrue(receipt.suppressedPage("four", "SOURCE_UNAVAILABLE"))
        assertFalse(receipt.suppressedPage("other", "SOURCE_UNAVAILABLE"))
        assertFalse(receipt.suppressedPage("four", "RATE_LIMITED"))
        assertEquals(JsonPrimitive(false), receipt["requestSent"])
        assertEquals(JsonPrimitive(false), receipt["retryable"])
        assertEquals(JsonPrimitive("PRECHECK_REJECTED"), receipt["state"])
        assertNull(receipt["httpStatus"])
    }
}
