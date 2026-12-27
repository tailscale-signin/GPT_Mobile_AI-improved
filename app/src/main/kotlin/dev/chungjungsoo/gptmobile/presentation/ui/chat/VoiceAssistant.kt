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
import dev.chungjungsoo.gptmobile.data.workspace.feedPriority
import dev.chungjungsoo.gptmobile.data.workspace.permitsAssist
import dev.chungjungsoo.gptmobile.data.workspace.withoutForgottenSources
import dev.chungjungsoo.gptmobile.presentation.ui.home.AssistCalendar
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class VoiceAssistantReply(val requestId: String, val text: String)

internal enum class VoiceAssistantCommand {
    REMINDER,
    CONFIRM_REMINDER,
    CANCEL_REMINDER,
    FOLLOWING;

    companion object {
        private val following = Regex(
            """(?:what (?:topics |teams )?(?:am I|are (?:we|you)) following|(?:list|show|read)(?: me)? my (?:followed topics|follows|followed teams))[?.!]*""",
            RegexOption.IGNORE_CASE
        )

        fun detect(text: String): VoiceAssistantCommand? = when {
            VoiceReminderParser.isCommand(text) -> REMINDER
            text.trim().trimEnd('.', '!', '?').equals("confirm reminder", true) -> CONFIRM_REMINDER
            text.trim().trimEnd('.', '!', '?').equals("cancel reminder", true) -> CANCEL_REMINDER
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
    private data class Proposal(
        val subject: String,
        val profile: String,
        val chat: Int,
        val policyRevision: Long,
        val proposedAt: Long,
        val due: Long
    )

    // Tied to this voice session. Never put a transcript or an unconfirmed time in storage.
    private val pending = AtomicReference<Proposal?>()
    internal val options = store.options
    internal val protection = privacy.state

    internal fun discardProposal() {
        pending.set(null)
    }

    internal fun commandFor(text: String): VoiceAssistantCommand? {
        if (pending.get() != null && text.length <= 40) {
            val reply = text.trim().trimEnd('.', '!', '?').lowercase()
            if (reply in setOf("never mind", "nevermind", "no thanks", "cancel that reminder")) return VoiceAssistantCommand.CANCEL_REMINDER
        }
        return VoiceAssistantCommand.detect(text)
    }

    internal suspend fun greeting(): String? {
        val policy = privacy.snapshot()
        if (!options.value.enabled || policy.enabled) return null
        // An unavailable vault must not keep the microphone waiting.
        return withTimeoutOrNull(800) {
            val (token, state) = feed.read()
            // The user may have changed their name or disabled greetings during the vault read.
            if (!feed.current(token, policy.revision) || !options.value.enabled || policy != privacy.snapshot()) return@withTimeoutOrNull null
            voiceGreeting(state.preferences, LocalDateTime.now())
        }
    }

    internal suspend fun respond(
        command: VoiceAssistantCommand,
        transcript: String,
        profileId: String,
        chatId: Int,
        canRecall: () -> Boolean,
        stillAllowed: () -> Boolean
    ): String {
        val previous = pending.getAndSet(null)
        return when (command) {
            VoiceAssistantCommand.REMINDER -> {
                val subject = VoiceReminderParser.beforeClass(transcript)
                if (subject == null) return checkNotNull(reminders.handle(transcript, profileId, stillAllowed))
                val policy = privacy.snapshot()
                if (policy.enabled || !options.value.enabled || !stillAllowed()) return "Reminders are unavailable in this chat."
                val now = ZonedDateTime.now()
                val today = now.withHour(8).withMinute(45).withSecond(0).withNano(0)
                val tomorrow = !today.isAfter(now.plusMinutes(1))
                val due = if (tomorrow) today.plusDays(1) else today
                pending.set(Proposal(subject, profileId, chatId, policy.revision, now.toInstant().toEpochMilli(), due.toInstant().toEpochMilli()))
                val day = if (tomorrow) "tomorrow" else "today"
                "Would 8:45 AM $day work? This reminder would appear on Home only. Say confirm reminder or cancel reminder."
            }
            VoiceAssistantCommand.CANCEL_REMINDER -> "No new reminder was set."
            VoiceAssistantCommand.CONFIRM_REMINDER -> {
                val now = System.currentTimeMillis()
                val policy = privacy.snapshot()
                if (previous == null ||
                    previous.profile != profileId ||
                    previous.chat != chatId ||
                    previous.policyRevision != policy.revision ||
                    policy.enabled ||
                    !options.value.enabled ||
                    now - previous.proposedAt !in 0L..60_000L ||
                    previous.due <= now ||
                    !stillAllowed()
                ) {
                    "There is no pending reminder to confirm. Ask again to propose a time."
                } else {
                    reminders.confirmHome(previous.subject, previous.due, profileId) { stillAllowed() && privacy.snapshot() == policy }
                }
            }
            VoiceAssistantCommand.FOLLOWING -> withTimeoutOrNull(2500) {
                withContext(Dispatchers.IO) { following(chatId, transcript) { stillAllowed() && canRecall() } }
            } ?: "Open Virtual Assist to check your follows."
        }
    }

    private suspend fun following(chatId: Int, transcript: String, allowed: () -> Boolean): String {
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
        val category = when {
            transcript.contains("teams", ignoreCase = true) -> "teams"
            transcript.contains("topics", ignoreCase = true) -> "topics"
            else -> "follows"
        }
        val names = linkedSetOf<String>()
        val ranked = state.withoutForgottenSources(facts, now).follows.sortedByDescending {
            it.feedPriority(now, state.preferences.learning, state.preferredInterest)
        }
        for (follow in ranked) {
            if (category == "teams" && !follow.team || category == "topics" && follow.team) continue
            if (!follow.eligible(state.preferences, now) || state.muted.any { it.equals(follow.name, true) }) continue
            val label = follow.publicVoiceLabel() ?: continue
            if (!feed.validSource(follow, memory)) continue
            names.add(label)
            if (names.size == 3) break
        }
        if (!feed.current(token, policy.revision) || memory.state.value != facts || !allowed()) return unavailable
        return if (names.isEmpty()) {
            "I have no active public $category to read out. You can check all your follows in Virtual Assist."
        } else {
            "Your top public $category include " + names.joinToString(", ") + "."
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
