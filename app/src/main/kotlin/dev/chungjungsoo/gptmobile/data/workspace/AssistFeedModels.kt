package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import kotlinx.serialization.Serializable

@Serializable
data class AssistPreferences(
    val greeting: Boolean = true,
    val name: String = "",
    val holidays: Boolean = false,
    val regional: Boolean = false,
    val region: String = "",
    val mutedDates: List<String> = emptyList(),
    val learning: Boolean = false,
    val autoTeams: Boolean = false,
    val games: Int = 3,
    val news: Boolean = true,
    val hideScores: Boolean = false,
    val showHighlights: Boolean = true,
    val compact: Boolean = false,
    val nearby: Boolean = false,
    val area: String = "",
    val stores: Boolean = true,
    val deals: Boolean = false,
    val profile: String = "",
    val showBubbles: Boolean = true,
    val autoTopics: Boolean = false,
    val stackedHome: Boolean = true,
    val newChatWelcome: Boolean = true,
    val expandedTopics: Boolean = false,
    val voiceGreeting: Boolean = true,
    val profileModel: String = "",
    val profileRevision: String = "",
    val aiBriefingModel: String = "",
    val aiBriefingProfile: String = "",
    val aiBriefingRoute: String = "",
    val publicChecks: Boolean = true,
    val intelligence: IntelligenceEffort = IntelligenceEffort.BALANCED,
    val cloudMemory: Boolean = false,
    val gatewayMemory: Boolean = false,
    val learnQuestionStyles: Boolean = false,
    val suggestRoutines: Boolean = false,
    val projectContinuity: Boolean = false,
    val voiceHighlights: Boolean = false,
    val voiceAutoPlay: Boolean = true,
    val voiceCaptions: Boolean = false,
    val voiceOverlay: Boolean = false,
    val voiceRemoteSpeech: Boolean = false,
    val voicePosition: Float = 1f,
    val voiceTimeoutSeconds: Int = 10,
    val voiceClipSeconds: Int = 9,
    val voiceSummarySeconds: Int = 16,
    val voiceDailyLimit: Int = 5,
    val voiceIntervalMinutes: Int = 45,
    val voiceQuietStart: Int = 22,
    val voiceQuietEnd: Int = 8,
    val voiceMuted: List<String> = emptyList(),
    val voicePopups: Boolean = true,
    val studioUpdates: Boolean = false,
    val githubUpdates: Boolean = false,
    val gpuMemoryGB: Int = 0,
    val searchConnection: String = "",
    val videoUpdates: Boolean = false
)

@Serializable
data class AssistFollow(
    val id: String,
    val name: String,
    val started: Long,
    val sourceChat: Int = 0,
    val sourceMessage: Int = 0,
    val limit: Int = 3,
    val finals: List<String> = emptyList(),
    val pinned: Boolean = false,
    val paused: Boolean = false,
    val team: Boolean = true,
    val lastCheck: Long = 0L,
    val lastGame: Long = 0L,
    val lastNews: String = "",
    val interest: List<AssistInterest> = emptyList(),
    val recentHeadlines: List<String> = emptyList(),
    val snoozedUntil: Long = 0L,
    val boosted: Boolean = false,
    val retryAt: Long = 0L,
    val intervalHours: Int = 168,
    val scheduledAt: Long = 0L,
    val failures: Int = 0
) {
    val learned: Boolean get() = sourceChat > 0 && !pinned
    val finished: Boolean get() = !pinned && finals.size >= limit
}

@Serializable
data class AssistHighlight(
    val id: String,
    val kind: String,
    val title: String,
    val detail: String,
    val source: String,
    val url: String,
    val at: Long,
    val expires: Long,
    val why: String,
    val followId: String = "",
    val news: String = "",
    val newsUrl: String = "",
    val deliveryId: String = "",
    val briefing: String = "",
    val replyProfile: String = "",
    val publishedDate: String = "",
    val aiWritten: Boolean = false,
    val checkedAt: Long = 0L,
    val replyRevision: String = "",
    val previousTitle: String = "",
    val previousDetail: String = "",
    val previousUrl: String = "",
    val previousDate: String = "",
    val savedOnly: Boolean = false
) {
    val deliveryKey: String get() = deliveryId.ifBlank { id }
}

@Serializable
data class AssistFeedState(
    val configured: Boolean = false,
    val preferences: AssistPreferences = AssistPreferences(),
    val follows: List<AssistFollow> = emptyList(),
    val highlights: List<AssistHighlight> = emptyList(),
    val muted: List<String> = emptyList(),
    val dismissed: List<String> = emptyList(),
    val status: String = "",
    val lastLocal: Long = 0L,
    val clearedAt: Long = 0L,
    val opened: List<String> = emptyList(),
    val patterns: List<AssistPatternEvent> = emptyList(),
    val declinedPatterns: Set<String> = emptySet(),
    val preferredInterest: String = "",
    val voiceHistory: List<VoiceHighlightReceipt> = emptyList(),
    val requested: List<String> = emptyList(),
    val activity: List<AssistCheck> = emptyList(),
    val bookmarks: List<String> = emptyList(),
    val localRetryAt: Long = 0L,
    val localFailures: Int = 0,
    val automaticResumeAt: Long = 0L,
    val pendingAlerts: List<AssistAlert> = emptyList()
)
