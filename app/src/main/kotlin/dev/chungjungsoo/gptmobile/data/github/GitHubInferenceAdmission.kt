package dev.chungjungsoo.gptmobile.data.github

/** Re-evaluate the selected destination and the exact role grant before every GitHub helper request.
 * A private server is still off-device. No rejected request can select a different destination. */
internal object GitHubInferenceAdmission {
    enum class Destination { DEVICE, PRIVATE_SERVER, EXTERNAL }

    fun allows(
        destination: Destination,
        localMemory: Boolean,
        cloudAllowed: Boolean,
        enabled: Boolean,
        currentProfile: Boolean,
        permittedRole: Boolean
    ): Boolean {
        if (!enabled || !currentProfile || !permittedRole) return false
        if (localMemory && destination != Destination.DEVICE) return false
        return destination != Destination.EXTERNAL || cloudAllowed
    }

    /** Resolve only the requested role. Removing a read grant cannot silently convert a request to advice. */
    fun <T : Any> permitsRecovery(
        requestedRead: Boolean,
        readEnabled: Boolean,
        onDevice: Boolean,
        adviceConsent: String?,
        readConsent: String?,
        target: T,
        candidates: (Boolean) -> Map<String, T>
    ): Boolean {
        val consent = if (requestedRead) {
            if (!readEnabled) return false
            readConsent
        } else {
            if (!onDevice || readConsent != null) return false
            adviceConsent
        }
        if (consent.isNullOrBlank()) return false
        return candidates(requestedRead)[consent] == target
    }
}
