package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.data.privacy.PrivateWorkflowPolicy

/** Selection belongs to the new conversation, independently of its composer and accepted turns. */
data class StartupChatSelection(
    val mode: NewChatType = NewChatType.SINGLE,
    val profileUids: List<String> = emptyList(),
    val ready: Boolean = false,
    val notice: String? = null,
    val updating: Boolean = false,
    val privacySelected: Boolean = false
)

internal object StartupChatSelectionPolicy {
    fun restore(
        availableProfileUids: List<String>,
        lastProfileUids: List<String>,
        restoredMode: String?,
        restoredProfileUids: List<String>?,
        privateShortcut: Boolean = false,
        restoredPrivate: Boolean? = null,
        persistedPrivate: Boolean? = null
    ): StartupChatSelection {
        // A fresh chat always starts in Single. A recreated destination retains the user's choice.
        val mode = NewChatType.entries.firstOrNull { it.name == restoredMode } ?: NewChatType.SINGLE
        val selected = restoredProfileUids ?: listOfNotNull(lastProfileUids.firstOrNull() ?: availableProfileUids.firstOrNull())
        // The stored lock wins over a stale Bundle. A pending upgrade must never become ordinary.
        val privateChat = persistedPrivate == true || (restoredPrivate ?: persistedPrivate ?: privateShortcut)
        return StartupChatSelection(mode, normalize(mode, selected), ready = true, privacySelected = privateChat)
    }

    /** An unsupported chat type can switch Privacy Mode off, never on. A saved lock always wins. */
    fun choosePrivacy(current: StartupChatSelection, enabled: Boolean, savedLock: Boolean): StartupChatSelection =
        if (enabled && !savedLock && !current.privacySelected && !PrivateWorkflowPolicy.available(current.mode)) {
            current
        } else {
            current.copy(privacySelected = enabled || savedLock, notice = null)
        }

    fun canTogglePrivacy(selection: StartupChatSelection): Boolean = selection.privacySelected || PrivateWorkflowPolicy.available(selection.mode)

    /** Changing the chat type never drops protection silently. The user turns it off or picks a covered type. */
    fun privateWorkflowBlocker(mode: NewChatType): String? =
        if (PrivateWorkflowPolicy.available(mode)) null else PrivateWorkflowPolicy.UNAVAILABLE + " Turn it off to continue."

    fun chooseMode(current: StartupChatSelection, mode: NewChatType): StartupChatSelection =
        current.copy(mode = mode, profileUids = normalize(mode, current.profileUids), notice = null)

    fun chooseProfile(current: StartupChatSelection, uid: String): StartupChatSelection {
        val selected = if (current.mode == NewChatType.SINGLE || current.mode == NewChatType.GITHUB) {
            listOf(uid)
        } else if (uid in current.profileUids) {
            current.profileUids - uid
        } else {
            current.profileUids + uid
        }
        return current.copy(profileUids = selected, notice = null)
    }

    fun removeUnavailable(current: StartupChatSelection, enabledProfileUids: Set<String>): StartupChatSelection =
        current.copy(profileUids = current.profileUids.filter { it in enabledProfileUids }, notice = null)

    fun blocker(
        selection: StartupChatSelection,
        enabledProfileUids: Set<String>,
        availableModes: Set<NewChatType>,
        hasGitHubWorkspace: Boolean,
        researchBlocker: (String) -> String? = { null }
    ): String? = when {
        !selection.ready -> "Loading your AI profiles…"
        selection.privacySelected && privateWorkflowBlocker(selection.mode) != null -> privateWorkflowBlocker(selection.mode)
        selection.mode !in availableModes -> "This chat mode is unavailable. Enable its plugin or choose another mode."
        selection.profileUids.any { it !in enabledProfileUids } -> "The selected AI profile is unavailable. Choose another profile to continue."
        !selection.mode.isCountValid(selection.profileUids.size) -> when (selection.mode) {
            NewChatType.SINGLE, NewChatType.GITHUB -> "Choose an AI profile to continue."
            NewChatType.RESEARCH -> "Choose at least one AI profile."
            NewChatType.MULTI_CHAT, NewChatType.COMBINED -> "Choose at least two AI profiles."
        }
        selection.mode == NewChatType.GITHUB && !hasGitHubWorkspace -> "Choose a repository and branch."
        selection.mode == NewChatType.RESEARCH -> selection.profileUids.firstNotNullOfOrNull(researchBlocker)
        else -> null
    }

    /** Pending and inconclusive retention checks do not affect the local send decision. */
    fun canSubmit(selection: StartupChatSelection, blocker: String?): Boolean = selection.ready && !selection.updating && blocker == null

    fun canEdit(ready: Boolean, acceptedFirstTurn: Boolean, preparing: Boolean, generating: Boolean, updating: Boolean): Boolean =
        ready && !acceptedFirstTurn && !preparing && !generating && !updating

    private fun normalize(mode: NewChatType, uids: List<String>): List<String> =
        uids.filter(String::isNotBlank).distinct().let { if (mode == NewChatType.SINGLE || mode == NewChatType.GITHUB) it.take(1) else it }
}
