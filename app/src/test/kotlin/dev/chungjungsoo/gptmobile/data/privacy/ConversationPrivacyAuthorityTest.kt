package dev.chungjungsoo.gptmobile.data.privacy

import kotlin.coroutines.EmptyCoroutineContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationPrivacyAuthorityTest {
    @Test fun unknownAuthorityCannotBeMistakenForAnOrdinaryConversationOrSystemWork() {
        val unknown = ConversationPrivacyContext.unknown(41, "task-1")
        assertTrue(unknown.enabled)
        assertEquals(ConversationPrivacyAuthority.UNKNOWN, unknown.authority)
        assertTrue(runCatching { unknown.requireKnownAuthority() }.exceptionOrNull() is PrivacyAuthorityUnavailable)
        val ordinary = ConversationPrivacyContext(42, false, policyRevision = 7, taskBinding = "task-2")
        ordinary.requireKnownAuthority()
        assertEquals(ConversationPrivacyAuthority.VERIFIED_UNPROTECTED, ordinary.authority)
        assertEquals(7L, ordinary.policyRevision)
        assertEquals("task-2", ordinary.taskBinding)
        ConversationPrivacyContext.system().requireKnownAuthority()
        assertEquals(ConversationPrivacyAuthority.SYSTEM, ConversationPrivacyContext.system().authority)
    }

    @Test fun handledInstallFailureIsContainedAndInvalidatesItsConversationAuthority() {
        val failure = IllegalStateException("synthetic ThreadLocal fault")
        val bridge = ConversationPrivacyBridge(object : ThreadLocal<ConversationPrivacySlot>() {
            override fun get(): ConversationPrivacySlot = throw failure
        })
        val policy = ConversationPrivacyContext(41, false, bridge = bridge)
        assertNull(policy.updateThreadContext(EmptyCoroutineContext))
        assertTrue(bridge.failed)
        assertTrue(runCatching { policy.requireKnownAuthority() }.exceptionOrNull() is PrivacyAuthorityUnavailable)
        policy.restoreThreadContext(EmptyCoroutineContext, null)
        assertNull(bridge.capture())
        // Explicit non-conversation authority is still identifiable without reading the failed slot.
        ConversationPrivacyContext(null, false, bridge = bridge).requireKnownAuthority()
    }

    @Test fun handledRestoreFailureCannotLeaveAnOrdinaryTokenAuthorizingAStaleThread() {
        var fail = false
        val slot = ConversationPrivacySlot()
        val bridge = ConversationPrivacyBridge(object : ThreadLocal<ConversationPrivacySlot>() {
            override fun get(): ConversationPrivacySlot {
                if (fail) error("injected restoration failure")
                return slot
            }
        })
        val policy = ConversationPrivacyContext(41, true, bridge = bridge)
        assertNull(policy.updateThreadContext(EmptyCoroutineContext))
        assertSame(policy, bridge.capture())
        fail = true
        policy.restoreThreadContext(EmptyCoroutineContext, null)
        assertTrue(bridge.failed)
        assertTrue(runCatching { policy.requireKnownAuthority() }.exceptionOrNull() is PrivacyAuthorityUnavailable)
        assertNull(bridge.capture())
    }

    @Test fun fatalHookFailureIsNotReportedAsARecoverableSuccess() {
        val fatal = OutOfMemoryError("synthetic only")
        val bridge = ConversationPrivacyBridge(object : ThreadLocal<ConversationPrivacySlot>() {
            override fun get(): ConversationPrivacySlot = throw fatal
        })
        val policy = ConversationPrivacyContext(41, true, bridge = bridge)
        assertSame(fatal, runCatching { policy.updateThreadContext(EmptyCoroutineContext) }.exceptionOrNull())
        assertTrue(bridge.failed)
        assertTrue(runCatching { policy.requireKnownAuthority() }.exceptionOrNull() is PrivacyAuthorityUnavailable)
    }

    @Test fun successfulRestorationRetainsLogicalIdentityWithoutRemoveAndRecreate() {
        var initialized = 0
        val bridge = ConversationPrivacyBridge(object : ThreadLocal<ConversationPrivacySlot>() {
            override fun initialValue(): ConversationPrivacySlot {
                initialized++
                return ConversationPrivacySlot()
            }
        })
        val protected = ConversationPrivacyContext(41, true, policyRevision = 2, taskBinding = "run-41", bridge = bridge)
        val ordinary = ConversationPrivacyContext(42, false, bridge = bridge)
        repeat(50) {
            assertNull(protected.updateThreadContext(EmptyCoroutineContext))
            assertSame(protected, ordinary.updateThreadContext(EmptyCoroutineContext))
            ordinary.restoreThreadContext(EmptyCoroutineContext, protected)
            assertSame(protected, bridge.capture())
            protected.restoreThreadContext(EmptyCoroutineContext, null)
            assertNull(bridge.capture())
        }
        assertEquals(1, initialized)
        assertFalse(bridge.failed)
    }
}
