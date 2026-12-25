package dev.chungjungsoo.gptmobile.data.context
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.Serializable
@Serializable data class CapturedProviderAuthority(val profileUid: String, val model: String, val registeredRevision: String, val policyRevision: String, val permissionRevision: String, val routeRevision: String)
class RequestAuthorizationGuard(val authority: CapturedProviderAuthority?) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RequestAuthorizationGuard>
}
