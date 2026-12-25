package dev.chungjungsoo.gptmobile.data.localruntime

/** Only physical, request-correlated evidence can attribute a bounded comparison turn to the NPU. */
internal object NpuSmokeCheck {
    const val DEADLINE_MS = 90_000L
    const val MAX_OUTPUT_TOKENS = 128
    const val MAX_CHARACTERS = 16_384

    /** The full model allocation is independently admitted by PlannedLocalRuntime. */
    fun hasHeadroom(memory: LocalSystemMemorySnapshot?, reserve: Long, javaReserved: Long): Boolean {
        if (memory == null || memory.lowMemory || memory.lowMemoryThresholdBytes < 0) return false
        val available = unreservedLocalMemoryBytes(memory.availableBytes, javaReserved)
        return !LocalMemoryBudget(128L * 1024 * 1024, maxOf(reserve, memory.lowMemoryThresholdBytes), available).hasShortfall
    }

    fun confirmedDriver(
        key: RuntimeQualificationKey,
        execution: RuntimeExecutionReceipt?,
        cleanup: RuntimeCleanupReceipt,
        previousRequest: String?,
        started: Long,
        finished: Long,
        completed: Boolean,
        outputCharacters: Int
    ): String? {
        if (!completed || outputCharacters !in 1..MAX_CHARACTERS || started < 0 || finished < started || finished - started > DEADLINE_MS) return null
        if (key.backend != "npu" || key.suiteVersion < 2 || key.dispatchDigest.isBlank()) return null
        val turn = execution ?: return null
        val load = turn.engineLoad ?: return null
        if (load.outcome != "initialized" || load.completedAtElapsedMs?.let { it in load.startedAtElapsedMs..started } != true) return null
        if (load.actualBackend != "npu" || load.requestedBackend != "npu" || load.nativeAcknowledgedFields.none { it == "backend" || it == "actualBackend" }) return null
        if (load.artifactDigest != key.artifactDigest || load.runtimeRevision != key.runtimeIdentity || load.contextTokens != key.contextTokens) return null
        if (turn.runtimeRequestId.isNullOrBlank() || previousRequest == turn.runtimeRequestId || turn.workerGenerationId.isNullOrBlank() || turn.engineInstanceId.isNullOrBlank()) return null
        if (turn.workerGenerationId != load.workerGenerationId || turn.engineInstanceId != load.engineInstanceId) return null
        val configuration = turn.configuration ?: return null
        val outputCap = configuration.requestedOutputTokens ?: return null
        if (outputCap !in 1..MAX_OUTPUT_TOKENS) return null
        if (turn.nativeGenerationId.isNullOrBlank() || configuration.generationId != turn.nativeGenerationId || configuration.engineInstanceId != turn.engineInstanceId) return null
        if (turn.nativeEntered != true || turn.nativeReturned != true || turn.commandTerminalAcknowledged != true || turn.terminalKind !in setOf("eos", "sdk_done")) return null
        if (turn.cancellationOrigin != null || turn.deadlineKind != null || (turn.promptTokens ?: 0) <= 0 || (turn.sampledTokens ?: 0) !in 1L..outputCap.toLong()) return null
        val invoked = turn.adapterInvokedAtElapsedMs ?: return null
        val returned = turn.nativeReturnedAtElapsedMs ?: return null
        if (invoked !in started..finished || returned !in invoked..finished) return null
        if (turn.runtimeRequestId != cleanup.runtimeRequestId || turn.workerGenerationId != cleanup.workerGenerationId || turn.engineInstanceId != cleanup.engineInstanceId || turn.physicalAttemptId != cleanup.physicalAttemptId) return null
        if (!cleanup.safeForSuccessor || cleanup.nativeClosureConfirmed != true || cleanup.conversationClosed != true || cleanup.cancellationRequested || cleanup.terminationRequested || cleanup.workerExitConfirmed == true) return null
        return load.driverIdentity?.trim()?.takeIf { it.isNotEmpty() && it.lowercase() !in setOf("unknown", "unavailable", "unreported") }
    }
}
