package dev.chungjungsoo.gptmobile.presentation.ui.studio

import android.content.pm.PackageManager
import android.os.Build
import android.view.ViewTreeObserver
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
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
import dev.chungjungsoo.gptmobile.studio.StudioRoute

private const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

@Composable
internal fun StudioQuickPopup(
    anchor: ComposerOverlayAnchor,
    expanded: Boolean,
    form: StudioForm,
    session: StudioSession,
    privateMode: Boolean,
    onChange: (StudioForm) -> Unit,
    onDismiss: () -> Unit,
    onLoad: ((StudioRoute?) -> Unit)? = null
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
        label = "Image settings popup"
    )
    if (!expanded && progress == 0f) return

    val context = LocalContext.current
    val owner = remember { session.sheet }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (expanded && !privateMode && session.sheet === owner) {
            if (granted) session.load(StudioRoute.GATEWAY) else session.error = "Allow local network access to use Windows Gateway."
        }
    }
    fun load(route: StudioRoute?) {
        val restricted = Build.VERSION.SDK_INT >= 37 && context.checkSelfPermission(LOCAL_NETWORK_PERMISSION) != PackageManager.PERMISSION_GRANTED
        when {
            !expanded -> Unit
            onLoad != null -> onLoad(if (privateMode) StudioRoute.DEVICE else route)
            privateMode || (restricted && route == null) -> session.load(StudioRoute.DEVICE)
            restricted && route == StudioRoute.GATEWAY -> ask.launch(LOCAL_NETWORK_PERMISSION)
            else -> session.load(route)
        }
    }
    LaunchedEffect(expanded, privateMode) {
        if (expanded && onLoad == null) load(form.route)
    }

    val keyboard = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val focusable = remember { keyboard }
    var page by remember(privateMode) { mutableStateOf(QuickPage.MAIN) }
    fun close() {
        if (!expanded) return
        onDismiss()
        if (focusable) anchor.restoreEditorFocus()
    }
    fun back() {
        if (page == QuickPage.MAIN) close() else page = QuickPage.MAIN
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
        StudioAnchoredPanel(anchor, progress, ::close, ::back) {
            StudioQuickPanel(
                form = form,
                privateMode = privateMode,
                models = session.models,
                loading = session.fetching,
                error = session.error,
                page = page,
                onPage = { page = it },
                onLoad = ::load,
                onChange = { if (expanded) onChange(it) },
                onDismiss = ::close
            )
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
                .testTag("studio.quick.outside")
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = "Close image settings",
                    onClick = onDismiss
                )
        )
        val target = anchor.bounds
        if (origin == Offset.Unspecified || target.width <= 0f) return@BoxWithConstraints
        val top = WindowInsets.safeDrawing.getTop(density) + with(density) { 8.dp.roundToPx() }
        val bottom = (target.top - origin.y).toInt().coerceAtMost(constraints.maxHeight) - with(density) { 9.dp.roundToPx() }
        if (bottom <= top) return@BoxWithConstraints
        val width = target.width.toInt().coerceIn(1, constraints.maxWidth)
        val left = (target.left - origin.x).toInt().coerceIn(0, constraints.maxWidth - width)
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
                    .testTag("studio.quick.panel")
                    .semantics { paneTitle = "Image settings" }
            ) { content() }
        }
    }
}
