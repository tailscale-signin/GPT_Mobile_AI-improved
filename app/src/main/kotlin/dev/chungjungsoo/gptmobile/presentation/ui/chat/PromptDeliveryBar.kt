package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.database.entity.promptPresentationEffort
import dev.chungjungsoo.gptmobile.data.queue.FollowUpProgress
import dev.chungjungsoo.gptmobile.data.queue.PendingPrompt
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import kotlinx.coroutines.flow.first

@Composable
internal fun PromptDeliveryBar(
    model: ChatViewModel,
    chatId: Int,
    prompts: List<PendingPrompt>,
    progress: Map<String, FollowUpProgress>,
    receiptFor: (PendingPrompt) -> GitHubDecisionBubbleData?,
    expanded: Boolean,
    animate: Boolean,
    maxHeight: Dp,
    onOpen: () -> Unit,
    onClose: () -> Unit,
    replyQuestion: ReplyQuestion? = null,
    pauseVoice: (() -> Unit)? = null,
    onReview: (() -> Unit)? = null,
    onIllustration: ((String, List<String>) -> Unit)? = null,
    canAnswerQuestion: (() -> Boolean)? = null,
    composer: @Composable () -> Unit
) {
    val choice by model.promptDelivery.collectAsStateWithLifecycle()
    val draftQuestion by model.draftQuestion.collectAsStateWithLifecycle()
    val available = canAnswerQuestion?.invoke() != false
    val offer: ComposerPrompt? = choice?.takeIf { it.chatId == chatId && it.stillCurrent() }
        ?: draftQuestion?.takeIf { available && it.stillCurrent() && it.preference.prompt.hasVisibleChoices() && it.chatId == chatId && it.beforeResearchReview == (onReview != null) }
        ?: replyQuestion?.takeIf { available && it.open && it.prompt.hasVisibleChoices() && it.user.chatId == chatId }
    val validChoice = choice?.stillCurrent() == true
    val validDraft = draftQuestion?.stillCurrent() == true
    LaunchedEffect(choice, draftQuestion, chatId, onReview != null, validChoice, validDraft) {
        choice?.takeIf { it.chatId != chatId || !validChoice }?.let(model::dismissPromptDelivery)
        draftQuestion?.takeIf { !validDraft || !it.preference.prompt.hasVisibleChoices() || it.chatId != chatId || it.beforeResearchReview != (onReview != null) }?.let(model::dismissDraftQuestion)
    }
    ComposerPopup(model, chatId, offer, animate, maxHeight * 1.35f, onClose, pauseVoice, onReview, onIllustration, canAnswerQuestion)
    MessageQueueDrawer(
        chatId = chatId,
        count = prompts.size,
        expanded = expanded,
        animate = animate,
        maxHeight = maxHeight,
        enabled = offer == null,
        draft = model.question,
        onExpandedChange = { if (it) onOpen() else onClose() },
        composer = composer
    ) {
        QueueManagement(
            prompts = prompts,
            progress = progress,
            receiptFor = receiptFor,
            onEdit = model::editQueuedPrompt,
            onRemove = model::removeQueuedPrompt,
            onMove = model::moveQueuedPrompt,
            onPause = model::pauseQueuedPrompt,
            onDelete = { model.clearQueuedPrompts(chatId, it) },
            onMoveToEdge = model::moveQueuedPromptToEdge,
            onSetPaused = { ids, paused -> model.setQueuedPromptsPaused(chatId, ids, paused) },
            onClose = onClose,
            modifier = Modifier.padding(horizontal = 16.dp)
        )
    }
}

/** The research launcher has its own composer and returns before the normal delivery bar. */
@Composable
internal fun ResearchQuestionHost(
    model: ChatViewModel,
    chatId: Int,
    animate: Boolean,
    onReview: () -> Unit,
    content: @Composable () -> Unit
) {
    val draft by model.draftQuestion.collectAsStateWithLifecycle()
    val active = draft?.takeIf { it.chatId == chatId && it.beforeResearchReview && it.stillCurrent() && it.preference.prompt.hasVisibleChoices() }
    LaunchedEffect(draft, active) {
        if (active == null) draft?.let(model::dismissDraftQuestion)
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val questionHeight = maxHeight * 0.80f
        content()
        Box(Modifier.align(Alignment.BottomCenter).widthIn(max = 620.dp).padding(bottom = 8.dp)) {
            ComposerPopup(model, chatId, active, animate, questionHeight, onClose = {}, pauseVoice = null, onReview = onReview)
        }
    }
}

@Composable
private fun ComposerPopup(
    model: ChatViewModel,
    chatId: Int,
    offer: ComposerPrompt?,
    animate: Boolean,
    maxHeight: Dp,
    onClose: () -> Unit,
    pauseVoice: (() -> Unit)?,
    onReview: (() -> Unit)? = null,
    onIllustration: ((String, List<String>) -> Unit)? = null,
    canAnswerQuestion: (() -> Boolean)? = null
) {
    val alive = rememberReplyValidity(model, chatId, offer, onReview != null)
    val canAnswer by rememberUpdatedState(canAnswerQuestion)
    val review by rememberUpdatedState(onReview)
    val illustration by rememberUpdatedState(onIllustration)
    fun current(prompt: ComposerPrompt?) = alive() && prompt === offer
    val draftQuestion = offer as? DraftQuestion
    val choice = offer as? PromptDelivery
    LaunchedEffect(offer) {
        if (offer is ReplyQuestion || offer is DraftQuestion) pauseVoice?.invoke()
    }
    val focus = LocalFocusManager.current
    LaunchedEffect(draftQuestion, chatId) {
        val current = draftQuestion ?: return@LaunchedEffect
        if (current.chatId == chatId) {
            focus.clearFocus()
            snapshotFlow { model.question.text.toString() }.first { it != current.draft }
        }
        model.dismissDraftQuestion(current)
    }
    LaunchedEffect(choice, chatId) {
        val current = choice ?: return@LaunchedEffect
        if (current.chatId == chatId) snapshotFlow { model.question.text.toString() }.first { it != current.draft }
        model.dismissPromptDelivery(current)
    }
    fun dismiss(prompt: ComposerPrompt?) {
        if (!current(prompt)) return
        when (prompt) {
            is PromptDelivery -> model.dismissPromptDelivery(prompt)
            is DraftQuestion -> model.dismissDraftQuestion(prompt)
            is ReplyQuestion -> prompt.open = false
            null -> Unit
        }
    }
    BackHandler(enabled = offer != null) { dismiss(offer) }
    val duration = if (animate) 190 else 0
    if (offer == null || maxHeight <= 0.dp) return
    AnimatedContent<ComposerPrompt?>(
        targetState = offer,
        contentAlignment = Alignment.BottomCenter,
        transitionSpec = {
            val enter = fadeIn(tween(duration)) + expandVertically(tween(duration), expandFrom = Alignment.Bottom)
            val exit = fadeOut(tween(duration / 2)) + shrinkVertically(tween(duration), shrinkTowards = Alignment.Bottom)
            (enter togetherWith exit).using(SizeTransform { _, _ -> tween(duration) })
        },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        label = "Prompt delivery"
    ) { displayedChoice ->
        when (displayedChoice) {
            is PromptDelivery -> PromptDeliveryCard(
                choice = displayedChoice,
                onChoose = {
                    if (current(displayedChoice)) {
                        onClose()
                        model.choosePromptDelivery(displayedChoice, it)
                    }
                },
                onDismiss = { dismiss(displayedChoice) }
            )
            is DraftQuestion -> key(chatId, displayedChoice.draft.hashCode()) {
                ChatClarificationCard(
                    prompt = displayedChoice.preference.prompt,
                    tint = replyTint(model.chatToolConfig.collectAsStateWithLifecycle().value.intelligenceEffort?.availableWhen(LocalUltraEnabled.current)),
                    input = displayedChoice.input,
                    reviewPlan = onReview != null,
                    maxHeight = maxHeight,
                    onSend = { indices, detail ->
                        if (current(displayedChoice) && canAnswer?.invoke() != false) model.chooseDraftQuestion(displayedChoice, indices, detail, review)
                    },
                    onDismiss = { dismiss(displayedChoice) },
                    onSendOriginal = {
                        if (current(displayedChoice) && canAnswer?.invoke() != false) model.chooseDraftQuestion(displayedChoice, null, onReview = review)
                    }
                )
            }
            is ReplyQuestion -> key(chatId, displayedChoice.answer.id, displayedChoice.answer.currentRunId, displayedChoice.prompt.hashCode()) {
                ChatClarificationCard(
                    prompt = displayedChoice.prompt,
                    tint = replyTint(displayedChoice.user.promptPresentationEffort()),
                    maxHeight = maxHeight,
                    input = displayedChoice.input,
                    reviewPlan = onReview != null,
                    onSend = { indices, detail ->
                        if (current(displayedChoice) && canAnswer?.invoke() != false) model.answerClarification(displayedChoice, indices, detail, illustration, review)
                    },
                    onDismiss = { dismiss(displayedChoice) }
                )
            }
            null -> Unit
        }
    }
}

@Composable
internal fun PromptDeliveryCard(choice: PromptDelivery, onChoose: (followUp: Boolean) -> Unit, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val message = when (choice.restriction) {
        PromptDelivery.Restriction.PRIVATE -> R.string.delivery_private
        PromptDelivery.Restriction.ATTACHMENTS -> R.string.delivery_attachments
        PromptDelivery.Restriction.DISABLED -> R.string.delivery_disabled
        PromptDelivery.Restriction.SEPARATE_TURN -> R.string.delivery_separate
        null -> R.string.delivery_question
    }
    ComposerPromptSurface(Modifier.testTag("prompt_delivery_choice")) {
        Column(Modifier.padding(start = 14.dp, end = 6.dp, bottom = if (choice.canQueue) 8.dp else 0.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(message),
                    modifier = Modifier.weight(1f).padding(vertical = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurface
                )
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("keep_prompt_draft")) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.delivery_dismiss), Modifier.size(18.dp))
                }
            }
            if (choice.canQueue) {
                Row(Modifier.fillMaxWidth().padding(end = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val padding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    Button(
                        enabled = choice.canFollowUp,
                        onClick = { onChoose(true) },
                        contentPadding = padding,
                        modifier = Modifier.weight(1f).testTag("prompt_follow_up")
                    ) { Text(stringResource(R.string.delivery_follow_up), style = MaterialTheme.typography.labelLarge) }
                    FilledTonalButton(
                        onClick = { onChoose(false) },
                        contentPadding = padding,
                        modifier = Modifier.weight(1f).testTag("prompt_queue")
                    ) { Text(stringResource(R.string.delivery_queue), style = MaterialTheme.typography.labelLarge) }
                }
            }
        }
    }
}
