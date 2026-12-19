package dev.chungjungsoo.gptmobile.data.privacy

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ThreadContextElement

internal enum class ConversationPrivacyAuthority { VERIFIED_PROTECTED, VERIFIED_UNPROTECTED, UNKNOWN, SYSTEM }

internal class PrivacyAuthorityUnavailable : IllegalStateException("CONVERSATION_PRIVACY_AUTHORITY_UNAVAILABLE: The conversation policy could not be established. No external work was started.")

/** Immutable logical-work authority. Thread-local publication is only the callback bridge. */
internal class ConversationPrivacyContext(
    val chatId: Int?,
    val enabled: Boolean,
    val policyRevision: Long? = null,
    val taskBinding: String? = null,
    val authority: ConversationPrivacyAuthority = when {
        enabled -> ConversationPrivacyAuthority.VERIFIED_PROTECTED
        chatId != null -> ConversationPrivacyAuthority.VERIFIED_UNPROTECTED
        else -> ConversationPrivacyAuthority.SYSTEM
    },
    private val bridge: ConversationPrivacyBridge = sharedBridge
) : AbstractCoroutineContextElement(Key),
    ThreadContextElement<ConversationPrivacyContext?> {
    override fun updateThreadContext(context: CoroutineContext): ConversationPrivacyContext? = bridge.install(this)

    override fun restoreThreadContext(context: CoroutineContext, oldState: ConversationPrivacyContext?) = bridge.restore(oldState)

    /** Called outside thread-context hooks, before masks, tool work and physical transport. */
    fun requireKnownAuthority() {
        if (bridge.failed &&
            authority != ConversationPrivacyAuthority.SYSTEM ||
            authority == ConversationPrivacyAuthority.UNKNOWN ||
            authority == ConversationPrivacyAuthority.SYSTEM &&
            (chatId != null || enabled) ||
            authority == ConversationPrivacyAuthority.VERIFIED_UNPROTECTED &&
            (chatId == null || chatId <= 0 || enabled) ||
            authority == ConversationPrivacyAuthority.VERIFIED_PROTECTED &&
            !enabled ||
            policyRevision?.let { it < 0 } == true
        ) {
            throw PrivacyAuthorityUnavailable()
        }
    }

    companion object Key : CoroutineContext.Key<ConversationPrivacyContext> {
        internal val sharedBridge = ConversationPrivacyBridge()

        // Constructed before coroutine dispatch; failed hooks publish no newly allocated object.
        private val unavailable = ConversationPrivacyContext(null, true, authority = ConversationPrivacyAuthority.UNKNOWN)
        private val system = ConversationPrivacyContext(null, false, authority = ConversationPrivacyAuthority.SYSTEM)

        fun currentOrNull(): ConversationPrivacyContext? = if (sharedBridge.failed) {
            unavailable
        } else {
            sharedBridge.capture().let {
                if (sharedBridge.failed) unavailable else it
            }
        }

        fun capture(): ConversationPrivacyContext? = currentOrNull()

        fun unknown(chatId: Int? = null, taskBinding: String? = null): ConversationPrivacyContext =
            if (chatId == null && taskBinding == null) unavailable else ConversationPrivacyContext(chatId, true, taskBinding = taskBinding, authority = ConversationPrivacyAuthority.UNKNOWN)

        /** Only non-conversation system work may explicitly select this scope. */
        fun system(): ConversationPrivacyContext = system

        /** Callback/executor bridge; never mutates app settings or another conversation. */
        fun <T> withCaptured(captured: ConversationPrivacyContext?, block: () -> T): T {
            captured?.requireKnownAuthority()
            val previous = sharedBridge.install(captured)
            return try {
                if (sharedBridge.failed) throw PrivacyAuthorityUnavailable()
                block()
            } finally {
                sharedBridge.restore(previous)
            }
        }
    }
}

internal class ConversationPrivacySlot(var value: ConversationPrivacyContext? = null)

/** One stable slot per worker avoids ThreadLocal remove/recreate churn on every suspension. */
internal class ConversationPrivacyBridge(
    private val current: ThreadLocal<ConversationPrivacySlot> = object : ThreadLocal<ConversationPrivacySlot>() {
        override fun initialValue() = ConversationPrivacySlot()
    }
) {
    @Volatile var failed = false
        private set

    fun capture(): ConversationPrivacyContext? = guarded { current.get().value }

    fun install(value: ConversationPrivacyContext?): ConversationPrivacyContext? = guarded {
        val slot = current.get()
        val previous = slot.value
        slot.value = value
        previous
    }

    fun restore(value: ConversationPrivacyContext?) {
        guarded { current.get().value = value }
    }

    private inline fun <T> guarded(block: () -> T): T? {
        if (failed) return null
        return try {
            block()
        } catch (failure: Throwable) {
            // Handled hook failures leave all authority from this bridge unusable. No logging,
            // cancellation callbacks or exception construction occurs inside the coroutine hook.
            failed = true
            if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
            null
        }
    }
}
