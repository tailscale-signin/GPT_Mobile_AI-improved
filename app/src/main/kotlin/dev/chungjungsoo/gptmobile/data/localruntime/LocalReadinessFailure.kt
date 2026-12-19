package dev.chungjungsoo.gptmobile.data.localruntime

import dev.chungjungsoo.gptmobile.data.localmodel.LocalModelSelectionException

internal enum class LocalReadinessFailure {
    INSUFFICIENT_MEMORY,
    PENDING_CLEANUP,
    VERIFICATION_REQUIRED,
    UNSUPPORTED_BACKEND,
    INCOMPATIBLE_MODEL,
    MISSING_MODEL,
    MISSING_RUNTIME,
    INITIALIZATION_TIMEOUT,
    UNKNOWN;

    fun userMessage(error: Throwable): String {
        val selection = selectionFailure(error)
        return selection?.takeIf { from(it) == this }?.reason?.guidance
            ?: "Local model readiness failed ($this). Review the selected model and backend in Local AI before retrying."
    }

    companion object {
        fun from(error: Throwable): LocalReadinessFailure {
            val causes = generateSequence(error) { it.cause?.takeUnless { next -> next === it } }.take(8).toList()
            val messages = causes.joinToString("\n") { it.message.orEmpty() }.lowercase()
            val selection = causes.filterIsInstance<LocalModelSelectionException>().firstOrNull()
            return when {
                error.isLocalMemoryAdmissionFailure() -> INSUFFICIENT_MEMORY
                selection?.reason == LocalModelSelectionException.Reason.MISSING_DOWNLOAD -> MISSING_MODEL
                selection?.reason == LocalModelSelectionException.Reason.INCOMPATIBLE_ACCELERATOR -> INCOMPATIBLE_MODEL
                "native_artifact_quarantined" in messages -> VERIFICATION_REQUIRED
                "native_session_quarantined" in messages || "cleanup" in messages && "unconfirmed" in messages -> PENDING_CLEANUP
                "unsupported backend" in messages || "device_unavailable" in messages || "backend_unavailable" in messages -> UNSUPPORTED_BACKEND
                "template" in messages || "incompatible" in messages || "unsupported artifact" in messages -> INCOMPATIBLE_MODEL
                causes.any { it is UnsatisfiedLinkError } || "runtime_unavailable" in messages || "missing runtime" in messages || "does not include a compatible" in messages || "separate geniex" in messages -> MISSING_RUNTIME
                "initialization_timeout" in messages || "load_deadline" in messages -> INITIALIZATION_TIMEOUT
                else -> UNKNOWN
            }
        }

        private fun selectionFailure(error: Throwable): LocalModelSelectionException? =
            generateSequence(error) { it.cause?.takeUnless { next -> next === it } }.take(8).filterIsInstance<LocalModelSelectionException>().firstOrNull()
    }
}
