package dev.chungjungsoo.gptmobile.presentation.ui.studio

import android.view.ViewTreeObserver
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ComposerOverlayAnchor

/** Shared placement, motion, keyboard and dismissal for the two composer settings panels. */
@Composable
internal fun StudioPopupWindow(
    anchor: ComposerOverlayAnchor,
    expanded: Boolean,
    privateMode: Boolean,
    tagPrefix: String,
    title: String,
    onDismiss: () -> Unit,
    onBack: (() -> Unit)? = null,
    content: @Composable (close: () -> Unit) -> Unit
) {
    val motion = quickMotionEnabled()
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(expanded) { shown = expanded }
    val progress by animateFloatAsState(
        if (shown) 1f else 0f,
        tween(
            if (!motion) {
                0
            } else if (expanded) {
                220
            } else {
                180
            }
        ),
        label = "$title popup"
    )
    if (!expanded && progress == 0f) return

    val keyboard = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val focusable = remember { keyboard }
    // A non-focusable popup can receive zero IME insets while the activity's editor is typing.
    val keyboardHeight = WindowInsets.ime.getBottom(LocalDensity.current)
    val editorHeight = LocalWindowInfo.current.containerSize.height - keyboardHeight
    val visibleHeight = editorHeight.takeIf { keyboardHeight > 0 && it > 0 } ?: Int.MAX_VALUE
    fun close() {
        if (!expanded) return
        onDismiss()
        if (focusable) anchor.restoreEditorFocus()
    }
    fun back() {
        if (!expanded) return
        if (onBack != null) onBack() else close()
    }
    BackHandler(enabled = expanded, onBack = ::back)
    Popup(
        popupPositionProvider = StudioPopupOrigin,
        onDismissRequest = ::back,
        properties = PopupProperties(
            focusable = focusable,
            dismissOnClickOutside = false,
            clippingEnabled = false,
            securePolicy = if (privateMode) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit
        )
    ) {
        StudioAnchoredPanel(anchor, progress, ::close, ::back, tagPrefix, title, visibleHeight) {
            content(::close)
        }
    }
}

private object StudioPopupOrigin : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize) = IntOffset.Zero
}

/** Keep the composer and its IME session in the activity. The popup and activity
 * have independent window origins, even when the IME only translates a window. */
@Composable
internal fun StudioAnchoredPanel(
    anchor: ComposerOverlayAnchor,
    progress: Float,
    onDismiss: () -> Unit,
    onBack: () -> Unit,
    tagPrefix: String = "studio.quick",
    title: String = "Image settings",
    visibleHeight: Int = Int.MAX_VALUE,
    content: @Composable () -> Unit
) {
    val root = LocalView.current
    val density = LocalDensity.current
    val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    var origin by remember { mutableStateOf(Offset.Unspecified) }
    DisposableEffect(anchor, root) {
        val listener = ViewTreeObserver.OnPreDrawListener {
            coordinates[0]?.takeIf { it.isAttached }?.let { origin = it.positionOnScreen() }
            anchor.refresh()
            true
        }
        root.viewTreeObserver.addOnPreDrawListener(listener)
        onDispose { root.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(listener) }
    }
    BoxWithConstraints(
        Modifier.fillMaxSize().onPlaced { coordinates[0] = it }.onPreviewKeyEvent {
            if (it.key != Key.Escape) return@onPreviewKeyEvent false
            if (it.type == KeyEventType.KeyUp) onBack()
            true
        },
        contentAlignment = AbsoluteAlignment.TopLeft
    ) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = .07f * progress))
                .testTag("$tagPrefix.outside")
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = "Close ${title.replaceFirstChar(Char::lowercaseChar)}",
                    onClick = onDismiss
                )
        )
        val target = anchor.bounds
        if (origin == Offset.Unspecified || target.width <= 0f) return@BoxWithConstraints
        val insets = WindowInsets.safeDrawing
        val direction = LocalLayoutDirection.current
        val safeLeft = insets.getLeft(density, direction)
        val safeRight = constraints.maxWidth - insets.getRight(density, direction)
        val margin = with(density) { 8.dp.roundToPx() }
        val top = insets.getTop(density) + margin
        val safeBottom = minOf(visibleHeight, constraints.maxHeight - insets.getBottom(density)) - margin
        if (safeBottom <= top || safeRight <= safeLeft) return@BoxWithConstraints

        // A scrolled Research form can put the editor at the very top of the screen.
        // Let the scrollable panel overlap it when even the header and a row cannot fit.
        val above = (target.top - origin.y).toInt() - with(density) { 9.dp.roundToPx() }
        val minimum = with(density) { (155.dp * fontScale.coerceIn(1f, 1.5f)).roundToPx() }
        val bottom = if (above - top < minimum) safeBottom else minOf(above, safeBottom)
        val width = target.width.toInt().coerceIn(1, safeRight - safeLeft)
        val left = (target.left - origin.x).toInt().coerceIn(safeLeft, safeRight - width)
        Box(
            Modifier.absoluteOffset { IntOffset(left, top) }
                .width(with(density) { width.toDp() })
                .height(with(density) { (bottom - top).toDp() }),
            contentAlignment = AbsoluteAlignment.BottomLeft
        ) {
            Box(
                Modifier.graphicsLayer {
                    transformOrigin = TransformOrigin(.84f, 1f)
                    alpha = progress
                    translationY = 9.dp.toPx() * (1f - progress)
                    scaleX = .96f + .04f * progress
                    scaleY = scaleX
                }
                    .pointerInput(Unit) { detectTapGestures(onTap = {}) }
                    .testTag("$tagPrefix.panel")
                    .semantics { paneTitle = title }
            ) { content() }
        }
    }
}
