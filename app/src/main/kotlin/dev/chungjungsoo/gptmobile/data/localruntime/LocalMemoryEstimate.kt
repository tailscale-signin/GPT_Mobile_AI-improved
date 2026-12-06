package dev.chungjungsoo.gptmobile.data.localruntime

private const val MIB = 1024L * 1024L
private const val DEFAULT_MEMORY_RESERVE_MB = 768L

internal data class LocalMemoryEstimate(
    val requiredBytes: Long,
    val reserveBytes: Long,
    val availableBytes: Long?,
    val contextTokens: Int,
    val method: String = "conservative_unmeasured",
    val components: Map<String, Long> = emptyMap(),
    val requestedContextTokens: Int = contextTokens,
    val planIdentity: String? = null,
    val systemMemory: LocalSystemMemorySnapshot? = null,
    val memoryPlan: MemoryPlanReceipt? = null,
    val selectedBackend: String? = memoryPlan?.selectedBackend,
    val javaReservedBytes: Long = 0
) {
    val effectiveAvailableBytes: Long? get() = unreservedLocalMemoryBytes(availableBytes, javaReservedBytes)
    val budget: LocalMemoryBudget get() = LocalMemoryBudget(requiredBytes, reserveBytes, effectiveAvailableBytes)

    fun receipt(
        stage: String,
        accepted: Boolean,
        existingEngineResident: Boolean = false
    ) = LocalAdmissionReceipt(
        stage = stage,
        accepted = accepted,
        requiredBytes = requiredBytes,
        reserveBytes = reserveBytes,
        availableBytes = availableBytes,
        shortfallBytes = budget.shortfallBytes,
        contextTokens = contextTokens,
        method = method,
        existingEngineResident = existingEngineResident,
        // Keep the admission decision anchored to the measurements that produced it.
        observedAtMillis = memoryPlan?.observedAtMillis ?: systemMemory?.observedAtMillis ?: System.currentTimeMillis(),
        components = components,
        requestedContextTokens = requestedContextTokens,
        planIdentity = planIdentity,
        systemMemory = systemMemory,
        memoryPlan = memoryPlan?.copy(
            availableBytes = availableBytes,
            javaReservedBytes = javaReservedBytes,
            effectiveAvailableBytes = effectiveAvailableBytes
        ),
        selectedBackend = selectedBackend,
        javaReservedBytes = javaReservedBytes,
        effectiveAvailableBytes = effectiveAvailableBytes
    )

    fun rejection(
        detail: String,
        stage: String = "load",
        nativeLoadAttempted: Boolean = false
    ): LocalMemoryAdmissionException {
        val configuredReserveMb = reserveBytes / MIB
        fun mib(bytes: Long) = "${bytes / MIB + if (bytes % MIB == 0L) 0 else 1} MiB"
        val summary = "Selected backend: ${selectedBackend ?: method}. " +
            "Model: ${components["weights"]?.let(::mib) ?: "included in estimate"}; " +
            "allocation: ${mib(requiredBytes)}; reserve: ${mib(reserveBytes)}; " +
            "available for this request: ${effectiveAvailableBytes?.let(::mib) ?: "unknown"}; " +
            "observed available: ${availableBytes?.let(::mib) ?: "unknown"}; " +
            "reserved for Java work: ${mib(javaReservedBytes)}; " +
            "shortfall: ${budget.shortfallBytes?.let(::mib) ?: "unknown"}. "
        val recommendedFits = budget.fitsWithReserve(DEFAULT_MEMORY_RESERVE_MB * MIB)
        val recovery =
            if (configuredReserveMb > DEFAULT_MEMORY_RESERVE_MB && recommendedFits) {
                "The configured Memory reserve is $configuredReserveMb MB. The current estimate fits " +
                    "with the app's recommended 768 MB default. In Local Models → Settings → Memory, tap " +
                    "'Use recommended 768 MB' and retry. This changes the reserve, not the model's context."
            } else {
                "Free device memory, release idle models, or choose a smaller compatible export. " +
                    "Use Auto context for a resizable GGUF model. Fixed-context exports require a compatible smaller export."
            }
        val verification =
            if (nativeLoadAttempted) {
                "The engine was already loaded, but this request was blocked before generation."
            } else {
                "The native engine was not loaded, so runtime compatibility is still unverified."
            }
        return LocalMemoryAdmissionException(
            "MEMORY_ADMISSION_REJECTED · stage=$stage · requiredBytes=$requiredBytes · reserveBytes=$reserveBytes · " +
                "availableBytes=${availableBytes ?: "unknown"} · javaReservedBytes=$javaReservedBytes · " +
                "effectiveAvailableBytes=${effectiveAvailableBytes ?: "unknown"} · totalBudgetBytes=${budget.totalBytes} · " +
                "shortfallBytes=${budget.shortfallBytes ?: "unknown"} · recommendedReserveFits=$recommendedFits · " +
                "contextTokens=$contextTokens · estimate=$method · nativeLoadAttempted=$nativeLoadAttempted. " +
                "$summary$detail $recovery $verification",
            receipt(stage, accepted = false, existingEngineResident = nativeLoadAttempted),
            estimate = this
        )
    }
}

internal class LocalMemoryAdmissionException(
    message: String,
    val receipt: LocalAdmissionReceipt? = null,
    val estimate: LocalMemoryEstimate? = null
) : IllegalStateException(message)

/** Isolated-process transports may wrap the original preflight exception. */
internal fun Throwable.isLocalMemoryAdmissionFailure(): Boolean =
    generateSequence(this) { it.cause }
        .take(8)
        .any { it is LocalMemoryAdmissionException || "MEMORY_ADMISSION_REJECTED" in it.message.orEmpty() }
