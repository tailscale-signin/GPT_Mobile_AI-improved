package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.app.ActivityManager
import android.opengl.GLSurfaceView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.RotateRight
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

private val meshDecoder = Dispatchers.IO.limitedParallelism(1)

@Composable
internal fun MeshViewer(file: File, modifier: Modifier = Modifier) {
    key(file.path) {
        val context = LocalContext.current
        val supported = remember(context) {
            val manager = context.getSystemService(ActivityManager::class.java)
            (manager?.deviceConfigurationInfo?.reqGlEsVersion ?: 0) >= 0x30000
        }
        val result by produceState<Result<MeshPreview>?>(null, file, supported) {
            if (supported) {
                value = try {
                    Result.success(withContext(meshDecoder) { prepareMeshPreview(file) })
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    Result.failure(error)
                }
            }
        }
        var failed by remember { mutableStateOf(false) }
        val preview = result?.getOrNull()
        Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            when {
                !supported -> Text("3D preview requires OpenGL ES 3.0. You can still export the file.")
                failed || result?.isFailure == true -> Text("Preview unavailable. Export the model or try a smaller GLB with embedded textures.")
                preview == null -> ViewportFrame {
                    CircularProgressIndicator()
                }
                else -> MeshControls(preview) { failed = true }
            }
        }
    }
}

private enum class ModelView(val yaw: Float, val tilt: Float) {
    Front(0f, 0f),
    Back(180f, 0f),
    Left(90f, 0f),
    Right(-90f, 0f),
    Top(0f, 90f),
    Bottom(0f, -90f)
}

@Composable
private fun MeshControls(preview: MeshPreview, onFailure: () -> Unit) {
    var shading by rememberSaveable { mutableStateOf(MeshShading.Material) }
    var light by rememberSaveable { mutableFloatStateOf(-40f) }
    var playing by rememberSaveable { mutableStateOf(false) }
    var reset by remember { mutableStateOf(0) }
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.primary.copy(alpha = .04f).compositeOver(colors.surface),
        border = BorderStroke(1.dp, colors.outlineVariant)
    ) {
        Column {
            MeshViewport(preview, shading, light, playing, reset, onFailure) { playing = false }
            Column(Modifier.padding(horizontal = 12.dp)) {
                MeshOptionRow("Surface", Icons.Rounded.Layers) {
                    for (mode in MeshShading.entries.take(3)) {
                        MeshChoice(mode.label, mode == shading, "mesh.shading." + mode.name) { shading = mode }
                    }
                }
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
                MeshLighting(light, shading.lit) { light = it }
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
                        Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.RotateRight, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (playing) "Pause" else "Spin")
                    }
                    OutlinedButton(
                        onClick = {
                            playing = false
                            light = -40f
                            shading = MeshShading.Material
                            reset++
                        },
                        modifier = Modifier.weight(1f).testTag("mesh.reset"),
                        contentPadding = PaddingValues(6.dp)
                    ) {
                        Icon(Icons.Rounded.RestartAlt, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Reset")
                    }
                }
            }
            MeshProperties(preview)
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
private fun ViewportFrame(content: @Composable BoxScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val height = (maxWidth * .96f).coerceIn(304.dp, 476.dp)
        Box(
            Modifier.fillMaxWidth().height(height).background(Color(0xFF060E13)),
            contentAlignment = Alignment.Center,
            content = content
        )
    }
}

@Composable
private fun MeshViewport(
    preview: MeshPreview,
    mode: MeshShading,
    angle: Float,
    playing: Boolean,
    reset: Int,
    onFailure: () -> Unit,
    stop: () -> Unit
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateFlow.collectAsState()
    val resumed = state.isAtLeast(Lifecycle.State.RESUMED)
    var yaw by rememberSaveable(reset) { mutableFloatStateOf(0f) }
    var tilt by rememberSaveable(reset) { mutableFloatStateOf(10f) }
    var zoom by rememberSaveable(reset) { mutableFloatStateOf(1f) }
    val renderer = remember(preview) { MeshViewerRenderer(preview, onFailure) }
    val surface = remember(renderer, context) {
        GLSurfaceView(context).apply {
            setEGLContextClientVersion(3)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        }
    }
    DisposableEffect(surface, resumed) {
        if (resumed) surface.onResume() else surface.onPause()
        onDispose { if (resumed) surface.onPause() }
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
    ViewportFrame {
        AndroidView(
            factory = { surface },
            modifier = Modifier.matchParentSize(),
            update = {
                renderer.camera = MeshCamera(yaw, tilt, zoom, angle, mode)
                it.requestRender()
            }
        )
        Box(
            Modifier.matchParentSize().pointerInput(reset) {
                detectTransformGestures { _, pan, factor, _ ->
                    stop()
                    yaw = (yaw + pan.x * 180f / size.width) % 360f
                    tilt = (tilt + pan.y * 180f / size.height).coerceIn(-90f, 90f)
                    zoom = (zoom * factor).coerceIn(0.3f, 6f)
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
                        zoom = (zoom * 1.5f).coerceAtMost(6f)
                        true
                    },
                    CustomAccessibilityAction("Zoom out") {
                        zoom = (zoom / 1.5f).coerceAtLeast(0.3f)
                        true
                    }
                )
            }
        )
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                mode.label,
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
        Text(
            "Drag to orbit  ·  Pinch to zoom",
            modifier = Modifier.align(Alignment.BottomCenter).padding(10.dp)
                .background(Color.Black.copy(alpha = .62f), RoundedCornerShape(14.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp).clearAndSetSemantics {},
            style = MaterialTheme.typography.labelSmall,
            textAlign = TextAlign.Center,
            color = Color.White
        )
    }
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
