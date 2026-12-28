package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.placeCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.School
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedRules
import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedState
import dev.chungjungsoo.gptmobile.data.workspace.AssistPreferences
import dev.chungjungsoo.gptmobile.data.workspace.AssistSports
import dev.chungjungsoo.gptmobile.presentation.ui.home.AssistCalendar
import dev.chungjungsoo.gptmobile.presentation.ui.home.AssistGreeting
import dev.chungjungsoo.gptmobile.presentation.ui.home.AssistWelcomeCard
import dev.chungjungsoo.gptmobile.presentation.ui.home.AssistWelcomeGreeting
import dev.chungjungsoo.gptmobile.presentation.ui.home.AssistWelcomeStack
import dev.chungjungsoo.gptmobile.presentation.ui.home.rememberAssistClock
import dev.chungjungsoo.gptmobile.presentation.ui.setting.VirtualAssistViewModel

internal class AssistChatWelcome(val greeting: AssistGreeting, val cards: List<AssistWelcomeCard>)

internal fun canShowAssistWelcome(selection: StartupChatSelection, room: ChatRoomV2): Boolean =
    selection.ready &&
        !selection.privacySelected &&
        !room.isTemporary &&
        !room.privacyModeEnabled &&
        !room.privacyModeLocked &&
        selection.mode in setOf(NewChatType.SINGLE, NewChatType.MULTI_CHAT, NewChatType.COMBINED)

@Composable
internal fun rememberAssistChatWelcome(state: ChatStartupExperience, model: ChatViewModel): AssistChatWelcome? {
    if (!state.visible || state.privacyLocked || LocalPrivateChat.current) return null
    val room by model.chatRoom.collectAsStateWithLifecycle()
    if (!canShowAssistWelcome(state.selection, room)) return null
    // Reuse the activity's assistant instead of starting another scheduler for each new draft.
    val owner = LocalActivity.current as? ViewModelStoreOwner ?: return null
    val vm = hiltViewModel<VirtualAssistViewModel>(owner)
    val options by vm.options.collectAsStateWithLifecycle()
    val privateMode by vm.privateMode.collectAsStateWithLifecycle()
    val ready by vm.feedReady.collectAsStateWithLifecycle()
    if (!ready || !options.enabled || privateMode) return null
    val feed by vm.feed.collectAsStateWithLifecycle()
    val p = feed.preferences
    if (!p.newChatWelcome || !p.greeting) return null
    val now by rememberAssistClock()
    val greeting = AssistCalendar.welcome(p, now.toLocalDateTime())
    val draft = model.question
    val empty by remember(draft) { derivedStateOf { draft.text.isEmpty() } }
    val attachments by model.selectedAttachments.collectAsStateWithLifecycle()
    if (!empty || attachments.isNotEmpty() || !p.showHighlights) return AssistChatWelcome(greeting, emptyList())
    val topics by vm.topics.collectAsStateWithLifecycle(emptyList())
    val highlightTopic = assistHighlightDraftTopic(feed, now.toInstant().toEpochMilli())
    return AssistChatWelcome(
        greeting,
        assistDraftCards(
            p,
            now.hour,
            topics,
            highlightTopic,
            highlightStillCurrent = { assistHighlightDraftTopic(vm.feed.value, System.currentTimeMillis()) == highlightTopic }
        ) { prompt ->
            if (model.selectedAttachments.value.isEmpty() &&
                !model.startupFirstTurnAccepted.value &&
                canShowAssistWelcome(model.startupSelection.value, model.chatRoom.value) &&
                vm.options.value.enabled &&
                !vm.privateMode.value &&
                vm.feed.value.preferences == p
            ) {
                draftAssistPrompt(draft, prompt)
            }
        }
    )
}

internal fun draftAssistPrompt(draft: TextFieldState, prompt: String) {
    draft.edit {
        if (length == 0) {
            append(prompt)
            placeCursorAtEnd()
        }
    }
}

internal fun assistHighlightDraftTopic(feed: AssistFeedState, now: Long): String? {
    if (!feed.preferences.publicChecks) return null
    return feed.highlights.firstNotNullOfOrNull { item ->
        if (item.expires <= now || item.id in feed.dismissed || item.kind !in setOf("score", "news", "topic")) return@firstNotNullOfOrNull null
        if (item.kind in setOf("score", "news") && feed.preferences.hideScores) return@firstNotNullOfOrNull null
        if (item.kind == "news" && !feed.preferences.news) return@firstNotNullOfOrNull null
        val follow = feed.follows.firstOrNull { it.id == item.followId } ?: return@firstNotNullOfOrNull null
        if (follow.paused || follow.snoozedUntil > now) return@firstNotNullOfOrNull null
        // Use recognized public labels, never arbitrary story text or an article's instructions.
        if (follow.team) AssistSports.find(follow.id)?.name else follow.name.takeIf { it in AssistFeedRules.publicTopics }
    }
}

internal fun assistDraftCards(
    p: AssistPreferences,
    hour: Int,
    topics: List<String>,
    highlightTopic: String? = null,
    highlightStillCurrent: () -> Boolean = { true },
    insert: (String) -> Unit
): List<AssistWelcomeCard> = buildList {
    if (!p.greeting || !p.newChatWelcome || !p.showHighlights) return@buildList
    if (highlightTopic != null) {
        val prompt = "What’s new with $highlightTopic? Summarize the latest confirmed developments and include sources."
        add(
            AssistWelcomeCard("highlight", Icons.Rounded.Lightbulb, "Catch up on $highlightTopic", prompt, "Add to draft") {
                if (highlightStillCurrent()) insert(prompt)
            }
        )
    }
    // Limit personalized starters to recognized topic labels. Never reuse the text of a conversation.
    if (p.learning && highlightTopic == null) {
        topics.firstOrNull { it in AssistFeedRules.publicTopics }?.let { topic ->
            val label = when (topic) {
                "unreal engine" -> "Unreal Engine"
                "blender" -> "Blender"
                else -> topic
            }
            val icon = if (topic in setOf("unreal engine", "software architecture", "on-device inference")) Icons.Rounded.Code else Icons.Rounded.School
            add(
                AssistWelcomeCard("topic", icon, "Explore $label", "Try a small hands-on project", "Add to draft") {
                    insert("Suggest a small hands-on project about $label. What can I build in an hour, and how do I start?")
                }
            )
        }
    }
    val today = hour in 5..16
    add(
        AssistWelcomeCard("plan", Icons.Rounded.CalendarMonth, if (today) "Plan my day" else "Plan tomorrow", "Turn a to-do list into three priorities", "Add to draft") {
            insert("Help me choose three priorities for ${if (today) "today" else "tomorrow"}. Start by asking what’s on my list.")
        }
    )
    add(
        AssistWelcomeCard("idea", Icons.Rounded.Lightbulb, "Capture an idea", "Turn a rough thought into a first step", "Add to draft") {
            insert("Help me turn a rough idea into one practical first step. Ask me about the idea first.")
        }
    )
}

@Composable
internal fun AssistChatHeader(welcome: AssistChatWelcome, enabled: Boolean, compact: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        AssistWelcomeGreeting(welcome.greeting)
        if (!compact) AssistWelcomeStack(welcome.cards, enabled = enabled)
    }
}
