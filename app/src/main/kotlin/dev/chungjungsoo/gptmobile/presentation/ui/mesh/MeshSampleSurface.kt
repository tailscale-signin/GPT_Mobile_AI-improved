package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.opengl.EGL14 as EGL
import android.opengl.EGLConfig
import android.opengl.GLES30
import android.view.Surface
import androidx.compose.foundation.AndroidEmbeddedExternalSurface
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntSize
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * A TextureView follows the chat card or scrolling sheet's clip, below its Compose controls.
 * Both the interactive sample and actual GLBs use a private context and draw only on change.
 */
@Composable
internal fun MeshSampleSurface(preview: MeshPreview, camera: MeshCamera, modifier: Modifier, onFailure: () -> Unit) {
    MeshEmbeddedSurface(preview, camera, modifier, sample = true, onFailure = onFailure)
}

@Composable
internal fun MeshEmbeddedSurface(
    preview: MeshPreview,
    camera: MeshCamera,
    modifier: Modifier,
    sample: Boolean,
    onPresented: () -> Unit = {},
    onFailure: () -> Unit
) {
    val view by rememberUpdatedState(camera)
    val palette by rememberUpdatedState(MaterialTheme.colorScheme)
    val presented by rememberUpdatedState(onPresented)
    val failed by rememberUpdatedState(onFailure)
    AndroidEmbeddedExternalSurface(modifier = modifier, isOpaque = !sample) {
        onSurface { surface, width, height ->
            var size by mutableStateOf(IntSize(width, height))
            surface.onChanged { w, h -> size = IntSize(w, h) }
            // EGL is thread-affine, including across suspension between input events.
            try {
                Executors.newSingleThreadExecutor { Thread(it, "3D preview") }.asCoroutineDispatcher().use { gl ->
                    withContext(gl) {
                        surface.withMeshContext { swap ->
                            val renderer = MeshViewerRenderer(preview) { error("3D preview unavailable") }
                            renderer.hideOccludedEdges = true
                            renderer.onSurfaceCreated(null, null)
                            var firstFrame = true
                            snapshotFlow { Triple(view, size, palette) }.collect { (pose, bounds, colors) ->
                                if (bounds.width > 0 && bounds.height > 0 && surface.isValid) {
                                    val backdrop = colors.surfaceContainerHigh
                                    if (sample) {
                                        GLES30.glClearColor(0f, 0f, 0f, 0f)
                                    } else {
                                        GLES30.glClearColor(backdrop.red, backdrop.green, backdrop.blue, 1f)
                                    }
                                    renderer.camera = pose
                                    renderer.wireColor = colors.primary
                                    renderer.onSurfaceChanged(null, bounds.width, bounds.height)
                                    renderer.onDrawFrame(null)
                                    swap()
                                    if (firstFrame) {
                                        firstFrame = false
                                        withContext(Dispatchers.Main.immediate) { presented() }
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (surface.isValid) failed()
            }
        }
    }
}

private suspend fun Surface.withMeshContext(draw: suspend (() -> Unit) -> Unit) {
    val display = EGL.eglGetDisplay(EGL.EGL_DEFAULT_DISPLAY)
    check(display != EGL.EGL_NO_DISPLAY && EGL.eglInitialize(display, null, 0, null, 0))
    var context = EGL.EGL_NO_CONTEXT
    var window = EGL.EGL_NO_SURFACE
    try {
        val attributes = intArrayOf(
            EGL.EGL_SURFACE_TYPE, EGL.EGL_WINDOW_BIT,
            EGL.EGL_RENDERABLE_TYPE, android.opengl.EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL.EGL_RED_SIZE, 8, EGL.EGL_GREEN_SIZE, 8, EGL.EGL_BLUE_SIZE, 8, EGL.EGL_ALPHA_SIZE, 8,
            EGL.EGL_DEPTH_SIZE, 16, EGL.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        check(EGL.eglChooseConfig(display, attributes, 0, configs, 0, 1, IntArray(1), 0))
        val config = requireNotNull(configs[0])
        context = EGL.eglCreateContext(display, config, EGL.EGL_NO_CONTEXT, intArrayOf(EGL.EGL_CONTEXT_CLIENT_VERSION, 3, EGL.EGL_NONE), 0)
        check(context != EGL.EGL_NO_CONTEXT)
        window = EGL.eglCreateWindowSurface(display, config, this, intArrayOf(EGL.EGL_NONE), 0)
        check(window != EGL.EGL_NO_SURFACE && EGL.eglMakeCurrent(display, window, window, context))
        draw { check(EGL.eglSwapBuffers(display, window)) }
    } finally {
        EGL.eglMakeCurrent(display, EGL.EGL_NO_SURFACE, EGL.EGL_NO_SURFACE, EGL.EGL_NO_CONTEXT)
        if (window != EGL.EGL_NO_SURFACE) EGL.eglDestroySurface(display, window)
        if (context != EGL.EGL_NO_CONTEXT) EGL.eglDestroyContext(display, context)
        EGL.eglTerminate(display)
        EGL.eglReleaseThread()
    }
}
