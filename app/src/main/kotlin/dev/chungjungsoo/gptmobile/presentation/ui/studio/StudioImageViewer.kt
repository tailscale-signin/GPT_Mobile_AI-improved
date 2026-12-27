package dev.chungjungsoo.gptmobile.presentation.ui.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.studio.StudioImage
import kotlin.math.roundToInt

internal data class StudioZoom(val scale: Float = 1f, val pan: Offset = Offset.Zero) {
    /** Anchor the touched point and clamp to the fitted bitmap, excluding its letterbox. */
    fun transform(size: IntSize, source: IntSize, factor: Float, focus: Offset = Offset.Unspecified, delta: Offset = Offset.Zero): StudioZoom {
        if (size.width <= 0 || size.height <= 0 || source.width <= 0 || source.height <= 0) return StudioZoom()
        if (!factor.isFinite() || factor <= 0f || !delta.isSpecified || !delta.x.isFinite() || !delta.y.isFinite()) return this
        val next = (scale * factor).coerceIn(1f, 6f)
        if (next == 1f) return StudioZoom()
        val anchor = if (focus.isSpecified && focus.x.isFinite() && focus.y.isFinite()) {
            focus - Offset(size.width / 2f, size.height / 2f)
        } else {
            Offset.Zero
        }
        val movement = (pan - anchor) * (next / scale) + anchor + delta
        val fit = minOf(size.width.toFloat() / source.width, size.height.toFloat() / source.height)
        val x = ((source.width * fit * next - size.width) / 2f).coerceAtLeast(0f)
        val y = ((source.height * fit * next - size.height) / 2f).coerceAtLeast(0f)
        val panX = if (x > 0f) movement.x.coerceIn(-x, x) else 0f
        val panY = if (y > 0f) movement.y.coerceIn(-y, y) else 0f
        return StudioZoom(next, Offset(panX, panY))
    }
}

@Composable
internal fun StudioImageViewer(image: StudioImage, privateMode: Boolean, onClose: () -> Unit) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            securePolicy = if (privateMode) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit
        )
    ) {
        val view = LocalView.current
        DisposableEffect(view) {
            // This is the dialog's own window. The underlying chat keeps its own bar policy.
            val window = (view.parent as? DialogWindowProvider)?.window
            val bars = window?.let { WindowInsetsControllerCompat(it, view) }
            bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars?.hide(WindowInsetsCompat.Type.systemBars())
            onDispose { bars?.show(WindowInsetsCompat.Type.systemBars()) }
        }
        var controls by remember { mutableStateOf(true) }
        var size by remember { mutableStateOf(IntSize.Zero) }
        var zoom by remember { mutableStateOf(StudioZoom()) }
        val source = IntSize(image.width, image.height)
        val transform = rememberTransformableState { centroid, scale, delta, _ ->
            zoom = zoom.transform(size, source, scale, centroid, delta)
        }
        Box(Modifier.fillMaxSize().background(Color.Black).testTag("studio.fullscreen")) {
            StudioPreview(
                image.path,
                image.request.prompt,
                Modifier.matchParentSize().onSizeChanged {
                    size = it
                    zoom = StudioZoom()
                }.transformable(transform).pointerInput(source) {
                    detectTapGestures(
                        onTap = { controls = !controls },
                        onDoubleTap = { focus ->
                            zoom = if (zoom.scale == 1f) zoom.transform(size, source, 2.5f, focus) else StudioZoom()
                        }
                    )
                }.semantics {
                    onClick(if (controls) "Hide viewer controls" else "Show viewer controls") {
                        controls = !controls
                        true
                    }
                }.graphicsLayer {
                    scaleX = zoom.scale
                    scaleY = zoom.scale
                    translationX = zoom.pan.x
                    translationY = zoom.pan.y
                },
                edge = 2048
            )
            if (controls) {
                val background = Modifier.background(Color.Black.copy(alpha = 0.76f), CircleShape)
                Box(Modifier.fillMaxSize().safeDrawingPadding().padding(14.dp)) {
                    IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopStart).then(background).size(48.dp)) {
                        Icon(Icons.Rounded.Close, "Exit full screen", tint = Color.White)
                    }
                    Box(Modifier.align(Alignment.TopEnd).then(background)) {
                        StudioExport(image, tint = Color.White)
                    }
                    Row(
                        Modifier.align(Alignment.BottomCenter).then(background),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { zoom = zoom.transform(size, source, (zoom.scale - 0.5f) / zoom.scale) }, enabled = zoom.scale > 1f) {
                            Icon(Icons.Rounded.Remove, "Zoom out", tint = if (zoom.scale > 1f) Color.White else Color.Gray)
                        }
                        Box(
                            Modifier.size(78.dp, 48.dp).clickable(onClickLabel = "Fit to screen") { zoom = StudioZoom() },
                            contentAlignment = Alignment.Center
                        ) {
                            Text("${(zoom.scale * 100).roundToInt()}%", color = Color.White)
                        }
                        IconButton(onClick = { zoom = zoom.transform(size, source, (zoom.scale + 0.5f) / zoom.scale) }, enabled = zoom.scale < 6f) {
                            Icon(Icons.Rounded.Add, "Zoom in", tint = if (zoom.scale < 6f) Color.White else Color.Gray)
                        }
                    }
                }
            }
        }
    }
}
