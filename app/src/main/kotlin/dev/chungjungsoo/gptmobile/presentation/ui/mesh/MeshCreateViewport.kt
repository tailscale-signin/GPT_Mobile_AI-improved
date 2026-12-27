package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.app.ActivityManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.studio.mesh.ScoutSample
import dev.chungjungsoo.gptmobile.studio.mesh.fitPreviewGeometry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

@Composable
internal fun MeshCreateViewport(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val supported = remember(context) {
        val manager = context.getSystemService(ActivityManager::class.java)
        (manager?.deviceConfigurationInfo?.reqGlEsVersion ?: 0) >= 0x30000
    }
    var failed by remember { mutableStateOf(false) }
    val preview by produceState<MeshPreview?>(null, supported) {
        if (supported) {
            value = withContext(Dispatchers.Default) {
                val scene = ScoutSample.scene()
                MeshPreview(scene, emptyList(), scene.fitPreviewGeometry())
            }
        }
    }
    val model = preview
    BoxWithConstraints(modifier.fillMaxWidth().testTag("mesh.create.viewport"), contentAlignment = Alignment.Center) {
        val frame = Modifier.fillMaxWidth().height((maxWidth * .75f).coerceIn(220.dp, 376.dp))
        when {
            !supported || failed -> Text(
                if (failed) "Sample preview unavailable" else "The 3D sample requires OpenGL ES 3.0",
                Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            model == null -> Box(frame, contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            else -> MeshCreateControls(frame) { placement, camera ->
                MeshSampleSurface(model, camera, placement) { failed = true }
            }
        }
    }
}

@Composable
internal fun MeshCreateControls(frame: Modifier, surface: @Composable (Modifier, MeshCamera) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var playing by rememberSaveable { mutableStateOf(false) }
    var mode by rememberSaveable { mutableStateOf(MeshShading.Material) }
    var yaw by rememberSaveable { mutableFloatStateOf(-28f) }
    var tilt by rememberSaveable { mutableFloatStateOf(9f) }
    var zoom by rememberSaveable { mutableFloatStateOf(1.5f) }
    var visible by remember { mutableStateOf(false) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val active = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(playing, active, visible) {
        if (playing && active && visible) {
            var last = withFrameNanos { it }
            while (isActive) {
                val now = withFrameNanos { it }
                if (now - last >= 30_000_000L) {
                    yaw = (yaw + (now - last).coerceAtMost(100_000_000L) * 24e-9f) % 360f
                    last = now
                }
            }
        }
    }
    fun move(yawDelta: Float, tiltDelta: Float = 0f, scale: Float = 1f): Boolean {
        playing = false
        yaw = (yaw + yawDelta) % 360f
        tilt = (tilt + tiltDelta).coerceIn(-90f, 90f)
        zoom = (zoom * scale).coerceIn(.4f, 6f)
        return true
    }
    fun reset() {
        playing = false
        yaw = -28f
        tilt = 9f
        zoom = 1.5f
    }

    val colors = MaterialTheme.colorScheme
    val base = colors.surface.copy(alpha = 1f)
    val chip = colors.onSurface.copy(alpha = .05f).compositeOver(base).copy(alpha = .91f)
    val control = Modifier.background(chip, CircleShape).border(1.dp, colors.outlineVariant, CircleShape)
    val stage: @Composable (Modifier) -> Unit = { placement ->
        Box(
            placement.clipToBounds().background(base).onGloballyPositioned { visible = !it.boundsInWindow().isEmpty },
            contentAlignment = Alignment.Center
        ) {
            SampleFloor(Modifier.matchParentSize())
            if (active) surface(Modifier.align(Alignment.TopCenter).fillMaxWidth().fillMaxHeight(.87f), MeshCamera(yaw, tilt, zoom, shading = mode))
            // Leave the sides available for scrolling the creation sheet with one finger.
            Box(
                Modifier.fillMaxHeight().fillMaxWidth(if (expanded) 1f else .72f).testTag("mesh.sample.orbit")
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, scale, _ ->
                            move(pan.x * 180f / size.width, pan.y * 180f / size.height, scale)
                        }
                    }
                    .pointerInput(Unit) { detectTapGestures(onDoubleTap = { reset() }) }
                    .semantics {
                        contentDescription = "Scout sample. Drag to rotate, pinch to zoom or double tap to reset."
                        customActions = listOf(
                            CustomAccessibilityAction("Rotate left") { move(-30f) },
                            CustomAccessibilityAction("Rotate right") { move(30f) },
                            CustomAccessibilityAction("Tilt up") { move(0f, -20f) },
                            CustomAccessibilityAction("Tilt down") { move(0f, 20f) },
                            CustomAccessibilityAction("Zoom in") { move(0f, scale = 1.5f) },
                            CustomAccessibilityAction("Zoom out") { move(0f, scale = 1f / 1.5f) },
                            CustomAccessibilityAction("Reset view") {
                                reset()
                                true
                            }
                        )
                    }
            )
            Row(
                Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(Modifier.weight(1f)) {
                    var open by remember { mutableStateOf(false) }
                    Box(
                        Modifier.testTag("mesh.sample.shading").clickable(role = Role.Button) { open = true }.height(48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            Modifier.then(control).padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Rounded.Contrast, null, Modifier.size(16.dp), tint = colors.onSurface)
                            Text(mode.label, Modifier.weight(1f, fill = false), color = colors.onSurface, style = MaterialTheme.typography.bodySmall)
                            Icon(Icons.Rounded.ExpandMore, null, Modifier.size(16.dp), tint = colors.onSurface)
                        }
                    }
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = base) {
                        for (item in listOf(MeshShading.Material, MeshShading.Clay, MeshShading.Wireframe)) {
                            DropdownMenuItem(
                                text = { Text(item.label) },
                                modifier = Modifier.testTag("mesh.sample." + item.name).semantics { selected = item == mode },
                                trailingIcon = { if (item == mode) Icon(Icons.Rounded.Check, null) },
                                onClick = {
                                    mode = item
                                    open = false
                                }
                            )
                        }
                    }
                }
                if (expanded) {
                    IconButton(onClick = ::reset, modifier = Modifier.testTag("mesh.sample.reset")) {
                        Icon(Icons.Rounded.RestartAlt, "Reset view", control.padding(10.dp).size(20.dp), tint = colors.onSurface)
                    }
                }
                IconButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("mesh.sample.expand")) {
                    Icon(
                        if (expanded) Icons.Rounded.CloseFullscreen else Icons.Rounded.OpenInFull,
                        if (expanded) "Exit full screen" else "Expand sample",
                        control.padding(10.dp).size(20.dp),
                        tint = colors.onSurface
                    )
                }
            }
            Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                MeshAxes(yaw, tilt)
                Text(
                    if (playing) "Sample · Spinning" else "Sample · Drag to rotate",
                    Modifier.widthIn(max = 188.dp).weight(1f, fill = false).background(chip, CircleShape).padding(horizontal = 9.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    color = colors.onSurfaceVariant
                )
                Box(
                    Modifier.size(48.dp).testTag("mesh.sample.spin").toggleable(playing, role = Role.Switch) { playing = it },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (playing) Icons.Rounded.Pause else Icons.AutoMirrored.Rounded.RotateRight,
                        if (playing) "Pause spin" else "Spin sample",
                        control.padding(10.dp).size(20.dp),
                        tint = colors.onSurface
                    )
                }
            }
        }
    }
    if (expanded) {
        Box(frame)
        Dialog(onDismissRequest = { expanded = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            stage(Modifier.fillMaxSize().background(base).safeDrawingPadding())
        }
    } else {
        stage(frame)
    }
}

@Composable
private fun SampleFloor(modifier: Modifier) {
    val tint = MaterialTheme.colorScheme.primary
    Canvas(modifier) {
        val side = minOf(size.width, size.height * .87f)
        val mid = Offset(center.x, size.height * .435f)
        val floor = mid + Offset(0f, side * .45f)
        val line = .8.dp.toPx()
        drawCircle(Brush.radialGradient(listOf(tint.copy(alpha = .22f), tint.copy(alpha = 0f)), mid, side * .85f), side * .85f, mid)
        for (i in -12..12) {
            val origin = floor + Offset(i * side * .107f, 0f)
            for (slope in listOf(-.04f, .09f)) {
                val delta = Offset(side * 1.3f, side * slope)
                drawLine(tint.copy(alpha = .07f), origin - delta, origin + delta, line)
            }
        }
        val ring = Size(side * .88f, side * .18f)
        fun oval(dimensions: Size, alpha: Float, stroke: Stroke) {
            drawOval(tint.copy(alpha = alpha), floor - Offset(dimensions.width, dimensions.height) * .5f, dimensions, style = stroke)
        }
        oval(ring, .58f, Stroke(line))
        oval(ring * 1.11f, .3f, Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))))
    }
}
