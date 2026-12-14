package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.agent.LocalMemoryWaitScope
import dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.providerConnectivityWait
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayCapabilityWaitTest {
    private val config = ProviderRequestConfig("https://gateway-wait.example/v1", "secret", profileUid = "p", profileRevision = "revision", providerType = "LLAMA", selectedModel = "model")
    private val now = 1_000L
    private val failure = GatewayCapabilityDiscoveryException("private", SocketTimeoutException("private"))

    @Test fun onlyTypedUnsentTransientAdmissionCanCreateTheOriginalDeadlineWait() = runBlocking<Unit> {
        val owner = LocalMemoryWaitScope("run").also { it.taskDeadlineMillis = 90_000L }
        withContext(owner) {
            val decision = requireNotNull(gatewayCapabilityWait(config, "model", failure, false, false, now))
            assertTrue(decision.mayWait)
            assertEquals("GATEWAY_CAPABILITY_WAIT", decision.retrySource)
            assertEquals(6_000L, decision.retryAt)
            assertEquals(90_000L, decision.gatewayCapabilityCheckpoint?.taskDeadlineMillis)
            assertFalse(decision.scope.contains("secret"))
            assertFalse(decision.scope.contains("gateway-wait.example"))
            assertNull(gatewayCapabilityWait(config, "model", failure, true, false, now))
            assertNull(gatewayCapabilityWait(config, "model", failure, false, true, now))
            assertNull(gatewayCapabilityWait(config.copy(continuationPrefixDigest = "a".repeat(64)), "model", failure, false, false, now))
            assertNull(gatewayCapabilityWait(config.copy(lockedModel = "changed"), "model", failure, false, false, now))
            assertNull(gatewayCapabilityWait(config, "model", IllegalStateException("timeout"), false, false, now))
        }
        assertNull(gatewayCapabilityWait(config, "model", failure, false, false, now))
    }

    @Test fun blankDefaultAndEveryAuxiliaryPurposeStayOutsideInitialWait() = runBlocking<Unit> {
        val owner = LocalMemoryWaitScope("run").also { it.taskDeadlineMillis = 90_000L }
        withContext(owner) {
            assertNull(gatewayCapabilityWait(config.copy(selectedModel = ""), "", failure, false, false, now))
            for (role in listOf("github-progress-summary", "github-final-explanation", "github-output-continuation", "github-visible-output-repair", "reviewer")) {
                assertNull(gatewayCapabilityWait(config.copy(requestRole = role), "model", failure, false, false, now))
            }
            owner.taskDeadlineMillis = now + 5_000L
            assertNull(gatewayCapabilityWait(config, "model", failure, false, false, now))
        }
    }

    @Test fun tlsAuthenticationDecodeAndIsolationNeverAcquireAWaitOrGenericDnsFallback() = runBlocking<Unit> {
        val owner = LocalMemoryWaitScope("run").also { it.taskDeadlineMillis = 90_000L }
        withContext(owner) {
            for (blocked in listOf(
                GatewayCapabilityDiscoveryException("tls", SSLHandshakeException("private")),
                GatewayCapabilityDiscoveryException("authentication", httpStatus = 401),
                GatewayCapabilityDiscoveryException("decode", decodeReason = "MALFORMED_JSON"),
                GatewayCapabilityDiscoveryException("isolation", UnknownHostException(), code = "GATEWAY_ISOLATION_UNAVAILABLE")
            )) {
                assertNull(gatewayCapabilityWait(config, "model", blocked, false, false, now))
            }
            for (cause in listOf(UnknownHostException(), ConnectException(), SocketTimeoutException())) {
                assertNotNull(gatewayCapabilityWait(config, "model", GatewayCapabilityDiscoveryException("typed", cause), false, false, now))
            }
            assertNull(providerConnectivityWait(config, "model", GatewayCapabilityDiscoveryException("typed", UnknownHostException()), false, false, now))
        }
    }

    @Test fun wakeNeverRenewsDeadlineAndChangesRequireFreshEvidence() = runBlocking<Unit> {
        val owner = LocalMemoryWaitScope("run").also { it.taskDeadlineMillis = System.currentTimeMillis() + 90_000L }
        val decision = withContext(owner) { requireNotNull(gatewayCapabilityWait(config, "model", failure, false, false)) }
        val original = requireNotNull(decision.gatewayCapabilityCheckpoint)
        val resume = GatewayCapabilityResumeContext(original)
        owner.taskDeadlineMillis = System.currentTimeMillis() + 1_000_000L
        withContext(owner + resume) {
            assertEquals(original.taskDeadlineMillis, gatewayCapabilityWait(config, "model", failure, false, false)?.gatewayCapabilityCheckpoint?.taskDeadlineMillis)
            assertNull(gatewayCapabilityWait(config.copy(token = "changed"), "model", failure, false, false))
            assertNull(gatewayCapabilityWait(config.copy(profileUid = "changed"), "model", failure, false, false))
        }
        assertThrows(IllegalStateException::class.java) { resume.beforeDispatch(config) }
        resume.observedFresh(config, LocalServiceHealth.networkEpoch)
        resume.beforeDispatch(config)
        assertThrows(IllegalStateException::class.java) { resume.beforeDispatch(config.copy(profileRevision = "changed")) }
        assertThrows(IllegalStateException::class.java) { resume.beforeDispatch(config.copy(selectedModel = "changed")) }
        LocalServiceHealth.networkChanged()
        assertThrows(IllegalStateException::class.java) { resume.beforeDispatch(config) }
        resume.observedFresh(config, LocalServiceHealth.networkEpoch)
        resume.beforeDispatch(config)
        assertThrows(IllegalStateException::class.java) { resume.validate(config, original.taskDeadlineMillis) }
    }
}
