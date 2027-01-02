package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.app.ActivityManager
import android.opengl.GLSurfaceView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

private val meshDecoder = Dispatchers.IO.limitedParallelism(1)

@Composable
internal fun MeshViewer(
    file: File,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    inlineTools: Boolean = false,
    cache: MeshPreviewCache? = null,
    poster: (@Composable () -> Unit)? = null
) {
    key(file.path) {
        val context = LocalContext.current
        val supported = remember(context) {
            val manager = context.getSystemService(ActivityManager::class.java)
            (manager?.deviceConfigurationInfo?.reqGlEsVersion ?: 0) >= 0x30000
        }
        val result by produceState<Result<MeshPreview>?>(null, file, supported, cache) {
            if (supported) {
                value = try {
                    Result.success(withContext(meshDecoder) { cache?.open(file) ?: prepareMeshPreview(file) })
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    Result.failure(error)
                }
            }
        }
        var failed by remember { mutableStateOf(false) }
        val preview = result?.getOrNull()
        var presented by remember { mutableStateOf(false) }
        val unavailable = !supported || failed || result?.isFailure == true
        Box(modifier) {
            when {
                unavailable -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (poster != null) ViewportFrame(inlineTools) { poster() }
                    Text(
                        if (!supported) {
                            "3D preview requires OpenGL ES 3.0. You can still export the file."
                        } else {
                            "Preview unavailable. Export the model or try a smaller GLB with embedded textures."
                        }
                    )
                }
                preview == null -> ViewportFrame(inlineTools) {
                    if (poster == null) CircularProgressIndicator()
                }
                else -> MeshControls(preview, compact, inlineTools) { placement, camera ->
                    var embedded by remember(preview) { mutableStateOf(inlineTools) }
                    if (embedded) {
                        val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
                        if (lifecycle.isAtLeast(Lifecycle.State.STARTED)) {
                            MeshEmbeddedSurface(preview, camera, placement, sample = false, onPresented = { presented = true }) {
                                presented = false
                                embedded = false
                            }
                        }
                    } else {
                        MeshSurface(preview, placement, camera, onPresented = { presented = true }) { failed = true }
                    }
                }
            }
            if (inlineTools && presented && !unavailable) {
                Box(Modifier.matchParentSize().testTag("mesh.gateway.frame"))
            }
            if (inlineTools && poster != null && !unavailable) {
                MeshPoster(presented, poster)
            }
        }
    }
}

/** Retain the source through parsing, texture uploads and the first successful buffer swap. */
@Composable
internal fun MeshPoster(presented: Boolean, poster: @Composable () -> Unit) {
    AnimatedVisibility(visible = !presented, enter = EnterTransition.None, exit = fadeOut(tween(200))) {
        ViewportFrame(inline = true) {
            Box(
                Modifier.matchParentSize().background(MaterialTheme.colorScheme.surfaceContainerHigh).testTag("mesh.poster"),
                contentAlignment = Alignment.Center
            ) { poster() }
            Surface(
                modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface
            ) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text("Opening model…", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

private enum class ModelView(val yaw: Float, val tilt: Float) {
    Front(0f, 0f),
    Isometric(-45f, 35.26439f),
    Back(180f, 0f),
    Left(90f, 0f),
    Right(-90f, 0f),
    Top(0f, 90f),
    Bottom(0f, -90f)
}

@Composable
internal fun MeshControls(preview: MeshPreview, compact: Boolean = false, inlineTools: Boolean = false, surface: @Composable (Modifier, MeshCamera) -> Unit) {
    var comparing by rememberSaveable { mutableStateOf(false) }
    var shading by rememberSaveable { mutableStateOf(MeshShading.Material) }
    var light by rememberSaveable { mutableFloatStateOf(-40f) }
    var playing by rememberSaveable { mutableStateOf(false) }
    var reset by remember { mutableStateOf(0) }
    fun resetView() {
        playing = false
        comparing = false
        light = -40f
        shading = MeshShading.Material
        reset++
    }
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.primary.copy(alpha = .04f).compositeOver(colors.surface),
        border = BorderStroke(1.dp, colors.outlineVariant)
    ) {
        Column {
            MeshViewport(shading, light, playing, reset, comparing, inlineTools, preview.scene.info.triangles, surface) { playing = it }
            if (inlineTools) {
                InlineMeshTools(
                    shading,
                    light,
                    playing,
                    onMode = { shading = it },
                    onLight = { light = it },
                    onSpin = { playing = !playing },
                    onReset = ::resetView
                )
                return@Column
            }
            Column(Modifier.padding(horizontal = 12.dp)) {
                MeshOptionRow("Surface", Icons.Rounded.Layers) {
                    for (mode in MeshShading.entries.take(3)) {
                        MeshChoice(mode.label, mode == shading, "mesh.shading." + mode.name) { shading = mode }
                    }
                }
                if (!compact) {
                    MeshOptionRow("Inspect", Icons.Rounded.Search) {
                        for (mode in MeshShading.entries.drop(3)) {
                            MeshChoice(mode.label, mode == shading, "mesh.shading." + mode.name) { shading = mode }
                        }
                    }
                    val explanation = when (shading) {
                        MeshShading.Checker -> "Uneven squares reveal UV stretching. Orange marks geometry without UVs."
                        MeshShading.Normals -> "View-space normals include the normal map where available."
                        MeshShading.Roughness -> "Dark areas are smooth. Light areas are rough."
                        MeshShading.Metallic -> "White shows metal. Black shows nonmetal."
                        MeshShading.Occlusion -> "Dark areas are occluded. White means no occlusion."
                        MeshShading.BaseColor -> "Base colour with vertex tint, before lighting."
                        else -> null
                    }
                    if (explanation != null) {
                        Text(
                            explanation,
                            Modifier.padding(bottom = 8.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth().sizeIn(minHeight = 48.dp).testTag("mesh.compare")
                            .toggleable(comparing, role = Role.Switch) { comparing = it }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Compare with " + shading.reference.label.lowercase(), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                        Switch(checked = comparing, onCheckedChange = null)
                    }
                }
                if (!compact || shading.lit) MeshLighting(light, shading.lit || comparing) { light = it }
                Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = { playing = !playing },
                        modifier = Modifier.weight(1f).testTag("mesh.spin"),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = colors.primary.copy(alpha = .14f).compositeOver(colors.surface),
                            contentColor = colors.primary
                        ),
                        contentPadding = PaddingValues(6.dp)
                    ) {
                        Icon(if (playing) Icons.Rounded.Pause else Icons.AutoMirrored.Rounded.RotateRight, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (playing) "Pause" else "Spin")
                    }
                    OutlinedButton(
                        onClick = ::resetView,
                        modifier = Modifier.weight(1f).testTag("mesh.reset"),
                        contentPadding = PaddingValues(6.dp)
                    ) {
                        Icon(Icons.Rounded.RestartAlt, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Reset")
                    }
                }
            }
            if (!compact) MeshProperties(preview)
        }
    }
}

@Composable
private fun MeshOptionRow(label: String, icon: ImageVector, options: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale
        val stacked = maxWidth < 300.dp * scale
        val heading: @Composable () -> Unit = {
            Row(
                if (stacked) Modifier.padding(top = 4.dp) else Modifier.width(94.dp * scale),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(icon, null, Modifier.size(17.dp), tint = MaterialTheme.colorScheme.primary)
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val choices: @Composable () -> Unit = {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).selectableGroup(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) { options() }
        }
        if (stacked) {
            Column {
                heading()
                choices()
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                heading()
                choices()
            }
        }
    }
}

@Composable
private fun MeshChoice(label: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.testTag(tag).selectable(selected, role = Role.RadioButton, onClick = onClick)
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            Modifier.background(if (selected) colors.primary else colors.onSurface.copy(alpha = .06f), RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) colors.onPrimary else colors.onSurface
        )
    }
}

@Composable
private fun MeshLighting(angle: Float, lit: Boolean, onChange: (Float) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.LightMode, null, Modifier.size(17.dp), tint = colors.primary)
        Text("Lighting", Modifier.padding(start = 5.dp), style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.weight(1f))
        Text(
            if (lit) angle.roundToInt().toString() + "°" else "Unlit",
            color = if (lit) colors.primary else colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium
        )
    }
    Slider(
        value = angle,
        onValueChange = onChange,
        valueRange = -180f..180f,
        enabled = lit,
        modifier = Modifier.fillMaxWidth().testTag("mesh.light").semantics { contentDescription = "Light angle" }
    )
}

@Composable
private fun MeshProperties(preview: MeshPreview) {
    val info = preview.scene.info
    val locale = LocalLocale.current.platformLocale
    val colors = MaterialTheme.colorScheme
    val values = listOf("Triangles" to info.triangles, "Vertices" to info.vertices, "Materials" to info.materials, "Textures" to preview.images.size)
    BoxWithConstraints(Modifier.fillMaxWidth().background(colors.primary.copy(alpha = .05f)).padding(12.dp)) {
        val columns = if (maxWidth < 328.dp * LocalDensity.current.fontScale) 2 else 4
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (pair in values.chunked(columns)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((label, value) in pair) {
                        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                            Text(label, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                            Text(String.format(locale, "%,d", value), style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
            }
            Text(
                String.format(locale, "%.3g × %.3g × %.3g m", info.width, info.height, info.depth),
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ViewportFrame(inline: Boolean, content: @Composable BoxScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val height = if (inline) (maxWidth * .9f).coerceIn(242.dp, 384.dp) else (maxWidth * .96f).coerceIn(304.dp, 476.dp)
        Box(
            Modifier.fillMaxWidth().height(height).background(Color(0xFF060E13)),
            contentAlignment = Alignment.Center,
            content = content
        )
    }
}

@Composable
private fun MeshViewport(
    mode: MeshShading,
    angle: Float,
    playing: Boolean,
    reset: Int,
    comparing: Boolean,
    inlineTools: Boolean,
    triangles: Int,
    surface: @Composable (Modifier, MeshCamera) -> Unit,
    onPlaying: (Boolean) -> Unit
) {
    fun stop() = onPlaying(false)
    var full by rememberSaveable { mutableStateOf(false) }
    val split = rememberSaveable(reset) { mutableFloatStateOf(.5f) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateFlow.collectAsState()
    val resumed = state.isAtLeast(Lifecycle.State.RESUMED)
    var yaw by rememberSaveable(reset) { mutableFloatStateOf(0f) }
    var tilt by rememberSaveable(reset) { mutableFloatStateOf(10f) }
    var zoom by rememberSaveable(reset) { mutableFloatStateOf(1f) }
    var touched by rememberSaveable(reset) { mutableStateOf(false) }
    fun zoomBy(factor: Float) {
        touched = true
        stop()
        zoom = (zoom * factor).coerceIn(.3f, 6f)
    }
    LaunchedEffect(playing, resumed) {
        if (playing && resumed) {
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
    val selected by remember(reset) {
        derivedStateOf { ModelView.entries.firstOrNull { it.yaw == yaw && it.tilt == tilt } }
    }
    // The camera stays above both placements. Only one placement draws the model at a time.
    val viewport: @Composable BoxScope.() -> Unit = viewport@{
        val camera = MeshCamera(yaw, tilt, zoom, angle, mode, if (comparing) split.floatValue else null)
        surface(Modifier.matchParentSize(), camera)
        Box(
            Modifier.matchParentSize().pointerInput(reset) {
                detectTransformGestures { _, pan, factor, _ ->
                    zoomBy(factor)
                    yaw = (yaw + pan.x * 180f / size.width) % 360f
                    tilt = (tilt + pan.y * 180f / size.height).coerceIn(-90f, 90f)
                }
            }.semantics {
                contentDescription = "3D model. Drag to orbit and pinch to zoom."
                customActions = listOf(
                    CustomAccessibilityAction("Rotate left") {
                        stop()
                        yaw -= 30f
                        true
                    },
                    CustomAccessibilityAction("Rotate right") {
                        stop()
                        yaw += 30f
                        true
                    },
                    CustomAccessibilityAction("Tilt up") {
                        tilt = (tilt - 20f).coerceAtLeast(-90f)
                        true
                    },
                    CustomAccessibilityAction("Tilt down") {
                        tilt = (tilt + 20f).coerceAtMost(90f)
                        true
                    },
                    CustomAccessibilityAction("Zoom in") {
                        zoomBy(1.5f)
                        true
                    },
                    CustomAccessibilityAction("Zoom out") {
                        zoomBy(1 / 1.5f)
                        true
                    }
                )
            }
        )
        if (inlineTools) {
            val chip = Color.Black.copy(alpha = .58f)
            Text(
                if (touched || full) {
                    String.format(LocalLocale.current.platformLocale, "%.1f×", zoom)
                } else {
                    String.format(LocalLocale.current.platformLocale, "%,d triangles", triangles)
                },
                Modifier.align(Alignment.TopStart).testTag("mesh.gateway.triangles").padding(10.dp).background(chip, RoundedCornerShape(16.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White
            )
            Column(Modifier.align(Alignment.TopEnd).padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(
                    onClick = { full = !full },
                    modifier = Modifier.background(chip, RoundedCornerShape(24.dp)).testTag(if (full) "mesh.minimize" else "mesh.maximize")
                ) {
                    Icon(
                        if (full) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                        if (full) "Return to chat" else "View full screen",
                        tint = Color.White
                    )
                }
                IconButton(
                    onClick = { zoomBy(1.25f) },
                    enabled = zoom < 6f,
                    modifier = Modifier.background(chip, RoundedCornerShape(24.dp)).testTag("mesh.zoom.in")
                ) { Icon(Icons.Rounded.Add, "Zoom in", tint = Color.White) }
                IconButton(
                    onClick = { zoomBy(.8f) },
                    enabled = zoom > .3f,
                    modifier = Modifier.background(chip, RoundedCornerShape(24.dp)).testTag("mesh.zoom.out")
                ) { Icon(Icons.Rounded.Remove, "Zoom out", tint = Color.White) }
            }
            if (full) {
                Row(Modifier.align(Alignment.BottomCenter).padding(12.dp).background(chip, RoundedCornerShape(24.dp))) {
                    IconButton(onClick = { onPlaying(!playing) }, modifier = Modifier.testTag("mesh.full.spin")) {
                        Icon(
                            if (playing) Icons.Rounded.Pause else Icons.AutoMirrored.Rounded.RotateRight,
                            if (playing) "Pause" else "Spin",
                            tint = Color.White
                        )
                    }
                    IconButton(
                        onClick = {
                            stop()
                            yaw = 0f
                            tilt = 10f
                            zoom = 1f
                            touched = false
                        },
                        modifier = Modifier.testTag("mesh.full.fit")
                    ) { Icon(Icons.Rounded.RestartAlt, "Fit model", tint = Color.White) }
                }
            } else if (!touched && !playing) {
                Text(
                    "Drag to orbit  ·  Pinch to zoom",
                    Modifier.align(Alignment.BottomCenter).padding(10.dp).background(chip, RoundedCornerShape(16.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp).clearAndSetSemantics {},
                    style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.Center,
                    color = Color.White
                )
            }
            return@viewport
        }
        if (comparing) MeshDivider(split)
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                if (comparing) mode.label + "  |  " + mode.reference.label else mode.label,
                Modifier.weight(1f, fill = false).background(Color.Black.copy(alpha = .62f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White
            )
            Text(
                String.format(LocalLocale.current.platformLocale, "%.1f×", zoom),
                Modifier.background(Color.Black.copy(alpha = .62f), RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White
            )
        }
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MeshAxes(yaw, tilt)
            Text(
                if (comparing) "Drag the handle to compare" else "Drag to orbit  ·  Pinch to zoom",
                modifier = Modifier.weight(1f, fill = false).background(Color.Black.copy(alpha = .62f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp).clearAndSetSemantics {},
                style = MaterialTheme.typography.labelSmall,
                textAlign = TextAlign.Center,
                color = Color.White
            )
        }
    }
    if (inlineTools && full) {
        // Keep the original height while the dialog owns the viewport, including on a short landscape screen.
        ViewportFrame(inline = true) {}
        Dialog(
            onDismissRequest = { full = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
        ) {
            Box(
                Modifier.fillMaxSize().background(Color(0xFF060E13)).safeDrawingPadding().testTag("mesh.full"),
                contentAlignment = Alignment.Center,
                content = viewport
            )
        }
    } else {
        ViewportFrame(inlineTools, viewport)
    }
    if (inlineTools) return
    Box(Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp)) {
        MeshOptionRow("Camera", Icons.Rounded.PhotoCamera) {
            for (view in ModelView.entries) {
                MeshChoice(view.name, !playing && selected == view, "mesh.view." + view.name) {
                    stop()
                    yaw = view.yaw
                    tilt = view.tilt
                    zoom = 1f
                }
            }
        }
    }
}

@Composable
private fun MeshSurface(preview: MeshPreview, modifier: Modifier, camera: MeshCamera, onPresented: () -> Unit, onFailure: () -> Unit) {
    val context = LocalContext.current
    val state by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val resumed = state.isAtLeast(Lifecycle.State.RESUMED)
    // The fallback must also draw a valid frame before the poster can disappear.
    val (surface, renderer) = remember(preview, context) {
        val view = GLSurfaceView(context)
        val driver = MeshViewerRenderer(preview, firstDraw = { view.postOnAnimation { onPresented() } }) {
            view.post { onFailure() }
        }
        view.setEGLContextClientVersion(3)
        view.setRenderer(driver)
        view.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        view to driver
    }
    DisposableEffect(surface, resumed) {
        if (resumed) surface.onResume() else surface.onPause()
        onDispose { if (resumed) surface.onPause() }
    }
    AndroidView(
        factory = { surface },
        modifier = modifier,
        update = {
            renderer.camera = camera
            it.requestRender()
        }
    )
}

@Composable
private fun BoxScope.MeshDivider(position: MutableFloatState) {
    val range = 0.12f..0.88f
    BoxWithConstraints(Modifier.matchParentSize(), contentAlignment = Alignment.Center) {
        val width = constraints.maxWidth.coerceAtLeast(1)
        val accent = Color(0xFF91FCEC)
        Canvas(Modifier.matchParentSize()) {
            val x = size.width * position.floatValue
            drawLine(Color.Black.copy(alpha = .55f), Offset(x, 0f), Offset(x, size.height), 3.dp.toPx())
            drawLine(accent, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
        }
        Canvas(
            Modifier.absoluteOffset { IntOffset(((position.floatValue - .5f) * width).roundToInt(), 0) }
                .size(48.dp).testTag("mesh.divider")
                .draggable(
                    state = rememberDraggableState { delta -> position.floatValue = (position.floatValue + delta / width).coerceIn(range) },
                    orientation = Orientation.Horizontal
                )
                .semantics {
                    contentDescription = "Comparison divider"
                    progressBarRangeInfo = ProgressBarRangeInfo(position.floatValue, range)
                    setProgress {
                        if (!it.isFinite()) return@setProgress false
                        val next = it.coerceIn(range)
                        val changed = position.floatValue != next
                        position.floatValue = next
                        changed
                    }
                }
        ) {
            drawCircle(Color.Black.copy(alpha = .55f), 16.dp.toPx())
            drawCircle(accent, 14.dp.toPx())
            for (side in listOf(-1, 1)) {
                val tip = center + Offset(side * 8.dp.toPx(), 0f)
                val base = center + Offset(side * 4.dp.toPx(), 0f)
                val rise = Offset(0f, 4.dp.toPx())
                drawLine(Color.Black, base - rise, tip, 2.dp.toPx(), StrokeCap.Round)
                drawLine(Color.Black, base + rise, tip, 2.dp.toPx(), StrokeCap.Round)
            }
        }
    }
}

// Project the positive X, Y and Z axes with the model's X-tilt × Y-yaw transform.
// Android screen coordinates increase downwards, unlike the GL viewport.
@Composable
internal fun MeshAxes(yaw: Float, tilt: Float) {
    Canvas(Modifier.size(48.dp)) {
        drawCircle(Color.Black.copy(alpha = .62f))
        val y = Math.toRadians(yaw.toDouble())
        val t = Math.toRadians(tilt.toDouble())
        fun axis(x: Double, up: Double, color: Color) {
            val arm = Offset(x.toFloat(), -up.toFloat()) * 17.dp.toPx()
            drawLine(color.copy(alpha = .38f), center - arm, center, 1.dp.toPx())
            drawLine(color, center, center + arm, 2.dp.toPx())
            drawCircle(color, 3.dp.toPx(), center + arm)
        }
        axis(cos(y), sin(t) * sin(y), Color(0xFFFF8289))
        axis(0.0, cos(t), Color(0xFF8DEFAD))
        axis(sin(y), -sin(t) * cos(y), Color(0xFF79BBFF))
    }
}
