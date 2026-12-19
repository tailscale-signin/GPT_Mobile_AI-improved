package dev.chungjungsoo.gptmobile.data.localruntime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NpuSmokeCheckTest {
    private val key = RuntimeQualificationKey("device", "firmware", "runtime", "libraries", "model", "npu", contextTokens = 1024, samplerIdentity = "default", suiteVersion = 2)
    private val load = EngineLoadReceipt(
        "load", "model", "runtime", "npu", "npu", "engine", workerGenerationId = "worker",
        driverIdentity = "driver", contextTokens = 1024, startedAtElapsedMs = 1, completedAtElapsedMs = 2,
        outcome = "initialized", nativeAcknowledgedFields = setOf("actualBackend")
    )
    private val turn = RuntimeExecutionReceipt(
        runtimeRequestId = "request", nativeGenerationId = "gen", workerGenerationId = "worker", engineInstanceId = "engine",
        adapterInvokedAtElapsedMs = 5, nativeEntered = true, nativeReturned = true, nativeReturnedAtElapsedMs = 9,
        terminalKind = "sdk_done", commandTerminalAcknowledged = true, promptTokens = 5, sampledTokens = 4, engineLoad = load,
        configuration = GenerationConfigReceipt("gen", null, "engine", null, 128, observedAtElapsedMs = 5)
    )
    private val cleanup = RuntimeCleanupReceipt(
        "smoke",
        runtimeRequestId = "request",
        workerGenerationId = "worker",
        engineInstanceId = "engine",
        obligationsObserved = true,
        nativeClosureConfirmed = true,
        conversationClosed = true,
        engineHealthy = true
    )

    private fun verify(
        execution: RuntimeExecutionReceipt? = turn,
        release: RuntimeCleanupReceipt = cleanup,
        identity: RuntimeQualificationKey = key,
        previous: String? = null,
        end: Long = 10,
        completed: Boolean = true,
        chars: Int = 8
    ) = NpuSmokeCheck.confirmedDriver(identity, execution, release, previous, 3, end, completed, chars)

    @Test fun onlyTheBoundCompletedTurnConfirmsAProcessor() {
        assertEquals("driver", verify())
        assertNull(verify(null))
        assertNull(verify(turn.copy(engineLoad = load.copy(actualBackend = null))))
        assertNull(verify(turn.copy(engineLoad = load.copy(actualBackend = "gpu"))))
        assertNull(verify(turn.copy(engineLoad = load.copy(nativeAcknowledgedFields = emptySet()))))
        assertNull(verify(turn.copy(engineLoad = load.copy(driverIdentity = null))))
        assertNull(verify(turn.copy(engineLoad = load.copy(outcome = "failed"))))
        assertNull(verify(turn.copy(engineLoad = load.copy(completedAtElapsedMs = 8))))
        assertNull(verify(identity = key.copy(suiteVersion = 1)))
        assertNull(verify(identity = key.copy(backend = "cpu")))
        assertNull(verify(identity = key.copy(artifactDigest = "updated")))
    }

    @Test fun failedOrStaleSmokeNeverConfirmsAnNpu() {
        assertNull(verify(previous = "request"))
        assertNull(verify(turn.copy(terminalKind = "native_error")))
        assertNull(verify(turn.copy(nativeEntered = false)))
        assertNull(verify(turn.copy(commandTerminalAcknowledged = null)))
        assertNull(verify(turn.copy(sampledTokens = 129)))
        assertNull(verify(release = cleanup.copy(runtimeRequestId = "old")))
        assertNull(verify(release = cleanup.copy(conversationClosed = false)))
        assertNull(verify(release = cleanup.copy(quarantined = true)))
        assertNull(verify(release = cleanup.copy(workerExitConfirmed = true)))
        assertNull(verify(completed = false))
        assertNull(verify(chars = 0))
        assertNull(verify(chars = 17000))
        assertNull(verify(end = 100000))
    }

    @Test fun missingLowOrAlreadyReservedMemoryDefersOptionalInference() {
        val mib = 1024L * 1024
        val memory = LocalSystemMemorySnapshot(512 * mib, 4096 * mib, 128 * mib, false)
        assertTrue(NpuSmokeCheck.hasHeadroom(memory, 384 * mib, 0))
        assertFalse(NpuSmokeCheck.hasHeadroom(null, 0, 0))
        assertFalse(NpuSmokeCheck.hasHeadroom(memory.copy(lowMemory = true), 0, 0))
        assertFalse(NpuSmokeCheck.hasHeadroom(memory, 384 * mib, 1))
        assertFalse(NpuSmokeCheck.hasHeadroom(memory.copy(lowMemoryThresholdBytes = 400 * mib), 0, 0))
        assertFalse(NpuSmokeCheck.hasHeadroom(memory, Long.MAX_VALUE, 0))
    }

    @Test fun changedLibrariesFirmwareOrRuntimeCannotReuseANativePass() {
        val plan = LocalExecutionPlan("id", "model", "runtime", "npu", contextTokens = 1024, tokenizerTemplateIdentity = "model")
        val result = RuntimeQualificationResult(
            key, plan, QualificationStatus.QUALIFIED, listOf("run"), completedRuns = 500, medianDecodeTokensPerSecond = 38.0,
            actualBackendConfirmed = true, qualityEquivalent = true, npuDriverDigest = "1".repeat(64)
        )
        fun evaluate(current: RuntimeQualificationKey, evidence: RuntimeQualificationResult = result) =
            LocalExecutionPlanner().select(LocalExecutionPolicy.AUTO, plan, current, listOf(evidence)).qualification
        assertEquals(QualificationStatus.QUALIFIED, evaluate(key))
        assertEquals(QualificationStatus.NOT_TESTED, evaluate(key.copy(dispatchDigest = "changed")))
        assertEquals(QualificationStatus.NOT_TESTED, evaluate(key.copy(firmwareDigest = "changed")))
        assertEquals(QualificationStatus.NOT_TESTED, evaluate(key.copy(runtimeIdentity = "changed")))
        assertEquals(QualificationStatus.NOT_TESTED, evaluate(key, result.copy(npuDriverDigest = null)))
    }
}
