package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JvmCrashCausalEvidenceTest {
    private val session = "a42d2143-4db1-41e7-a480-3e2e7a920dfa"

    @Test fun rootExceptionAndApplicationFramesSurviveWithoutMessagesOrPaths() {
        val root = IllegalStateException("private token secret")
        root.stackTrace = arrayOf(StackTraceElement("dev.chungjungsoo.gptmobile.Worker", "render", "/private/user/source.kt", 33))
        val failure = RuntimeException("private request", root)
        val value = requireNotNull(JvmCrashCausalEvidence.capture(failure, 41, session, 1000))
        assertEquals(JsonPrimitive("java.lang.IllegalStateException"), value["root_exception_type"])
        assertTrue(value.toString().contains("dev.chungjungsoo.gptmobile.Worker#render"))
        assertFalse(value.toString().contains("private"))
        assertFalse(value.toString().contains("source.kt"))
        assertEquals(value, JvmCrashCausalEvidence.validate(value))
        assertNull(JvmCrashCausalEvidence.capture(OutOfMemoryError(), 41, session, 1000))
    }

    @Test fun exitJoinRequiresExactPidSessionAndBoundedCrashTime() {
        val value = JvmCrashCausalEvidence.capture(IllegalArgumentException(), 41, session, 1000)
        val joined = requireNotNull(JvmCrashCausalEvidence.joinExit(value, 41, session, 1500))
        assertEquals(joined, JvmCrashCausalEvidence.validate(joined))
        assertNull(JvmCrashCausalEvidence.joinExit(value, 42, session, 1500))
        assertNull(JvmCrashCausalEvidence.joinExit(value, 41, "old-session", 1500))
        assertNull(JvmCrashCausalEvidence.joinExit(value, 41, session, 999))
        assertNull(JvmCrashCausalEvidence.joinExit(value, 41, session, 61_001))
        assertNull(JvmCrashCausalEvidence.validate(JsonObject(requireNotNull(value) + ("message" to JsonPrimitive("secret")))))
    }

    @Test fun truncatedChainsDoNotPretendToIdentifyTheRootCause() {
        var failure: Throwable = IllegalStateException()
        repeat(12) { failure = RuntimeException(failure) }
        val value = requireNotNull(JvmCrashCausalEvidence.capture(failure, 41, session, 1000))
        assertEquals(JsonPrimitive(false), value["chain_complete"])
        assertNull(value["root_exception_type"])
        assertNotNull(value["deepest_observed_exception_type"])
        assertEquals(value, JvmCrashCausalEvidence.validate(value))
    }
}
