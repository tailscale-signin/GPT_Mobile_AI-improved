package dev.chungjungsoo.gptmobile.data.accounting

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ProviderUsagePhase
import dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot
import dev.chungjungsoo.gptmobile.data.context.ProviderTokenCalibration
import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
import dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext
import dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResponseMetadata
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class InvocationTokenCalibrationTest {
    private val runtime = RuntimeFingerprint("profile", "route", "credential", "model", "model", "runtime", "template", "allocation")
    private val payload = """{"model":"model","messages":[{"role":"user","content":"${"source ".repeat(1000)}"}],"max_tokens":4096}"""

    private suspend fun complete(cache: ProviderTokenCalibration, id: String, metadata: GatewayResponseMetadata? = null, phase: ProviderUsagePhase = ProviderUsagePhase.FINAL, retry: Boolean = false, backendAttempts: Int? = null) {
        val estimator = cache.estimator(runtime, "provider-json-v1")
        val receipt = RequestAdmission.prepare(payload, "primary", CapacitySnapshot(runtime, 16_384), estimator.estimate(payload), 4096, "policy").receipt.copy(physicalAttemptId = id)
        val dispatch = RequestDispatchContext(emptySet(), "run", id)
        dispatch.receipts += receipt
        if (retry) dispatch.receipts += receipt.copy(physicalAttemptId = "$id-retry")
        val round = InvocationRoundAccounting(ModelInvocation(id, "run", "turn", "OPENAI", "model", "primary", 2400, 4096), null, dispatch, null, mockk<InvocationDao>(relaxed = true), false, MutableStateFlow(emptyMap()), null, "turn", cache)
        metadata?.let {
            round.observe(ProviderEvent.GatewayMetadataCaptured(it))
            round.observe(ProviderEvent.GatewayMetadataCaptured(GatewayResponseMetadata()))
        }
        round.observe(ProviderEvent.TextDelta("Completed response"))
        round.observe(ProviderEvent.Usage(inputTokens = 1600, outputTokens = 20, phase = phase, retryAttempts = backendAttempts, invocationId = id))
        round.observe(ProviderEvent.Completed)
        round.finish()
    }

    @Test
    fun completedAccountingTrainsOnlyIndependentFinalProviderRequests() = runTest {
        val cache = ProviderTokenCalibration()
        complete(cache, "interim", phase = ProviderUsagePhase.INTERIM)
        complete(cache, "http-retry", retry = true)
        complete(cache, "backend-retry", backendAttempts = 2)
        assertEquals(0, cache.estimator(runtime, "provider-json-v1").estimate(payload).calibration!!.observations)
        complete(cache, "direct")
        complete(cache, "leader", GatewayResponseMetadata(jobId = "new-job", singleflightRole = "leader", transportVerified = true))
        assertEquals(2, cache.estimator(runtime, "provider-json-v1").estimate(payload).calibration!!.observations)
    }

    @Test
    fun repeatedGatewayFollowersAndSavedResultsCannotQualifyCalibration() = runTest {
        val cache = ProviderTokenCalibration()
        repeat(6) { index -> complete(cache, "follower-$index", GatewayResponseMetadata(jobId = "same-backend-job", singleflightRole = "follower", transportVerified = true)) }
        complete(cache, "saved", GatewayResponseMetadata(jobId = "same-backend-job", singleflightRole = "saved_result", transportVerified = true))
        complete(cache, "unknown", GatewayResponseMetadata(jobId = "unknown-job", transportVerified = true))
        assertEquals(0, cache.estimator(runtime, "provider-json-v1").estimate(payload).calibration!!.observations)
    }
}
