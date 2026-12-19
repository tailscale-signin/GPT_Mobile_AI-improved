package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileSelection
import java.util.Locale

internal data class RetrievalProfileItem(val uid: String, val name: String, val model: String, val enabled: Boolean)

internal data class RetrievalProfileChoice(
    val selection: RetrievalProfileSelection?,
    val label: String,
    val selectable: Boolean = true
)

/** Choices retain opaque identities even when display names collide or change. */
internal fun retrievalProfileChoices(profiles: List<RetrievalProfileItem>, allowNone: Boolean): List<RetrievalProfileChoice> {
    val routes = listOf(
        RetrievalProfileChoice(RetrievalProfileSelection(), "Gateway"),
        RetrievalProfileChoice(RetrievalProfileSelection(RetrievalProfileMode.ACTIVE_CHAT), "Active chat profile"),
        RetrievalProfileChoice(RetrievalProfileSelection(RetrievalProfileMode.DEVICE_LOCAL), "Local Android AI")
    )
    val groups = profiles.groupBy { it.uid }
    val labels = profiles.groupBy { retrievalProfileName(it) }
    val saved = groups.entries.sortedBy { retrievalProfileName(it.value.first()).lowercase(Locale.ROOT) }.map { (uid, matches) ->
        val profile = matches.first()
        val name = retrievalProfileName(profile)
        val matchingIds = labels[name].orEmpty().map { it.uid }.distinct()
        val identityLength = (8..maxOf(8, uid.length)).firstOrNull { length ->
            matchingIds.none { it != uid && it.take(length) == uid.take(length) }
        } ?: uid.length
        val disambiguated = if (matchingIds.size > 1) "$name · ${uid.take(identityLength)}" else name
        val suffix = when {
            uid.isBlank() || matches.size != 1 -> " · Ambiguous profile"
            !profile.enabled -> " · Disabled"
            else -> ""
        }
        RetrievalProfileChoice(
            RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, uid),
            disambiguated + suffix,
            selectable = uid.isNotBlank() && matches.size == 1 && profile.enabled
        )
    }
    return (if (allowNone) listOf(RetrievalProfileChoice(null, "None")) else emptyList()) + routes + saved
}

internal fun retrievalProfileLabel(selection: RetrievalProfileSelection?, choices: List<RetrievalProfileChoice>): String =
    choices.singleOrNull { it.selection == selection }?.label ?: when (selection?.mode) {
        null -> "None"
        RetrievalProfileMode.GATEWAY -> "Gateway"
        RetrievalProfileMode.ACTIVE_CHAT -> "Active chat profile"
        RetrievalProfileMode.DEVICE_LOCAL -> "Local Android AI"
        RetrievalProfileMode.SAVED_PROFILE -> "Saved profile unavailable"
    }

internal fun retrievalProfileIssue(selection: RetrievalProfileSelection?, choices: List<RetrievalProfileChoice>): String? {
    if (selection?.mode != RetrievalProfileMode.SAVED_PROFILE) return null
    val choice = choices.singleOrNull { it.selection == selection }
    return when {
        choice == null -> "The saved profile is missing. Choose a profile to replace it."
        !choice.selectable -> "The saved profile is disabled or ambiguous. Choose an available profile to replace it."
        else -> null
    }
}

private fun retrievalProfileName(profile: RetrievalProfileItem): String =
    listOf(profile.name.trim().ifEmpty { "Unnamed profile" }, profile.model.trim()).filter(String::isNotBlank).joinToString(" · ")
