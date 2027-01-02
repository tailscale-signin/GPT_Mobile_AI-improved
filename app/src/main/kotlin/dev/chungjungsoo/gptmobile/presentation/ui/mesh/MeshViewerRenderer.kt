package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.opengl.GLES30 as GL
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import androidx.compose.ui.graphics.Color
import dev.chungjungsoo.gptmobile.studio.mesh.GLB_VERTEX_FLOATS
import dev.chungjungsoo.gptmobile.studio.mesh.GlbPreviewLayout
import dev.chungjungsoo.gptmobile.studio.mesh.GlbScene
import dev.chungjungsoo.gptmobile.studio.mesh.GlbSurface
import dev.chungjungsoo.gptmobile.studio.mesh.GlbTexture
import dev.chungjungsoo.gptmobile.studio.mesh.directBuffer
import dev.chungjungsoo.gptmobile.studio.mesh.fitPreviewGeometry
import dev.chungjungsoo.gptmobile.studio.mesh.readGlbScene
import java.io.File
import java.nio.IntBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.coroutines.coroutineContext
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.ensureActive

internal enum class MeshShading(val label: String, val code: Int, val lit: Boolean = false) {
    Material("Material", 0, true),
    Clay("Clay", 1, true),
    Wireframe("Wireframe", 2),
    BaseColor("Base colour", 3),
    Normals("Normals", 4),
    Roughness("Roughness", 5),
    Metallic("Metallic", 6),
    Occlusion("Occlusion", 7),
    Checker("UV checker", 8)
}

internal val MeshShading.reference: MeshShading
    get() = if (this == MeshShading.Material) MeshShading.Clay else MeshShading.Material

internal data class MeshCamera(
    val yaw: Float = 0f,
    val tilt: Float = 10f,
    val zoom: Float = 1f,
    val light: Float = -40f,
    val shading: MeshShading = MeshShading.Material,
    val split: Float? = null
) {
    // Share the full projection so the same vertex stays under the divider in both passes.
    inline fun forEachPass(width: Int, draw: (MeshShading, Int, Int) -> Unit) {
        if (width <= 0) return
        if (split == null || width == 1) {
            draw(shading, 0, width)
            return
        }
        val seam = (width * split).roundToInt().coerceIn(1, width - 1)
        draw(shading, 0, seam)
        draw(shading.reference, seam, width - seam)
    }
}

internal data class MeshPreview(val scene: GlbScene, val images: List<Bitmap>, val layout: GlbPreviewLayout)

/** One card may reuse its CPU buffers for a quick comparison. Never retain a surface or GL context. */
internal class MeshPreviewCache(private val budget: Long = 16L * 1024 * 1024) {
    private class Entry(val file: File, val length: Long, val modified: Long, val preview: MeshPreview)

    @Volatile
    private var entry: Entry? = null
    val populated: Boolean get() = entry != null

    fun clear() {
        entry = null
    }

    // Called on the serial decoder dispatcher. The library publishes a completed GLB by atomic rename.
    suspend fun open(file: File): MeshPreview {
        val length = file.length()
        val modified = file.lastModified()
        entry?.let {
            if (length > 0 && modified > 0 && it.file == file && it.length == length && it.modified == modified) return it.preview
        }
        clear()
        val preview = prepareMeshPreview(file)
        val bytes = preview.images.sumOf { it.allocationByteCount.toLong() } +
            preview.scene.parts.sumOf { it.vertices.capacity().toLong() * Float.SIZE_BYTES + it.indices.capacity().toLong() * Int.SIZE_BYTES }
        coroutineContext.ensureActive()
        if (bytes <= budget) entry = Entry(file, length, modified, preview)
        return preview
    }
}

/** Decode off the main and GL threads. Retain sampled images for EGL context restoration. */
internal suspend fun prepareMeshPreview(file: File): MeshPreview {
    val scene = readGlbScene(file)
    val context = coroutineContext
    val layout = scene.fitPreviewGeometry { context.ensureActive() }
    val maxSide = if (scene.textures.size > 6 || scene.images.size > 6) 512 else 1024
    val images = scene.images.map { encoded ->
        coroutineContext.ensureActive()
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(encoded.duplicate())) { decoder, info, _ ->
            val side = maxOf(info.size.width, info.size.height)
            require(side in 1..4096)
            var sample = 1
            while (side > maxSide * sample) sample *= 2
            decoder.setTargetSampleSize(sample)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isUnpremultipliedRequired = true
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }
    }
    return MeshPreview(scene.copy(images = emptyList()), images, layout)
}

/** Expand whole triangles into a reusable buffer. Byte offsets refer to the GPU element buffer. */
internal inline fun IntBuffer.wireChunks(scratch: IntBuffer, upload: (Int, IntBuffer) -> Unit) {
    require(limit() % 3 == 0 && scratch.capacity() >= 6)
    var index = 0
    while (index < limit()) {
        val offset = index * 2 * Int.SIZE_BYTES
        scratch.clear()
        while (index < limit() && scratch.remaining() >= 6) {
            val a = get(index++)
            val b = get(index++)
            val c = get(index++)
            scratch.put(a).put(b).put(b).put(c).put(c).put(a)
        }
        scratch.flip()
        upload(offset, scratch)
    }
}

// Every GL object belongs to the current surface. Rebuild GPU state when a context is recreated.
internal class MeshViewerRenderer(
    private val preview: MeshPreview,
    private val firstDraw: () -> Unit = {},
    private val failed: () -> Unit
) : GLSurfaceView.Renderer {
    private var drawn = false

    @Volatile
    var camera = MeshCamera()

    var wireColor = Color(.43f, .93f, .86f)
    var hideOccludedEdges = false

    private val scene = preview.scene
    private val transform = FloatArray(16)
    private val projection = FloatArray(16)
    private val viewProjection = FloatArray(16)
    private val uniforms = HashMap<String, Int>()
    private val textures = IntArray(scene.textures.size + 1)
    private val buffers = IntArray(scene.parts.size * 3)
    private val parts = scene.parts
    private var wireReady = false
    private var program = 0
    private var aspect = 1f
    private var viewportWidth = 0
    private var viewportHeight = 0

    private fun location(name: String) = uniforms.getOrPut(name) { GL.glGetUniformLocation(program, name) }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        try {
            drawn = false
            wireReady = false
            uniforms.clear()
            program = GL.glCreateProgram()
            for ((type, shaderSource) in listOf(GL.GL_VERTEX_SHADER to MESH_VERTEX, GL.GL_FRAGMENT_SHADER to MESH_FRAGMENT)) {
                val shader = GL.glCreateShader(type)
                GL.glShaderSource(shader, shaderSource)
                GL.glCompileShader(shader)
                val status = IntArray(1)
                GL.glGetShaderiv(shader, GL.GL_COMPILE_STATUS, status, 0)
                check(status[0] == GL.GL_TRUE)
                GL.glAttachShader(program, shader)
                GL.glDeleteShader(shader)
            }
            GL.glLinkProgram(program)
            val linked = IntArray(1)
            GL.glGetProgramiv(program, GL.GL_LINK_STATUS, linked, 0)
            check(linked[0] == GL.GL_TRUE)
            GL.glUseProgram(program)
            GL.glClearColor(0.024f, 0.056f, 0.075f, 1f)
            GL.glEnable(GL.GL_DEPTH_TEST)
            GL.glBlendFunc(GL.GL_SRC_ALPHA, GL.GL_ONE_MINUS_SRC_ALPHA)
            GL.glGenTextures(textures.size, textures, 0)
            uploadTexture(textures[0], null)
            scene.textures.forEachIndexed { i, texture -> uploadTexture(textures[i + 1], texture) }
            listOf("baseMap", "mrMap", "normalMap", "aoMap", "emissiveMap").forEachIndexed { i, name ->
                GL.glUniform1i(location(name), i)
            }
            GL.glGenBuffers(buffers.size, buffers, 0)
            parts.forEachIndexed { i, part ->
                GL.glBindBuffer(GL.GL_ARRAY_BUFFER, buffers[3 * i])
                GL.glBufferData(GL.GL_ARRAY_BUFFER, part.vertices.limit() * 4, part.vertices, GL.GL_STATIC_DRAW)
                val faces = part.indices
                GL.glBindBuffer(GL.GL_ELEMENT_ARRAY_BUFFER, buffers[3 * i + 1])
                GL.glBufferData(GL.GL_ELEMENT_ARRAY_BUFFER, faces.limit() * 4, faces, GL.GL_STATIC_DRAW)
            }
            for (i in 0..3) GL.glEnableVertexAttribArray(i)
            check(GL.glGetError() == GL.GL_NO_ERROR)
        } catch (_: Exception) {
            program = 0
            failed()
        }
    }

    // Material and Clay only need the face buffers. Build wire indices once per context, in 48 KiB batches.
    private fun prepareWireframe() {
        val scratch = directBuffer(6 * 2048).asIntBuffer()
        parts.forEachIndexed { i, part ->
            GL.glBindBuffer(GL.GL_ELEMENT_ARRAY_BUFFER, buffers[3 * i + 2])
            GL.glBufferData(GL.GL_ELEMENT_ARRAY_BUFFER, part.indices.limit() * 2 * Int.SIZE_BYTES, null, GL.GL_STATIC_DRAW)
            part.indices.wireChunks(scratch) { offset, edges ->
                GL.glBufferSubData(GL.GL_ELEMENT_ARRAY_BUFFER, offset, edges.remaining() * Int.SIZE_BYTES, edges)
            }
        }
        wireReady = true
    }

    private fun uploadTexture(id: Int, texture: GlbTexture?) {
        GL.glBindTexture(GL.GL_TEXTURE_2D, id)
        GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_S, texture?.wrapS ?: GL.GL_REPEAT)
        GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_T, texture?.wrapT ?: GL.GL_REPEAT)
        GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MIN_FILTER, GL.GL_LINEAR_MIPMAP_LINEAR)
        GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MAG_FILTER, GL.GL_LINEAR)
        if (texture == null) {
            val white = directBuffer(1).apply { putInt(0, -1) }
            GL.glTexImage2D(GL.GL_TEXTURE_2D, 0, GL.GL_RGBA, 1, 1, 0, GL.GL_RGBA, GL.GL_UNSIGNED_BYTE, white)
        } else {
            GLUtils.texImage2D(GL.GL_TEXTURE_2D, 0, preview.images[texture.image], 0)
        }
        GL.glGenerateMipmap(GL.GL_TEXTURE_2D)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportWidth = width
        viewportHeight = height
        GL.glViewport(0, 0, width, height)
        aspect = width.coerceAtLeast(1).toFloat() / height.coerceAtLeast(1)
    }

    override fun onDrawFrame(gl: GL10?) {
        if (program == 0) return
        GL.glClear(GL.GL_COLOR_BUFFER_BIT or GL.GL_DEPTH_BUFFER_BIT)
        val view = camera
        val spread = 1.24f / view.zoom
        val w = spread / min(1f, 1f / aspect)
        val h = spread / min(1f, aspect)
        Matrix.orthoM(projection, 0, -w, w, -h, h, 0.1f, 10f)
        Matrix.setIdentityM(transform, 0)
        Matrix.translateM(transform, 0, 0f, 0f, -3f)
        Matrix.rotateM(transform, 0, view.tilt, 1f, 0f, 0f)
        Matrix.rotateM(transform, 0, view.yaw, 0f, 1f, 0f)
        Matrix.multiplyMM(viewProjection, 0, projection, 0, transform, 0)
        GL.glUniformMatrix4fv(location("mvp"), 1, false, viewProjection, 0)
        GL.glUniformMatrix4fv(location("mv"), 1, false, transform, 0)
        val azimuth = Math.toRadians(view.light.toDouble())
        GL.glUniform3f(location("key"), sin(azimuth).toFloat(), 0.7f, cos(azimuth).toFloat())
        if (view.split != null) GL.glEnable(GL.GL_SCISSOR_TEST)
        view.forEachPass(viewportWidth) { shading, left, width ->
            if (view.split != null) GL.glScissor(left, 0, width, viewportHeight)
            if (hideOccludedEdges && shading == MeshShading.Wireframe) {
                // The embedded view shows only visible edges. The inspection view keeps the full mesh.
                GL.glColorMask(false, false, false, false)
                GL.glEnable(GL.GL_POLYGON_OFFSET_FILL)
                GL.glPolygonOffset(1f, 1f)
                drawScene(MeshShading.Clay)
                GL.glDisable(GL.GL_POLYGON_OFFSET_FILL)
                GL.glColorMask(true, true, true, true)
            }
            drawScene(shading)
        }
        if (view.split != null) GL.glDisable(GL.GL_SCISSOR_TEST)
        if (GL.glGetError() != GL.GL_NO_ERROR) {
            program = 0
            failed()
        } else if (!drawn) {
            drawn = true
            firstDraw()
        }
    }

    private fun drawScene(shading: MeshShading) {
        GL.glUniform1i(location("mode"), shading.code)
        val wire = shading == MeshShading.Wireframe
        if (wire) {
            if (!wireReady) prepareWireframe()
            GL.glUniform3f(location("wireColor"), wireColor.red, wireColor.green, wireColor.blue)
        }
        val materials = !wire && shading != MeshShading.Clay
        for (i in preview.layout.drawOrder(transform, materials)) {
            val part = parts[i]
            val material = part.surface
            if (materials) {
                bindSurface(material)
                if (shading == MeshShading.Checker) GL.glUniform1i(location("hasUv"), if (part.hasUv) 1 else 0)
            }
            val offset = i * 3
            GL.glBindBuffer(GL.GL_ARRAY_BUFFER, buffers[offset])
            val stride = GLB_VERTEX_FLOATS * 4
            GL.glVertexAttribPointer(0, 3, GL.GL_FLOAT, false, stride, 0)
            GL.glVertexAttribPointer(1, 3, GL.GL_FLOAT, false, stride, 12)
            GL.glVertexAttribPointer(2, 2, GL.GL_FLOAT, false, stride, 24)
            GL.glVertexAttribPointer(3, 4, GL.GL_FLOAT, false, stride, 32)
            GL.glBindBuffer(GL.GL_ELEMENT_ARRAY_BUFFER, buffers[offset + if (wire) 2 else 1])
            if (wire) {
                GL.glDrawElements(GL.GL_LINES, part.indices.limit() * 2, GL.GL_UNSIGNED_INT, 0)
            } else {
                GL.glDrawElements(GL.GL_TRIANGLES, part.indices.limit(), GL.GL_UNSIGNED_INT, 0)
            }
        }
        GL.glDepthMask(true)
        GL.glDisable(GL.GL_BLEND)
    }

    private fun bindSurface(surface: GlbSurface) {
        if (surface.alpha == "BLEND") {
            GL.glEnable(GL.GL_BLEND)
            GL.glDepthMask(false)
        } else {
            GL.glDisable(GL.GL_BLEND)
            GL.glDepthMask(true)
        }
        GL.glUniform4fv(location("baseFactor"), 1, surface.color, 0)
        GL.glUniform3fv(location("emissiveFactor"), 1, surface.emissive, 0)
        GL.glUniform4f(location("pbr"), surface.metallic, surface.roughness, surface.normalScale, surface.occlusionStrength)
        GL.glUniform1i(location("hasNormals"), if (surface.maps[2] >= 0) 1 else 0)
        GL.glUniform1i(location("unlit"), if (surface.unlit) 1 else 0)
        GL.glUniform1f(location("threshold"), if (surface.alpha == "MASK") surface.cutoff else -1f)
        for (unit in surface.maps.indices) {
            GL.glActiveTexture(GL.GL_TEXTURE0 + unit)
            GL.glBindTexture(GL.GL_TEXTURE_2D, textures[surface.maps[unit] + 1])
        }
    }
}

// The preview uses an orthographic camera, a movable studio key and a hemispherical fill.
// Material textures supply linear data except for base colour and emissive, which are sRGB.
private const val MESH_VERTEX = """#version 300 es
layout(location=0) in vec3 position;
layout(location=1) in vec3 normal;
layout(location=2) in vec2 texCoord;
layout(location=3) in vec4 vertexColor;
uniform mat4 mvp;
uniform mat4 mv;
out vec3 point;
out vec3 norm;
out vec2 uv;
out vec4 tint;
void main() {
    gl_Position = mvp * vec4(position, 1.);
    point = (mv * vec4(position, 1.)).xyz;
    norm = mat3(mv) * normal;
    uv = texCoord;
    tint = vertexColor;
}
"""

private const val MESH_FRAGMENT = """#version 300 es
precision highp float;
uniform sampler2D baseMap, mrMap, normalMap, aoMap, emissiveMap;
uniform vec4 baseFactor, pbr;
uniform vec3 emissiveFactor, key, wireColor;
uniform float threshold;
uniform bool hasNormals, unlit, hasUv;
uniform int mode;
in vec3 point;
in vec3 norm;
in vec2 uv;
in vec4 tint;
out vec4 result;

vec3 toLinear(vec3 c) {
    return mix(c / 12.92, pow((c + .055) / 1.055, vec3(2.4)), step(vec3(.04045), c));
}

vec3 toDisplay(vec3 c) {
    return mix(12.92 * c, 1.055 * pow(c, vec3(1. / 2.4)) - .055, step(vec3(.0031308), c));
}

// Analytic softboxes rotate with the key. Broader lobes lose peak energy on rough surfaces.
vec3 studioRadiance(vec3 r, vec3 l, float rough) {
    vec3 side = normalize(cross(vec3(0., 1., 0.), l));
    vec3 rim = normalize(-l + vec3(0., 1.25, 0.) + .65 * side);
    float spread = rough * rough;
    float top = exp2((dot(r, l) - 1.) * 12. / (.17 + spread));
    float strip = exp2((dot(r, rim) - 1.) * 18. / (.10 + spread));
    vec3 room = mix(vec3(.09,.075,.07), vec3(.48,.58,.74), smoothstep(-.42,.68,r.y));
    return room + vec3(1.,.93,.83) * top / (.22 + spread) + vec3(.48,.69,1.) * strip / (.13 + spread);
}

vec3 normalAt(vec3 dx, vec3 dy, vec3 n) {
    vec2 du = dFdx(uv);
    vec2 dv = dFdy(uv);
    vec3 a = cross(dy, n);
    vec3 b = cross(n, dx);
    vec3 t = a * du.x + b * dv.x;
    vec3 v = a * du.y + b * dv.y;
    float length2 = max(dot(t,t), dot(v,v));
    if (length2 < 1e-22) return n;
    vec3 detail = texture(normalMap, uv).rgb * 2. - 1.;
    return normalize((detail.x*t + detail.y*v) * inversesqrt(length2) * pbr.z + n * detail.z);
}

void main() {
    if (mode == 2) {
        result = vec4(wireColor, 1.);
        return;
    }
    vec3 dx = dFdx(point);
    vec3 dy = dFdy(point);
    vec3 n = normalize(dot(norm,norm) > 1e-22 ? norm : cross(dx, dy));
    if (n.z < 0.) n = -n;
    vec4 base = vec4(.58, .63, .68, 1.);
    vec3 emissive = vec3(0.);
    float metal = 0.;
    float rough = .7;
    float ao = 1.;
    if (mode != 1) {
        vec4 texel = texture(baseMap, uv);
        base = baseFactor * tint * vec4(toLinear(texel.rgb), texel.a);
        vec4 mr = texture(mrMap, uv);
        metal = pbr.x * mr.b;
        rough = pbr.y * mr.g;
        ao = mix(1., texture(aoMap, uv).r, pbr.w);
        emissive = emissiveFactor * toLinear(texture(emissiveMap, uv).rgb);
        if (hasNormals && (mode == 0 || mode == 4)) n = normalAt(dx, dy, n);
        if (base.a < threshold) discard;
        if (mode == 8) {
            vec2 cell = floor(uv * 12.);
            vec3 checkColor = mix(vec3(.11, .23, .27), vec3(.72, .94, .91), mod(cell.x + cell.y, 2.));
            result = vec4(hasUv ? checkColor : vec3(1., .38, .18), base.a);
            return;
        }
        if (mode == 4) {
            result = vec4(n * .5 + .5, base.a);
            return;
        }
        if (mode >= 5 && mode <= 7) {
            float channel = mode == 5 ? rough : (mode == 6 ? metal : ao);
            result = vec4(vec3(channel), base.a);
            return;
        }
        rough = max(.10, rough);
        if (unlit || mode == 3) {
            result = vec4(toDisplay(base.rgb), base.a);
            return;
        }
    }
    vec3 v = vec3(0., 0., 1.);
    vec3 l = normalize(key);
    vec3 h = normalize(l + v);
    float nv = max(dot(n,v), .001);
    float nl = max(dot(n,l), 0.);
    float nh = max(dot(n,h), 0.);
    float k = (rough + 1.) * (rough + 1.) * .125;
    float a2 = rough * rough * rough * rough;
    float d = nh * nh * (a2 - 1.) + 1.;
    float distribution = a2 / max(3.14159 * d * d, 1e-6);
    float visibility = .25 / (mix(nv, 1., k) * mix(nl, 1., k));
    vec3 f0 = mix(vec3(.04), base.rgb, metal);
    vec3 fresnel = f0 + (1. - f0) * pow(1. - max(dot(v,h), 0.), 5.);
    vec3 diffuse = (1. - fresnel) * (1. - metal) * base.rgb;
    vec3 reflection = reflect(-v, n);
    vec3 fill = mix(vec3(.14,.115,.095), vec3(.47,.56,.68), .5 + .5*n.y);
    vec3 envF = f0 + (max(vec3(1. - rough), f0) - f0) * pow(1. - nv, 5.);
    vec3 indirect = fill * (1. - envF) * (1. - metal) * base.rgb;
    indirect += studioRadiance(reflection, l, rough) * envF * (1. - .45 * rough);
    vec3 direct = nl * (diffuse + 3.14159 * distribution * visibility * fresnel);
    vec3 color = max(vec3(0.), ao * indirect + direct + emissive);
    // Luminance-based shoulder keeps bright coloured metals from clipping to flat white.
    float luminance = dot(color, vec3(.2126,.7152,.0722));
    vec3 mapped = color * ((1. + .08 * luminance) / (1. + luminance));
    result = vec4(toDisplay(mapped), base.a);
}
"""
