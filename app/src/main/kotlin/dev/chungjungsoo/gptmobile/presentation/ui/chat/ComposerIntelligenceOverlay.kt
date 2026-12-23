package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.view.ViewTreeObserver
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onLayoutRectChanged
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.presentation.common.AppHaptic
import dev.chungjungsoo.gptmobile.presentation.common.rememberAppHaptic
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

@Stable
internal class ComposerOverlayAnchor {
    var bounds by mutableStateOf(Rect.Zero)
    var radius by mutableStateOf(28.dp)
    var open by mutableStateOf(false)
    var restoreEditorFocus: () -> Unit = {}
    var confirmSelection: (() -> Unit)? = null
    var coordinates: LayoutCoordinates? = null

    fun refresh() {
        val placed = coordinates?.takeIf { it.isAttached } ?: return
        bounds = Rect(placed.positionOnScreen(), placed.size.toSize())
    }
}

/** The IME can move either window without changing a node's coordinates inside its parent.
 * Track both screen origins without the default debounce, preserving the full, unclipped size. */
private fun Modifier.trackScreenBounds(onBounds: (Rect) -> Unit): Modifier =
    onLayoutRectChanged(throttleMillis = 0, debounceMillis = 0) { layout ->
        val position = layout.positionInScreen
        onBounds(
            Rect(
                Offset(position.x.toFloat(), position.y.toFloat()),
                Size(layout.width.toFloat(), layout.height.toFloat())
            )
        )
    }

internal fun Modifier.trackComposerAnchor(anchor: ComposerOverlayAnchor): Modifier =
    onPlaced { anchor.coordinates = it }.trackScreenBounds { anchor.bounds = it }

/**
 * A window can settle or move after its content was laid out, and layout callbacks do not report
 * that. Read screen positions again before each frame; unchanged values cause no recomposition.
 */
@Composable
private fun RefreshBeforeDraw(refresh: () -> Unit) {
    val view = LocalView.current
    val latest by rememberUpdatedState(refresh)
    DisposableEffect(view) {
        val listener = ViewTreeObserver.OnPreDrawListener {
            latest()
            true
        }
        view.viewTreeObserver.addOnPreDrawListener(listener)
        onDispose { view.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(listener) }
    }
}

internal val LocalComposerOverlayAnchor = staticCompositionLocalOf<ComposerOverlayAnchor?> { null }

internal fun IntelligenceEffort.composerTitle(): String = if (this == IntelligenceEffort.PRO) "PRO" else title

internal fun IntelligenceEffort.composerIcon() = when (this) {
    IntelligenceEffort.INSTANT -> Icons.Rounded.Bolt
    IntelligenceEffort.FAST -> Icons.Rounded.Speed
    IntelligenceEffort.BALANCED -> Icons.Rounded.Psychology
    IntelligenceEffort.DEEP -> Icons.Rounded.TravelExplore
    IntelligenceEffort.PRO, IntelligenceEffort.ULTRA -> Icons.Rounded.AutoAwesome
}

/** A separate non-focusable touch window leaves the editor's IME session intact. */
@Composable
internal fun ComposerIntelligenceOverlay(
    anchor: ComposerOverlayAnchor,
    initial: IntelligenceEffort,
    onSelect: (IntelligenceEffort) -> Unit,
    onClosed: () -> Unit
) {
    val ultraEnabled = LocalUltraEnabled.current
    var pending by remember(initial, ultraEnabled) { mutableStateOf(initial.availableWhen(ultraEnabled)) }
    var adjusted by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    val opacity = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val colors = rememberComposerColors()
    val density = LocalDensity.current
    val keyboardInput = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val title = stringResource(R.string.composer_intelligence_title)
    val outsideLabel = stringResource(R.string.composer_intelligence_confirm_outside)
    val confirm: () -> Unit = {
        if (!closing) {
            closing = true
            // Opening and closing an inherited profile setting does not create an override.
            if (adjusted) onSelect(pending)
            scope.launch {
                opacity.animateTo(0f, tween(220))
                onClosed()
                if (keyboardInput) anchor.restoreEditorFocus()
            }
        }
    }
    androidx.compose.runtime.SideEffect { anchor.confirmSelection = confirm }
    androidx.compose.runtime.DisposableEffect(anchor) { onDispose { anchor.confirmSelection = null } }
    LaunchedEffect(Unit) { opacity.animateTo(1f, tween(220)) }
    BackHandler(enabled = !closing, onBack = confirm)
    RefreshBeforeDraw(anchor::refresh)
    Popup(
        popupPositionProvider = remember {
            object : PopupPositionProvider {
                override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize) = IntOffset.Zero
            }
        },
        onDismissRequest = confirm,
        properties = PopupProperties(
            focusable = keyboardInput,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            clippingEnabled = false
        )
    ) {
        // Activity and popup have different window origins. Use the shared screen space.
        var popupOrigin by remember { mutableStateOf(Offset.Unspecified) }
        val popupCoordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
        RefreshBeforeDraw {
            popupCoordinates[0]?.takeIf { it.isAttached }?.let { popupOrigin = it.positionOnScreen() }
            anchor.refresh()
        }
        Box(
            Modifier.fillMaxSize().onPlaced { popupCoordinates[0] = it }.trackScreenBounds { popupOrigin = it.topLeft }
                .onPreviewKeyEvent {
                    if (it.key == androidx.compose.ui.input.key.Key.Enter || it.key == androidx.compose.ui.input.key.Key.Escape) {
                        if (it.type == androidx.compose.ui.input.key.KeyEventType.KeyUp) confirm()
                        true
                    } else {
                        false
                    }
                },
            contentAlignment = androidx.compose.ui.AbsoluteAlignment.TopLeft
        ) {
            Box(
                Modifier.fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.60f * opacity.value))
                    .testTag("chat_intelligence_scrim")
                    .semantics { contentDescription = outsideLabel }
                    .clickable(indication = null, interactionSource = remember { MutableInteractionSource() }, onClick = confirm)
            )
            val bounds = anchor.bounds
            if (popupOrigin != Offset.Unspecified && bounds.width > 0f && bounds.height > 0f) {
                Box(
                    Modifier
                        .absoluteOffset { IntOffset((bounds.left - popupOrigin.x).roundToInt(), (bounds.top - popupOrigin.y).roundToInt()) }
                        // The IME may temporarily make the popup smaller than the
                        // composer. Preserve the anchor's measured dimensions.
                        .wrapContentSize(align = androidx.compose.ui.AbsoluteAlignment.TopLeft, unbounded = true)
                        .width(with(density) { bounds.width.toDp() })
                        .height(with(density) { bounds.height.toDp() })
                        .graphicsLayer { alpha = opacity.value }
                        .clip(RoundedCornerShape(anchor.radius))
                        .background(colors.surface)
                        .border(1.dp, colors.focusedOutline, RoundedCornerShape(anchor.radius))
                        .pointerInput(Unit) { detectTapGestures(onTap = {}) }
                        .testTag("chat_intelligence_panel")
                        .semantics { paneTitle = title }
                ) {
                    VisualIntelligenceSlider(
                        pending,
                        enabled = !closing,
                        colors = colors,
                        keyboardInput = keyboardInput,
                        onChange = {
                            pending = it
                            adjusted = true
                        }
                    )
                }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun VisualIntelligenceSlider(
    effort: IntelligenceEffort,
    enabled: Boolean,
    colors: ComposerColors,
    keyboardInput: Boolean,
    onChange: (IntelligenceEffort) -> Unit
) {
    val ultraEnabled = LocalUltraEnabled.current
    val levels = IntelligenceEffort.availableLevels(ultraEnabled)
    val activeColor = ultraSliderColor(effort, colors.accent, colors.surface)
    val haptic = rememberAppHaptic()
    val select: (IntelligenceEffort) -> Unit = {
        if (it != effort) haptic(AppHaptic.NAVIGATION)
        onChange(it)
    }
    val sliderLabel = stringResource(R.string.composer_intelligence_title)
    val sliderFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(keyboardInput) {
        if (keyboardInput) sliderFocus.requestFocus()
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 6.dp)) {
        val descriptionVisible = maxHeight >= 136.dp
        val stopsVisible = maxWidth >= 200.dp && maxHeight >= 80.dp
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
            androidx.compose.animation.Crossfade(targetState = effort, animationSpec = tween(150), label = "intelligenceLevel") { selected ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    Icon(
                        selected.composerIcon(),
                        null,
                        Modifier.size(20.dp)
                            .then(if (selected == IntelligenceEffort.PRO) Modifier.background(ProTint, CircleShape) else Modifier),
                        activeColor
                    )
                    Text(
                        selected.composerTitle(),
                        Modifier.padding(start = 6.dp)
                            .then(
                                if (selected == IntelligenceEffort.PRO) {
                                    Modifier.background(ProTint, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 2.dp)
                                } else {
                                    Modifier
                                }
                            ),
                        style = MaterialTheme.typography.titleMedium,
                        color = if (selected == IntelligenceEffort.PRO) ProNavy else colors.text,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (descriptionVisible) {
                androidx.compose.animation.Crossfade(targetState = effort, animationSpec = tween(150), label = "intelligenceSummary") { selected ->
                    Text(
                        stringResource(
                            when (selected) {
                                IntelligenceEffort.INSTANT -> R.string.composer_effort_instant_summary
                                IntelligenceEffort.FAST -> R.string.composer_effort_fast_summary
                                IntelligenceEffort.BALANCED -> R.string.composer_effort_high_summary
                                IntelligenceEffort.DEEP -> R.string.composer_effort_extra_high_summary
                                IntelligenceEffort.PRO -> R.string.composer_effort_pro_summary
                                IntelligenceEffort.ULTRA -> R.string.ultra_slider_summary
                            }
                        ),
                        Modifier.fillMaxWidth(),
                        color = colors.placeholder,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Slider(
                value = effort.ordinal.toFloat(),
                onValueChange = { select(IntelligenceEffort.fromSlider(it.roundToInt(), ultraEnabled)) },
                valueRange = 0f..levels.lastIndex.toFloat(),
                steps = levels.size - 2,
                enabled = enabled,
                colors = SliderDefaults.colors(thumbColor = activeColor, activeTrackColor = activeColor, inactiveTrackColor = colors.outline),
                modifier = Modifier.fillMaxWidth().height(48.dp)
                    .ultraStars(effort, ultraPurple(colors.surface), ultraEnabled && enabled)
                    .focusRequester(sliderFocus)
                    .focusProperties { canFocus = keyboardInput }
                    .testTag("chat_intelligence_slider")
                    .semantics {
                        contentDescription = sliderLabel
                        stateDescription = effort.composerTitle()
                    },
                thumb = {
                    Box(
                        Modifier.size(24.dp).shadow(6.dp, CircleShape)
                            .background(activeColor, CircleShape).border(2.dp, colors.text, CircleShape)
                    )
                },
                track = {
                    Canvas(Modifier.fillMaxWidth().height(20.dp)) {
                        val fraction = effort.ordinal.toFloat() / levels.lastIndex
                        val rtl = layoutDirection == LayoutDirection.Rtl
                        fun x(f: Float) = size.width * if (rtl) 1f - f else f
                        val y = size.height * 0.65f
                        drawLine(colors.outline, Offset(0f, y), Offset(size.width, y), 6.dp.toPx(), StrokeCap.Round)
                        if (effort == IntelligenceEffort.PRO) {
                            drawLine(ProTint, Offset(x(0f), y), Offset(x(fraction), y), 9.dp.toPx(), StrokeCap.Round)
                        }
                        drawLine(
                            Brush.horizontalGradient(if (rtl) listOf(activeColor, colors.placeholder) else listOf(colors.placeholder, activeColor)),
                            Offset(x(0f), y),
                            Offset(x(fraction), y),
                            6.dp.toPx(),
                            StrokeCap.Round
                        )
                        repeat(33) { index ->
                            val f = index / 32f
                            drawLine(
                                if (f <= fraction) activeColor else colors.outline,
                                Offset(x(f), 1.dp.toPx()),
                                Offset(x(f), (2f + f * 4f).dp.toPx()),
                                2.dp.toPx(),
                                StrokeCap.Round
                            )
                        }
                    }
                }
            )
            if (stopsVisible) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    levels.forEach { level ->
                        Text(
                            level.composerTitle(),
                            Modifier.weight(1f).clip(RoundedCornerShape(6.dp))
                                .then(if (level == IntelligenceEffort.PRO) Modifier.background(ProTint) else Modifier)
                                .clickable(enabled = enabled) { select(level) }
                                .testTag("chat_effort_setting_${level.name.lowercase()}"),
                            color = when {
                                level == IntelligenceEffort.PRO -> ProNavy
                                level == IntelligenceEffort.ULTRA -> ultraPurple(colors.surface)
                                level == effort -> colors.text
                                else -> colors.placeholder
                            },
                            fontWeight = if (level == effort) FontWeight.Bold else FontWeight.Normal,
                            style = MaterialTheme.typography.labelSmall,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
