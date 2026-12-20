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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.queue.FollowUpProgress
import dev.chungjungsoo.gptmobile.data.queue.PendingPrompt
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import kotlinx.coroutines.flow.first

private enum class DeliverySurface { CHOICE, LIST, COUNT, HIDDEN }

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
    onClose: () -> Unit
) {
    val choice by model.promptDelivery.collectAsStateWithLifecycle()
    val offer = choice?.takeIf { it.chatId == chatId }
    LaunchedEffect(choice, chatId) {
        val current = choice ?: return@LaunchedEffect
        if (current.chatId == chatId) snapshotFlow { model.question.text.toString() }.first { it != current.draft }
        model.dismissPromptDelivery(current)
    }
    BackHandler(enabled = offer != null || expanded) {
        if (offer != null) model.dismissPromptDelivery(offer) else onClose()
    }
    val surface = when {
        offer != null -> DeliverySurface.CHOICE
        prompts.isEmpty() -> DeliverySurface.HIDDEN
        expanded -> DeliverySurface.LIST
        else -> DeliverySurface.COUNT
    }
    val duration = if (animate) 190 else 0
    AnimatedContent(
        targetState = surface to offer,
        contentKey = { it.first },
        contentAlignment = Alignment.BottomCenter,
        transitionSpec = {
            val enter = fadeIn(tween(duration)) + expandVertically(tween(duration), expandFrom = Alignment.Bottom)
            val exit = fadeOut(tween(duration / 2)) + shrinkVertically(tween(duration), shrinkTowards = Alignment.Bottom)
            (enter togetherWith exit).using(SizeTransform { _, _ -> tween(duration) })
        },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        label = "Prompt delivery"
    ) { (visible, displayedChoice) ->
        when (visible) {
            DeliverySurface.CHOICE -> if (displayedChoice != null) {
                PromptDeliveryCard(
                    choice = displayedChoice,
                    onChoose = { model.choosePromptDelivery(displayedChoice, it) },
                    onDismiss = { model.dismissPromptDelivery(displayedChoice) }
                )
            }
            DeliverySurface.LIST -> if (prompts.isNotEmpty()) {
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
                    modifier = Modifier.heightIn(max = maxHeight)
                )
            }
            DeliverySurface.COUNT -> {
                val adding = prompts.count { it.id in progress }
                val count = prompts.size - adding
                TextButton(
                    onClick = onOpen,
                    modifier = Modifier.testTag("show_prompt_queue"),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp)
                ) {
                    Text(
                        listOfNotNull(
                            stringResource(R.string.delivery_adding).takeIf { adding > 0 },
                            stringResource(R.string.delivery_count, count).takeIf { count > 0 }
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium
                    )
                    Icon(Icons.Rounded.KeyboardArrowDown, stringResource(R.string.delivery_show), Modifier.size(18.dp))
                }
            }
            DeliverySurface.HIDDEN -> Unit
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
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.surfaceContainerHigh,
        border = BorderStroke(1.dp, colors.outlineVariant),
        modifier = Modifier.fillMaxWidth().testTag("prompt_delivery_choice")
    ) {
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
