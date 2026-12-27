package dev.chungjungsoo.gptmobile.data.backup

import kotlinx.serialization.Serializable

@Serializable
enum class CompleteBackupSection {
    SETTINGS,
    CONVERSATIONS,
    PLATFORMS,
    TOOLS,
    CREDENTIALS,
    GITHUB_WORKSPACE,
    MEMORY,
    LOCAL_MODELS,
    ATTACHMENTS,
    AGENT_HISTORY,
    STATISTICS,
    AMAZON_DATA,
    HEALTH_DATA,
    RESEARCH_ARCHIVE,
    CHAT_RESEARCH,
    RESEARCH_APPRAISALS,
    STUDIO_IMAGES,
    STUDIO_MODELS,
    REPLY_HIGHLIGHTS
}

/** Presentation groups retain the original archive sections and saved partial selections. */
enum class CompleteBackupGroup(val title: String, val description: String, val sections: Set<CompleteBackupSection>) {
    AI_PLATFORMS(
        "AI platforms",
        "Profiles, credentials and provider settings.",
        setOf(CompleteBackupSection.PLATFORMS, CompleteBackupSection.CREDENTIALS, CompleteBackupSection.LOCAL_MODELS)
    ),
    CONVERSATIONS(
        "Conversations",
        "Chats, favourites, history, statistics and shopping data. Encrypted backups can also include Studio results and highlights.",
        setOf(CompleteBackupSection.CONVERSATIONS, CompleteBackupSection.ATTACHMENTS, CompleteBackupSection.AGENT_HISTORY, CompleteBackupSection.STATISTICS, CompleteBackupSection.AMAZON_DATA) + CompleteBackupSelection.MEDIA
    ),
    SETTINGS_AND_TOOLS(
        "Settings & tools",
        "Themes, preferences, GitHub workspaces, plugins and MCP connections.",
        setOf(CompleteBackupSection.SETTINGS, CompleteBackupSection.TOOLS, CompleteBackupSection.GITHUB_WORKSPACE)
    ),
    RESEARCH(
        "Research evidence",
        "Archive, chat evidence and article appraisals. Requires encryption.",
        setOf(CompleteBackupSection.RESEARCH_ARCHIVE, CompleteBackupSection.CHAT_RESEARCH, CompleteBackupSection.RESEARCH_APPRAISALS)
    ),
    HEALTH_DATA(
        "Personal data",
        "Saved memory and imported health history. Requires encryption.",
        setOf(CompleteBackupSection.MEMORY, CompleteBackupSection.HEALTH_DATA)
    )
}

@Serializable
data class CompleteBackupSelection(
    val sections: Set<CompleteBackupSection> = DEFAULT_SECTIONS
) {
    val requiresEncryption: Boolean
        get() = sections.any { it in MEDIA } || includes(CompleteBackupSection.GITHUB_WORKSPACE) || includes(CompleteBackupSection.CREDENTIALS) || includes(CompleteBackupSection.MEMORY) || includes(CompleteBackupSection.HEALTH_DATA) || sections.any { it in dev.chungjungsoo.gptmobile.data.research.feature.ResearchBackup.SECTIONS }

    fun includes(section: CompleteBackupSection): Boolean = section in sections

    fun normalized(): CompleteBackupSelection {
        val normalized = sections.toMutableSet()
        if (CompleteBackupSection.GITHUB_WORKSPACE in normalized) normalized += CompleteBackupSection.TOOLS
        if (normalized.any { it in MEDIA } || CompleteBackupSection.CHAT_RESEARCH in normalized) normalized += CompleteBackupSection.CONVERSATIONS
        if (CompleteBackupSection.STATISTICS in normalized) {
            normalized += setOf(CompleteBackupSection.CONVERSATIONS, CompleteBackupSection.PLATFORMS, CompleteBackupSection.AGENT_HISTORY)
        }
        if (CompleteBackupSection.AGENT_HISTORY in normalized ||
            CompleteBackupSection.ATTACHMENTS in normalized
        ) {
            normalized += CompleteBackupSection.CONVERSATIONS
        }
        return copy(sections = normalized)
    }

    fun toggled(section: CompleteBackupSection, enabled: Boolean): CompleteBackupSelection {
        val updated = if (enabled) {
            sections + section
        } else {
            sections - section - (if (section == CompleteBackupSection.TOOLS) setOf(CompleteBackupSection.GITHUB_WORKSPACE) else emptySet()) -
                if (section == CompleteBackupSection.CONVERSATIONS) {
                    setOf(CompleteBackupSection.ATTACHMENTS, CompleteBackupSection.AGENT_HISTORY, CompleteBackupSection.STATISTICS, CompleteBackupSection.CHAT_RESEARCH) + MEDIA
                } else if (section in setOf(CompleteBackupSection.AGENT_HISTORY, CompleteBackupSection.PLATFORMS)) {
                    setOf(CompleteBackupSection.STATISTICS)
                } else {
                    emptySet()
                }
        }
        return copy(sections = updated).normalized()
    }

    fun toggled(group: CompleteBackupGroup, enabled: Boolean): CompleteBackupSelection = if (enabled) {
        copy(sections = sections + group.sections).normalized()
    } else {
        group.sections.fold(this) { selection, section -> selection.toggled(section, false) }
    }

    /** The Android exporter keeps local file payloads on this device, even for an older saved “all” selection. */
    fun forExport(): CompleteBackupSelection = copy(sections = sections.intersect(EXPORT_SECTIONS)).normalized()

    companion object {
        val MEDIA = setOf(CompleteBackupSection.STUDIO_IMAGES, CompleteBackupSection.STUDIO_MODELS, CompleteBackupSection.REPLY_HIGHLIGHTS)
        val EXPORT_SECTIONS = CompleteBackupSection.entries.toSet() - setOf(CompleteBackupSection.LOCAL_MODELS, CompleteBackupSection.ATTACHMENTS)
        val DEFAULT_SECTIONS = CompleteBackupSection.entries.toSet() - MEDIA - setOf(
            CompleteBackupSection.CREDENTIALS,
            CompleteBackupSection.GITHUB_WORKSPACE,
            CompleteBackupSection.MEMORY,
            CompleteBackupSection.LOCAL_MODELS,
            CompleteBackupSection.ATTACHMENTS,
            CompleteBackupSection.AGENT_HISTORY,
            // Statistics depend on the entire run history. Keep both opt-in.
            CompleteBackupSection.STATISTICS,
            CompleteBackupSection.AMAZON_DATA,
            CompleteBackupSection.HEALTH_DATA,
            CompleteBackupSection.RESEARCH_ARCHIVE,
            CompleteBackupSection.CHAT_RESEARCH,
            CompleteBackupSection.RESEARCH_APPRAISALS
        )
        val ALL = CompleteBackupSelection(CompleteBackupSection.entries.toSet())
    }
}
