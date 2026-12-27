package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.app.ActivityManager
import android.opengl.GLSurfaceView
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import java.util.Locale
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
                preview == null -> Box(Modifier.fillMaxWidth().height(300.dp), contentAlignment = Alignment.Center) {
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
    MeshViewport(preview, shading, light, playing, reset, onFailure) { playing = false }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (mode in MeshShading.entries) {
            FilterChip(selected = mode == shading, onClick = { shading = mode }, label = { Text(mode.label) })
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
    if (explanation != null) Text(explanation, style = MaterialTheme.typography.bodySmall)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Light", style = MaterialTheme.typography.labelMedium)
        Slider(
            value = light,
            onValueChange = { light = it },
            valueRange = -180f..180f,
            enabled = shading.lit,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics { contentDescription = "Light angle" }
        )
        TextButton(onClick = { playing = !playing }) { Text(if (playing) "Pause" else "Spin") }
        TextButton(onClick = {
            playing = false
            light = -40f
            shading = MeshShading.Material
            reset++
        }) { Text("Reset") }
    }
    val info = preview.scene.info
    Text(
        String.format(Locale.getDefault(), "%,d triangles  ·  %,d vertices  ·  %,d materials", info.triangles, info.vertices, info.materials),
        style = MaterialTheme.typography.labelMedium
    )
    Text(
        String.format(Locale.getDefault(), "%.3g × %.3g × %.3g m  ·  %d textures", info.width, info.height, info.depth, preview.images.size),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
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
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        for (view in ModelView.entries) {
            TextButton(onClick = {
                stop()
                yaw = view.yaw
                tilt = view.tilt
                zoom = 1f
            }, modifier = Modifier.testTag("mesh.view." + view.name)) { Text(view.name) }
        }
    }
    Box(Modifier.fillMaxWidth().height(300.dp)) {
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
        Text(
            "Drag to orbit  ·  Pinch to zoom",
            modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp),
            style = MaterialTheme.typography.labelSmall,
            color = androidx.compose.ui.graphics.Color(0xFFB2D1D4)
        )
    }
}
