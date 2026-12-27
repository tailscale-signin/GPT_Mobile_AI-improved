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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ReplySuggestions(
    contentIdentity: Any,
    displayedText: String,
    replyPrompt: String,
    eligible: Boolean,
    completed: Boolean,
    onContinueClick: (() -> Unit)?,
    onActionClick: ((String) -> Unit)?,
    startHighlight: (String, String) -> Unit,
    reverseHighlight: () -> Unit,
    effort: IntelligenceEffort? = null
) {
    val canContinue = eligible && onContinueClick != null
    val canSuggest = eligible && onActionClick != null
    // Reset the result immediately on a tab, revision or turn change. Parsing never runs per streamed token.
    val choices = if (canContinue || canSuggest) {
        var current by remember(contentIdentity, displayedText, replyPrompt, canContinue, canSuggest, completed, effort) {
            mutableStateOf(ReplyChoices())
        }
        LaunchedEffect(contentIdentity, displayedText, replyPrompt, canContinue, canSuggest, completed, effort) {
            current = withContext(Dispatchers.Default) {
                ChatResponseActionParser.choices(displayedText, replyPrompt, completed, canContinue, canSuggest, effort)
            }
        }
        current
    } else {
        ReplyChoices()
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
    var dismissed by rememberSaveable(contentIdentity) { mutableStateOf(false) }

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

                LaunchedEffect(chipInteractionSource, action) {
                    chipInteractionSource.interactions.collect { interaction ->
                        when (interaction) {
                            is PressInteraction.Press -> {
                                startHighlight(action.label, action.actionPrompt)
                            }
                            is PressInteraction.Release, is PressInteraction.Cancel -> {
                                reverseHighlight()
                            }
                        }
                    }
                }

                val foreground = when {
                    chipPressed -> Color(0xFF3E2723)
                    batch -> MaterialTheme.colorScheme.onPrimaryContainer
                    else -> MaterialTheme.colorScheme.onSecondaryContainer
                }
                AssistChip(
                    modifier = Modifier.widthIn(max = 300.dp).semantics { contentDescription = action.actionPrompt },
                    enabled = !dismissed && canSuggest,
                    onClick = {
                        if (dismissed || !canSuggest) return@AssistChip
                        dismissed = true
                        onActionClick(action.actionPrompt)
                    },
                    label = {
                        Text(
                            text = action.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp)
                        )
                    },
                    interactionSource = chipInteractionSource,
                    colors = AssistChipDefaults.assistChipColors(
                        containerColor = when {
                            chipPressed -> Color(0xFFFFD54F).copy(alpha = chipPulse)
                            batch -> MaterialTheme.colorScheme.primaryContainer
                            else -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                        },
                        labelColor = foreground,
                        leadingIconContentColor = foreground
                    ),
                    border = BorderStroke(
                        if (chipPressed) 2.dp else 1.dp,
                        if (chipPressed) Color(0xFFFFB300) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                    )
                )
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

        LaunchedEffect(continueInteractionSource) {
            continueInteractionSource.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> startHighlight("continue", "continue")
                    is PressInteraction.Release, is PressInteraction.Cancel -> reverseHighlight()
                }
            }
        }

        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.End) {
            SuggestionChip(
                enabled = isContinueVisible,
                onClick = {
                    if (dismissed || !canContinue) return@SuggestionChip
                    dismissed = true
                    onContinueClick()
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
