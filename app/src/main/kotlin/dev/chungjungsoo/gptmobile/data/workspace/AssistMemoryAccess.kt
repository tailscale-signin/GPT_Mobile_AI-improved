package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.TextTokenEstimate
import dev.chungjungsoo.gptmobile.data.rag.FactRecall
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.rag.MemoryEligibility
import dev.chungjungsoo.gptmobile.data.rag.MemoryRecallPolicy
import dev.chungjungsoo.gptmobile.data.rag.VaultFact

/** Keep vault availability distinct from what the selected reply profile can use. */
internal enum class AssistMemoryAccess(val label: String, val detail: String) {
    DISCONNECTED("Disconnected", "Enable Memory, recall and Virtual Assistant access in Memory settings."),
    NO_PROFILE("Choose a profile", "Select a working AI profile and model."),
    ON_DEVICE("Sharing off", "Off-device recall is off. Choose a phone model or review Memory settings."),
    NO_GRANT("Sharing paused", "Review the selected profile’s Memory access."),
    THIS_CHAT("This chat only", "Only details saved in the current chat are available. A new chat starts empty."),
    PHONE("Connected", "Eligible memories stay on this phone."),
    SHARED("Connected", "Phone-only memories are excluded from this profile.");

    val canRecall: Boolean get() = this == PHONE || this == SHARED || this == THIS_CHAT
    val canPreview: Boolean get() = this == PHONE || this == SHARED

    companion object {
        fun resolve(vault: FactVaultSnapshot, selected: Boolean, phone: Boolean, permitted: Boolean): AssistMemoryAccess = when {
            !vault.enabled || !vault.settings.useInAssistant || !vault.settings.recallEnabled -> DISCONNECTED
            !selected -> NO_PROFILE
            !phone && !vault.settings.allowCloudRecall -> ON_DEVICE
            !permitted -> NO_GRANT
            vault.settings.sameChatOnly -> THIS_CHAT
            phone -> PHONE
            else -> SHARED
        }
    }

    /** Read-only simulation of a fresh personal chat, without semantic search or history. */
    suspend fun preview(vault: FactVaultSnapshot, query: String, level: IntelligenceEffort, now: Long): AssistPreview {
        if (!canPreview || query.isBlank()) return AssistPreview()
        val phone = this == PHONE
        val settings = vault.settings.normalized()
        if (resolve(vault, selected = true, phone = phone, permitted = true) != this) return AssistPreview()
        var next: Long? = null
        fun transition(time: Long?) {
            if (time != null && time > now && time < (next ?: Long.MAX_VALUE)) next = time
        }
        val candidates = vault.facts.filter { fact ->
            if (fact.scope != "personal" || fact.awaitingReview || fact.localOnly && !phone) return@filter false
            transition(fact.validFromMillis)
            transition(fact.validUntilMillis)
            if (settings.retentionDays > 0 && fact.source != "manual" && !fact.pinned && fact.savedAtMillis > 0) {
                transition(maxOf(fact.savedAtMillis, fact.lastSeenMillis) + settings.retentionDays * 86_400_000L + 1)
            }
            MemoryEligibility.accepts(fact, settings, 0, 0, phone, phone, now)
        }
        val matches = MemoryRecallPolicy.selectTurn(query, candidates, settings, "", now, emptyMap(), level)
        return AssistPreview(matches, TextTokenEstimate.estimate(FactRecall(matches).prefix()), next)
    }
}

internal data class AssistPreview(val matches: List<VaultFact> = emptyList(), val estimatedTokens: Int = 0, val refreshAt: Long? = null)
