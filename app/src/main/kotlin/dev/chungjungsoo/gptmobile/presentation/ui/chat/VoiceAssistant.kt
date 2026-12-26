package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedRules
import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedStore
import dev.chungjungsoo.gptmobile.data.workspace.AssistFollow
import dev.chungjungsoo.gptmobile.data.workspace.AssistPreferences
import dev.chungjungsoo.gptmobile.data.workspace.AssistSports
import dev.chungjungsoo.gptmobile.data.workspace.AssistStore
import dev.chungjungsoo.gptmobile.data.workspace.VoiceReminderParser
import dev.chungjungsoo.gptmobile.data.workspace.VoiceReminders
import dev.chungjungsoo.gptmobile.data.workspace.eligible
import dev.chungjungsoo.gptmobile.data.workspace.permitsAssist
import dev.chungjungsoo.gptmobile.data.workspace.priority
import dev.chungjungsoo.gptmobile.data.workspace.withoutForgottenSources
import dev.chungjungsoo.gptmobile.presentation.ui.home.AssistCalendar
import java.time.LocalDateTime
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class VoiceAssistantReply(val requestId: String, val text: String)

internal enum class VoiceAssistantCommand {
    REMINDER,
    FOLLOWING;

    companion object {
        private val following = Regex(
            """(?:what (?:topics |teams )?(?:am I|are (?:we|you)) following|(?:list|show|read)(?: me)? my (?:followed topics|follows|followed teams))[?.!]*""",
            RegexOption.IGNORE_CASE
        )

        fun detect(text: String): VoiceAssistantCommand? = when {
            VoiceReminderParser.isCommand(text) -> REMINDER
            text.length <= 100 && following.matches(text.trim()) -> FOLLOWING
            else -> null
        }
    }
}

/** The greeting and local commands have no model run and never become memory evidence. */
class VoiceAssistant @Inject constructor(
    store: AssistStore,
    private val feed: AssistFeedStore,
    private val privacy: PrivacyModeStore,
    private val memory: FactVaultRepository,
    private val reminders: VoiceReminders
) {
    internal val options = store.options
    internal val protection = privacy.state

    internal suspend fun greeting(): String? {
        val policy = privacy.snapshot()
        if (!options.value.enabled || policy.enabled) return null
        // An unavailable vault must not keep the microphone waiting.
        val preferences = withTimeoutOrNull(800) { feed.read().second.preferences } ?: return null
        if (!options.value.enabled || policy != privacy.snapshot()) return null
        return voiceGreeting(preferences, LocalDateTime.now())
    }

    internal suspend fun respond(
        command: VoiceAssistantCommand,
        transcript: String,
        profileId: String,
        chatId: Int,
        canRecall: () -> Boolean,
        stillAllowed: () -> Boolean
    ): String = when (command) {
        VoiceAssistantCommand.REMINDER -> checkNotNull(reminders.handle(transcript, profileId, stillAllowed))
        VoiceAssistantCommand.FOLLOWING -> withTimeoutOrNull(2500) {
            withContext(Dispatchers.IO) { following(chatId) { stillAllowed() && canRecall() } }
        } ?: "Open Virtual Assist to check your follows."
    }

    private suspend fun following(chatId: Int, allowed: () -> Boolean): String {
        val policy = privacy.snapshot()
        val unavailable = "Open Virtual Assist to check your follows."
        if (policy.enabled || !options.value.enabled || !allowed()) return unavailable
        val (token, state) = feed.read()
        if (!state.preferences.learning) return unavailable
        val scope = memory.scopeForChat(chatId)
        if (scope.isTemporary || scope.key != "personal" || chatId in scope.privateChatIds) return unavailable
        memory.ensureLoadedReadOnly()
        val facts = memory.state.value
        if (!facts.permitsAssist() || !facts.settings.recallEnabled || chatId in facts.suppressedChats) return unavailable
        val now = System.currentTimeMillis()
        val names = mutableListOf<String>()
        for (follow in state.withoutForgottenSources(facts).follows.sortedByDescending { it.priority(now) }) {
            if (!follow.eligible(state.preferences, now) || follow.name in state.muted) continue
            val label = follow.publicVoiceLabel() ?: continue
            if (!feed.validSource(follow, memory)) continue
            names.add(label)
            if (names.size == 3) break
        }
        if (!feed.current(token, policy.revision) || memory.state.value != facts || !allowed()) return unavailable
        return if (names.isEmpty()) {
            "I have no active public topics or teams to read out. You can check all your follows in Virtual Assist."
        } else {
            "Your top public follows include " + names.joinToString(", ") + "."
        }
    }
}

// Never pass arbitrary memory, a private manual label or a news excerpt to the speech engine.
internal fun AssistFollow.publicVoiceLabel(): String? = if (team) {
    AssistSports.byName(name)?.takeIf { it.id == id }?.name
} else {
    AssistFeedRules.publicTopics.firstOrNull { it.equals(name, true) }
}

internal fun voiceGreeting(preferences: AssistPreferences, now: LocalDateTime): String? =
    if (preferences.greeting && preferences.voiceGreeting) AssistCalendar.greeting(preferences, now) else null
