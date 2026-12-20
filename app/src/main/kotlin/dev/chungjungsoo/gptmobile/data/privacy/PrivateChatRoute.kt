package dev.chungjungsoo.gptmobile.data.privacy

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** No prompt enters this probe. A missing result selects local masking, never plaintext. */
internal suspend fun privateChatRoute(verifier: PrivacyProviderVerifier, profile: PlatformV2): VerifiedPrivateRoute? {
    val checked = try {
        withTimeoutOrNull(5_000L) { verifier.verify(profile) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    currentCoroutineContext().ensureActive()
    if (checked == null || !checked.decision.eligible) return null
    return checked.route?.takeIf { it.kind == profile.compatibleType }
}
