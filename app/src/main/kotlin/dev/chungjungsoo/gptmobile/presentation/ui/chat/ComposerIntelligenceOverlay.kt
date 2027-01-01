package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.view.ViewTreeObserver
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.TravelExplore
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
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
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.ui.voice.voiceMotionEnabled
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

@Stable
internal class ComposerOverlayAnchor {
    var bounds by mutableStateOf(Rect.Zero)
    var radius by mutableStateOf(28.dp)
    var open by mutableStateOf(false)
    var restoreEditorFocus: () -> Unit = {}
    var onEditorKey: ((KeyEvent) -> Unit)? = null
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
    IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED -> Icons.Rounded.Psychology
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
    // Changing window focusability mid-gesture can discard the first pointer click
    // after keyboard navigation. Choose it once per opening and preserve the IME.
    val inputMode = LocalInputModeManager.current
    val keyboardInput = remember { inputMode.inputMode == InputMode.Keyboard }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val haptic = rememberAppHaptic()
    val select: (IntelligenceEffort) -> Unit = {
        if (!closing && it != pending) {
            haptic(AppHaptic.NAVIGATION)
            pending = it
            adjusted = true
        }
    }
    val title = stringResource(R.string.composer_intelligence_title)
    // The touch popup intentionally keeps IME focus in the activity window.
    val hostMotion = voiceMotionEnabled() && !LocalReadingComfort.current.reduceDecorativeEffects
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
    fun confirmKey(event: KeyEvent): Boolean {
        if (event.key != Key.Enter && event.key != Key.Escape) return false
        if (event.type == KeyEventType.KeyUp) confirm()
        return true
    }
    androidx.compose.runtime.SideEffect {
        // A touch-opened popup leaves the editor focused, even when hardware keys follow.
        anchor.onEditorKey = { event ->
            if (!confirmKey(event) && !keyboardInput && event.type == KeyEventType.KeyDown) {
                val levels = IntelligenceEffort.availableLevels(ultraEnabled)
                event.key.intelligenceStop(levels.indexOf(pending), levels.lastIndex, rtl)?.let { select(levels[it]) }
            }
        }
    }
    DisposableEffect(anchor) { onDispose { anchor.onEditorKey = null } }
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
                .onPreviewKeyEvent(::confirmKey),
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
                val motion = if (keyboardInput) voiceMotionEnabled() && !LocalReadingComfort.current.reduceDecorativeEffects else hostMotion
                val outline by animateColorAsState(
                    when (pending) {
                        IntelligenceEffort.PRO -> proSliderColor(colors.surface)
                        IntelligenceEffort.ULTRA -> ultraPurple(colors.surface)
                        else -> colors.focusedOutline
                    },
                    tween(if (motion) 380 else 0),
                    label = "Selected effort outline"
                )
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
                        .border(1.dp, outline, RoundedCornerShape(anchor.radius))
                        .pointerInput(Unit) { detectTapGestures(onTap = {}) }
                        .testTag("chat_intelligence_panel")
                        .semantics { paneTitle = title }
                ) {
                    VisualIntelligenceSlider(
                        pending,
                        enabled = !closing,
                        colors = colors,
                        keyboardInput = keyboardInput,
                        motionEnabled = motion,
                        onChange = select
                    )
                }
            }
        }
    }
}

@Composable
private fun VisualIntelligenceSlider(
    effort: IntelligenceEffort,
    enabled: Boolean,
    colors: ComposerColors,
    keyboardInput: Boolean,
    motionEnabled: Boolean,
    onChange: (IntelligenceEffort) -> Unit
) {
    val sliderLabel = stringResource(R.string.composer_intelligence_title)
    val sliderFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        // Reserve space above the track for the glints. At large font scales keep the active
        // title and full hit target rather than clipping six captions in a one-line composer.
        val scale = LocalDensity.current.fontScale
        val titleHeight = (22f * scale).dp.coerceAtLeast(21.dp)
        val compact = maxHeight < titleHeight + (36f * scale).dp + 76.dp
        val labelHeight = (if (compact) 22f * scale + 3f else 32f * scale + 4f).dp
        val showTitle = maxHeight >= titleHeight + 48.dp
        val showStops = maxWidth >= (240f * scale).dp && maxHeight >= titleHeight + 48.dp + labelHeight
        val available = maxHeight - (if (showTitle) titleHeight else 0.dp) - (if (showStops) labelHeight else 0.dp)
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
            if (showTitle) IntelligenceSliderTitle(effort, colors.surface, motionEnabled)
            IntelligenceSlider(
                effort = effort,
                onSelect = onChange,
                enabled = enabled,
                motionEnabled = motionEnabled,
                modifier = Modifier.heightIn(max = available.coerceAtLeast(48.dp)).focusRequester(sliderFocus)
                    .focusProperties { canFocus = keyboardInput }
                    .testTag("chat_intelligence_slider")
                    .semantics { contentDescription = sliderLabel }
            )
            // BoxWithConstraints attaches its children at measure time. Request focus in
            // that same composition so a hardware keyboard cannot outrun the target.
            LaunchedEffect(keyboardInput) {
                if (keyboardInput) sliderFocus.requestFocus()
            }
            if (showStops) {
                IntelligenceSliderLabels(effort, colors.surface, enabled, motionEnabled, "chat_effort_setting_", onChange, compact)
            }
        }
    }
}
