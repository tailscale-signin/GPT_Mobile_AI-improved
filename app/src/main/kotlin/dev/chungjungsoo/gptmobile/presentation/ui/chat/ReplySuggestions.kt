package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A pointer release or accessibility click may arrive after its row has gone away. */
@Composable
internal fun rememberReplyValidity(vararg owners: Any?): () -> Boolean {
    val alive = remember(*owners) { mutableStateOf(true) }
    DisposableEffect(alive) {
        onDispose { alive.value = false }
    }
    return { alive.value }
}

@Composable
internal fun ReplyPreviewDialog(fullText: String, onDismiss: () -> Unit, onSend: () -> Unit, batch: Boolean = false) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (batch) "Ask all questions" else "Preview reply") },
        text = { Text(fullText, Modifier.verticalScroll(rememberScrollState())) },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        confirmButton = {
            TextButton(onClick = onSend) { Text(if (batch) "Send all" else "Send") }
        }
    )
}

@Composable
internal fun ReplySuggestions(
    contentIdentity: Any,
    displayedText: String,
    replyPrompt: String,
    eligible: Boolean,
    completed: Boolean,
    onContinueClick: ((resumeReview: Boolean) -> Unit)?,
    onActionClick: ((String) -> Unit)?,
    effort: IntelligenceEffort? = null
) {
    val canContinue = eligible && onContinueClick != null
    val canSuggest = eligible && onActionClick != null
    if (!canContinue && !canSuggest) return

    // Reset the result immediately on a tab, revision or turn change. Parsing never runs per streamed token.
    var choices by remember(contentIdentity, displayedText, replyPrompt, canContinue, canSuggest, completed, effort) {
        mutableStateOf(ReplyChoices())
    }
    LaunchedEffect(contentIdentity, displayedText, replyPrompt, canContinue, canSuggest, completed, effort) {
        choices = withContext(Dispatchers.Default) {
            ChatResponseActionParser.choices(displayedText, replyPrompt, completed, canContinue, canSuggest, effort)
        }
    }
    val resumeReview = choices.resumeReview
    val showContinueAction = choices.showContinue
    val dynamicActions = choices.actions
    val askAll = remember(choices) {
        if (choices.canAskAll) {
            DynamicActionOption(
                label = "Ask all",
                actionPrompt = dynamicActions.joinToString("; ", prefix = "Please address each of these: ") { it.actionPrompt },
                iconType = ActionIconType.OPTION
            )
        } else {
            null
        }
    }
    val current = rememberReplyValidity(contentIdentity, displayedText, replyPrompt, choices, canSuggest, canContinue, effort, completed)
    var dismissed by rememberSaveable(contentIdentity, eligible) { mutableStateOf(false) }
    var preview by remember(contentIdentity, choices, effort) { mutableStateOf<DynamicActionOption?>(null) }

    fun send(action: DynamicActionOption) {
        if (!current() || dismissed || !canSuggest || (action != askAll && action !in dynamicActions)) return
        dismissed = true
        preview = null
        onActionClick(action.actionPrompt)
    }

    preview?.takeIf { canSuggest && !dismissed }?.let { action ->
        val batch = action == askAll
        val fullText = if (batch) dynamicActions.joinToString("\n\n") { "• ${it.actionPrompt}" } else action.actionPrompt
        ReplyPreviewDialog(
            fullText = fullText,
            onDismiss = { preview = null },
            onSend = { if (preview == action) send(action) },
            batch = batch
        )
    }

    AnimatedVisibility(
        visible = canSuggest && dynamicActions.isNotEmpty() && !dismissed,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(500))
    ) {
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items(if (askAll == null) dynamicActions else dynamicActions + askAll, key = { it.actionPrompt }) { action ->
                val batch = action === askAll
                val icon = when (action.iconType) {
                    ActionIconType.SEARCH -> Icons.Rounded.Search
                    ActionIconType.SUMMARIZE -> Icons.Rounded.Description
                    ActionIconType.EXPLAIN -> Icons.AutoMirrored.Rounded.HelpOutline
                    ActionIconType.CONFIRM -> Icons.Rounded.Check
                    ActionIconType.CANCEL -> Icons.Rounded.Close
                    ActionIconType.OPTION -> Icons.Rounded.AutoAwesome
                    ActionIconType.DEFAULT -> Icons.AutoMirrored.Rounded.ArrowForward
                }

                val chipInteractionSource = remember { MutableInteractionSource() }
                val chipPressed by chipInteractionSource.collectIsPressedAsState()
                val chipPulse = suggestionHoldPulseAlpha(chipPressed)

                val foreground = when {
                    chipPressed -> Color(0xFF3E2723)
                    batch -> MaterialTheme.colorScheme.onPrimaryContainer
                    else -> MaterialTheme.colorScheme.onSecondaryContainer
                }
                Surface(
                    modifier = Modifier.minimumInteractiveComponentSize().widthIn(max = 300.dp),
                    shape = MaterialTheme.shapes.small,
                    color = when {
                        chipPressed -> Color(0xFFFFD54F).copy(alpha = chipPulse)
                        batch -> MaterialTheme.colorScheme.primaryContainer
                        else -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                    },
                    contentColor = foreground,
                    border = BorderStroke(
                        if (chipPressed) 2.dp else 1.dp,
                        if (chipPressed) Color(0xFFFFB300) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .semantics { contentDescription = action.actionPrompt }
                            .combinedClickable(
                                enabled = canSuggest && !dismissed,
                                role = Role.Button,
                                interactionSource = chipInteractionSource,
                                onLongClickLabel = "Preview reply",
                                onLongClick = { if (current() && !dismissed) preview = action },
                                onClick = { if (preview == null) send(action) }
                            )
                            .heightIn(min = 32.dp)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp))
                        Text(action.label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }

    // Continuation stays independent of the response toolbar.
    val isContinueVisible = canContinue && showContinueAction && !dismissed
    AnimatedVisibility(
        visible = isContinueVisible,
        enter = fadeIn(tween(300)),
        exit = fadeOut(tween(500))
    ) {
        val infiniteTransition = rememberInfiniteTransition(label = "continuePulse")
        val pulseAlpha by infiniteTransition.animateFloat(
            initialValue = 0.45f,
            targetValue = 0.95f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1000, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "pulseAlpha"
        )

        val continueInteractionSource = remember { MutableInteractionSource() }
        val continuePressed by continueInteractionSource.collectIsPressedAsState()
        val continueHoldPulse = suggestionHoldPulseAlpha(continuePressed)

        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.End) {
            SuggestionChip(
                enabled = isContinueVisible,
                onClick = {
                    if (!current() || dismissed || !isContinueVisible) return@SuggestionChip
                    dismissed = true
                    onContinueClick(resumeReview)
                },
                label = { Text(if (resumeReview) "Resume review" else "Continue") },
                icon = {
                    Icon(
                        Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp)
                    )
                },
                interactionSource = continueInteractionSource,
                border = BorderStroke(
                    if (continuePressed) 2.dp else 1.5.dp,
                    if (continuePressed) Color(0xFFFFB300) else MaterialTheme.colorScheme.primary.copy(alpha = pulseAlpha)
                ),
                colors = SuggestionChipDefaults.suggestionChipColors(
                    containerColor = if (continuePressed) Color(0xFFFFD54F).copy(alpha = continueHoldPulse) else MaterialTheme.colorScheme.primaryContainer.copy(alpha = pulseAlpha * 0.6f),
                    labelColor = if (continuePressed) Color(0xFF3E2723) else MaterialTheme.colorScheme.onPrimaryContainer,
                    iconContentColor = if (continuePressed) Color(0xFF3E2723) else MaterialTheme.colorScheme.onPrimaryContainer
                )
            )
        }
    }
}

@Composable
private fun suggestionHoldPulseAlpha(pressed: Boolean): Float {
    if (!pressed) return 1f
    val transition = rememberInfiniteTransition(label = "suggestionHoldPulse")
    val pulse by transition.animateFloat(
        initialValue = 0.58f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 420, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "suggestionHoldPulseAlpha"
    )
    return pulse
}
