package dev.chungjungsoo.gptmobile.data.context

// Host compilation boundary only: the focused capture tests never construct or
// inspect provider authority. Android authority and ownership are CI coverage.
class CapturedProviderAuthority

class RequestAuthorizationGuard(val authority: CapturedProviderAuthority) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<RequestAuthorizationGuard>
}
