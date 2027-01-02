package dev.chungjungsoo.gptmobile.studio.mesh

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.channels.FileChannel
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal data class GlbInfo(
    val triangles: Int,
    val materials: Int,
    val vertices: Int,
    val width: Float,
    val height: Float,
    val depth: Float,
    val degenerateTriangles: Int = 0
)

internal data class GlbScene(
    val info: GlbInfo,
    val center: FloatArray,
    val parts: List<GlbPart>,
    val images: List<ByteBuffer>,
    val textures: List<GlbTexture>
)

internal data class GlbTexture(val image: Int, val wrapS: Int, val wrapT: Int)

internal data class GlbPart(val vertices: FloatBuffer, val indices: IntBuffer, val surface: GlbSurface, val hasUv: Boolean)

internal data class GlbSurface(
    val color: FloatArray,
    val emissive: FloatArray,
    val metallic: Float,
    val roughness: Float,
    val normalScale: Float,
    val occlusionStrength: Float,
    val maps: IntArray,
    val alpha: String,
    val cutoff: Float,
    val unlit: Boolean
)

internal const val GLB_VERTEX_FLOATS = 12
private const val MAX_ELEMENTS = 500_000
private const val MAX_BYTES = 64L * 1024 * 1024
private const val MAX_TEXTURE_BYTES = 20 * 1024 * 1024

private fun zeroArea(p: DoubleArray): Boolean {
    val ax = p[3] - p[0]
    val ay = p[4] - p[1]
    val az = p[5] - p[2]
    val bx = p[6] - p[0]
    val by = p[7] - p[1]
    val bz = p[8] - p[2]
    return ay * bz == az * by && az * bx == ax * bz && ax * by == ay * bx
}

/** Validate the very same scene the renderer consumes, without allocating its GPU staging buffers. */
internal fun inspectGlb(file: File): GlbInfo = readGlbScene(file, stage = false).info

internal fun readGlbScene(file: File, stage: Boolean = true): GlbScene {
    val data = file.inputStream().use { input ->
        val channel = input.channel
        require(channel.size() in 32L..MAX_BYTES) { "Choose a GLB file up to 64 MiB." }
        channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size()).order(ByteOrder.LITTLE_ENDIAN)
    }
    require(data.int == 0x46546C67 && data.int == 2 && data.int == data.capacity()) { "Expected a complete GLB 2.0 file." }
    val size = data.int
    require(data.int == 0x4E4F534A && size in 4..min(2 * 1024 * 1024, data.remaining() - 8) && size % 4 == 0)
    val text = ByteArray(size).also { data.get(it) }.decodeToString(throwOnInvalidSequence = true)
    checkJsonBudget(text)
    val root = Json.parseToJsonElement(text).jsonObject
    val bytes = data.int
    require(data.int == 0x004E4942 && bytes > 0 && bytes % 4 == 0 && bytes == data.remaining())
    require(root["asset"]?.jsonObject?.string("version") == "2.0")
    require(root.array("extensionsRequired").all { it.jsonPrimitive.content == "KHR_materials_unlit" }) {
        "Export a standard GLB without compression or required extensions."
    }
    require(root.array("skins").isEmpty() && root.array("animations").isEmpty()) { "Export a static mesh for this beta." }
    val buffer = root.array("buffers").single().jsonObject
    val length = buffer.number("byteLength")
    require("uri" !in buffer && length in bytes - 3..bytes) { "Embed all geometry in the GLB." }
    return GlbReader(root, data.region(data.position(), length), stage).read()
}

// Bound nested input and token count before constructing a JSON tree. Strings may contain braces.
private fun checkJsonBudget(text: String) {
    var depth = 0
    var tokens = 0
    var quoted = false
    var escaped = false
    for (c in text) {
        when {
            escaped -> escaped = false
            quoted && c == '\\' -> escaped = true
            c == '"' -> quoted = !quoted
            quoted -> continue
            c == '{' || c == '[' -> require(++depth <= 48)
            c == '}' || c == ']' -> require(--depth >= 0)
            c == ',' || c == ':' -> require(++tokens <= 100_000)
        }
    }
    require(depth == 0 && !quoted)
}

private fun ByteBuffer.region(start: Int, length: Int): ByteBuffer {
    require(start >= 0 && length > 0 && start.toLong() + length <= limit())
    val part = duplicate()
    part.position(start)
    part.limit(start + length)
    return part.slice().order(ByteOrder.LITTLE_ENDIAN)
}

private fun JsonObject.array(key: String): JsonArray = get(key)?.jsonArray ?: JsonArray(emptyList())
private fun JsonObject.string(key: String, default: String = ""): String = get(key)?.jsonPrimitive?.also { require(it.isString) }?.content ?: default
private fun JsonElement.numeric(): JsonPrimitive = jsonPrimitive.also { require(!it.isString) }
private fun JsonObject.number(key: String, default: Int? = null): Int = get(key)?.numeric()?.int ?: default ?: error("Missing GLB field.")
private fun JsonObject.scalar(key: String, default: Float, limit: Float = 1f): Float =
    (get(key)?.numeric()?.float ?: default).also { require(it in 0f..limit) }
private fun JsonObject.vector(key: String, vararg fallback: Float): FloatArray {
    val values = get(key)?.jsonArray ?: return fallback
    require(values.size == fallback.size)
    return FloatArray(values.size) { values[it].numeric().float.also { v -> require(v.isFinite()) } }
}

private fun imageDimensions(bytes: ByteBuffer, mime: String): Pair<Int, Int> {
    if (mime == "image/png") {
        require(bytes.limit() >= 45 && bytes.int == 0x89504E47.toInt() && bytes.int == 0x0d0a1a0a)
        require(bytes.int == 13 && bytes.int == 0x49484452)
        return bytes.int to bytes.int
    }
    require(mime == "image/jpeg" && bytes.short.toInt() and 0xffff == 0xffd8)
    while (bytes.remaining() >= 9) {
        require(bytes.get().toInt() == -1)
        var marker = bytes.get().toInt() and 255
        while (marker == 255) marker = bytes.get().toInt() and 255
        val length = bytes.short.toInt() and 65535
        require(length >= 2 && length - 2 <= bytes.remaining())
        if (marker in 192..194) {
            require(length >= 8)
            val start = bytes.position()
            return (bytes.getShort(start + 3).toInt() and 65535) to (bytes.getShort(start + 1).toInt() and 65535)
        }
        bytes.position(bytes.position() + length - 2)
    }
    error("Invalid JPEG texture.")
}

private class GlbReader(private val root: JsonObject, private val data: ByteBuffer, private val stage: Boolean) {
    private val parts = mutableListOf<GlbPart>()
    private var vertices = 0
    private var triangles = 0
    private var degenerate = 0
    private var primitives = 0
    private val low = FloatArray(3) { Float.POSITIVE_INFINITY }
    private val high = FloatArray(3) { Float.NEGATIVE_INFINITY }
    private val nodes = root.array("nodes")
    private val visited = mutableSetOf<Int>()
    private val meshes = root.array("meshes")
    private val views = root.array("bufferViews").also { require(it.size in 1..8192) }.map {
        val view = it.jsonObject
        require(view.number("buffer") == 0 && view["extensions"]?.jsonObject?.containsKey("EXT_meshopt_compression") != true)
        val stride = view.number("byteStride", 0)
        require(stride == 0 || (stride in 4..252 && stride % 4 == 0))
        View(data.region(view.number("byteOffset", 0), view.number("byteLength")), stride)
    }
    private var sourcePixels = 0L
    private val images = root.array("images").also { require(it.size <= 16) }.map {
        val image = it.jsonObject
        require("uri" !in image) { "Embed the PNG or JPEG textures in the GLB." }
        val bytes = views[image.number("bufferView")].bytes
        require(bytes.remaining() in 12..MAX_TEXTURE_BYTES)
        val (width, height) = imageDimensions(bytes.duplicate().order(ByteOrder.BIG_ENDIAN), image.string("mimeType"))
        sourcePixels += width.toLong() * height
        require(width in 1..4096 && height in 1..4096 && sourcePixels <= 64L * 1024 * 1024) { "Reduce the embedded texture sizes." }
        bytes
    }
    private val textures = root.array("textures").also { require(it.size <= 16) }.map {
        val texture = it.jsonObject
        val source = texture.number("source")
        require(source in images.indices)
        val sampler = texture["sampler"]?.let { index -> root.array("samplers")[index.numeric().int].jsonObject }
        fun wrap(key: String) = (sampler?.number(key, 10497) ?: 10497).also { mode -> require(mode in setOf(10497, 33071, 33648)) }
        GlbTexture(source, wrap("wrapS"), wrap("wrapT"))
    }
    private val surfaces = root.array("materials").also { require(it.size <= 256) }.map { surface(it.jsonObject) }
    private val fallback = surface(JsonObject(emptyMap()))

    fun read(): GlbScene {
        val scenes = root.array("scenes")
        when {
            scenes.isNotEmpty() -> {
                val scene = scenes[root.number("scene", 0)].jsonObject
                for (node in scene.array("nodes")) visit(node.numeric().int, null, 0)
            }
            nodes.isNotEmpty() -> {
                val children = nodes.flatMap { it.jsonObject.array("children") }.map { it.numeric().int }.toSet()
                for (index in nodes.indices) if (index !in children) visit(index, null, 0)
                require(visited.size == nodes.size)
            }
            else -> {
                val identity = JsonObject(emptyMap()).transform()
                for (mesh in meshes) {
                    for (part in mesh.jsonObject.array("primitives")) readPart(part.jsonObject, identity)
                }
            }
        }
        val dimensions = FloatArray(3) { high[it] - low[it] }
        require(triangles > degenerate && dimensions.max() > 0f) { "No visible triangle mesh in this scene." }
        val info = GlbInfo(triangles, surfaces.size, vertices, dimensions[0], dimensions[1], dimensions[2], degenerate)
        return GlbScene(info, FloatArray(3) { (high[it] + low[it]) * 0.5f }, parts, images, textures)
    }

    private fun surface(material: JsonObject): GlbSurface {
        val pbr = material["pbrMetallicRoughness"]?.jsonObject ?: JsonObject(emptyMap())
        fun map(value: JsonElement?): Int {
            val texture = value?.jsonObject ?: return -1
            require(texture.number("texCoord", 0) == 0 && "extensions" !in texture) { "Use textures on the first UV set." }
            return texture.number("index").also { require(it in textures.indices) }
        }
        val color = pbr.vector("baseColorFactor", 1f, 1f, 1f, 1f)
        val emissive = material.vector("emissiveFactor", 0f, 0f, 0f)
        require(color.all { it in 0f..1f } && emissive.all { it in 0f..1f })
        val alpha = material.string("alphaMode", "OPAQUE")
        require(alpha in setOf("OPAQUE", "MASK", "BLEND"))
        return GlbSurface(
            color, emissive, pbr.scalar("metallicFactor", 1f), pbr.scalar("roughnessFactor", 1f),
            material["normalTexture"]?.jsonObject?.scalar("scale", 1f, 100f) ?: 1f,
            material["occlusionTexture"]?.jsonObject?.scalar("strength", 1f) ?: 1f,
            intArrayOf(
                map(pbr["baseColorTexture"]),
                map(pbr["metallicRoughnessTexture"]),
                map(material["normalTexture"]),
                map(material["occlusionTexture"]),
                map(material["emissiveTexture"])
            ),
            alpha, material.scalar("alphaCutoff", 0.5f), material["extensions"]?.jsonObject?.containsKey("KHR_materials_unlit") == true
        )
    }

    private fun visit(index: Int, parent: FloatArray?, depth: Int) {
        require(depth <= 48 && visited.size < 2048 && visited.add(index)) { "Invalid or overly complex GLB scene." }
        val node = nodes[index].jsonObject
        require(node["extensions"]?.jsonObject?.containsKey("EXT_mesh_gpu_instancing") != true)
        val transform = node.transform()
        val world = if (parent == null) transform else multiply(parent, transform)
        node["mesh"]?.let { mesh ->
            val meshData = meshes[mesh.numeric().int].jsonObject
            for (entry in meshData.array("primitives")) readPart(entry.jsonObject, world)
        }
        for (child in node.array("children")) visit(child.numeric().int, world, depth + 1)
    }

    private data class View(val bytes: ByteBuffer, val stride: Int)

    private class Accessor(val view: View, spec: JsonObject, val components: Int, index: Boolean) {
        val count = spec.number("count")
        val type = spec.number("componentType")
        private val offset = spec.number("byteOffset", 0)
        private val size = when (type) {
            5121 -> 1
            5123 -> 2
            5125, 5126 -> 4
            else -> error("Unsupported mesh component format.")
        }
        private val stride = if (view.stride == 0) components * size else view.stride

        init {
            require("sparse" !in spec && count in 1..3 * MAX_ELEMENTS)
            require(offset >= 0 && offset % size == 0 && stride >= components * size)
            require(offset.toLong() + (count - 1L) * stride + components * size <= view.bytes.limit())
            val normalized = spec["normalized"]?.numeric()?.boolean ?: false
            if (index) {
                require(type != 5126 && !normalized && view.stride == 0)
            } else {
                require(type != 5125 && normalized == (type != 5126))
            }
        }

        fun index(i: Int): Int = when (size) {
            1 -> view.bytes.get(offset + i).toInt() and 255
            2 -> view.bytes.getShort(offset + 2 * i).toInt() and 65535
            else -> view.bytes.getInt(offset + 4 * i)
        }

        fun value(i: Int, component: Int): Float {
            val position = offset + i * stride + component * size
            return when (size) {
                1 -> (view.bytes.get(position).toInt() and 255) / 255f
                2 -> (view.bytes.getShort(position).toInt() and 65535) / 65535f
                else -> view.bytes.getFloat(position).also { require(it.isFinite()) }
            }
        }
    }

    private fun accessor(element: JsonElement, dimensions: Int, rgb: Boolean = false): Accessor {
        val spec = root.array("accessors")[element.numeric().int].jsonObject
        val type = spec.string("type")
        val n = if (type == "VEC3" && rgb) 3 else dimensions
        require(type == if (n == 1) "SCALAR" else "VEC$n")
        return Accessor(views[spec.number("bufferView")], spec, n, n == 1)
    }

    private fun readPart(primitive: JsonObject, world: FloatArray) {
        require(++primitives <= 512 && primitive.number("mode", 4) == 4 && "targets" !in primitive) {
            "Export a static triangle mesh with at most 512 parts."
        }
        require(primitive["extensions"]?.jsonObject?.containsKey("KHR_draco_mesh_compression") != true)
        val attributes = primitive.getValue("attributes").jsonObject
        val position = accessor(attributes.getValue("POSITION"), 3)
        val normal = attributes["NORMAL"]?.let { accessor(it, 3) }
        val uv = attributes["TEXCOORD_0"]?.let { accessor(it, 2) }
        val rgb = attributes["COLOR_0"]?.let { accessor(it, 4, rgb = true) }
        val indices = primitive["indices"]?.let { accessor(it, 1) }
        val count = indices?.count ?: position.count
        val surface = primitive["material"]?.let { surfaces[it.numeric().int] } ?: fallback
        require(uv != null || surface.maps.all { it < 0 }) { "Texture requires UV coordinates." }
        require(position.type == 5126 && (normal == null || normal.type == 5126))
        require(listOfNotNull(normal, uv, rgb).all { it.count == position.count })
        require(count % 3 == 0)
        triangles += count / 3
        vertices += position.count
        require(vertices <= MAX_ELEMENTS && triangles <= MAX_ELEMENTS) { "Use at most 500,000 triangles and 500,000 vertices." }
        val points = if (stage) directBuffer(position.count * GLB_VERTEX_FLOATS).asFloatBuffer() else null
        val normals = normalMatrix(world)
        for (i in 0 until position.count) {
            val x = position.value(i, 0)
            val y = position.value(i, 1)
            val z = position.value(i, 2)
            for (axis in 0..2) {
                val p = world[axis] * x + world[axis + 4] * y + world[axis + 8] * z + world[axis + 12]
                require(abs(p) <= 1e9f)
                low[axis] = min(low[axis], p)
                high[axis] = max(high[axis], p)
                points?.put(p)
            }
            val nx = normal?.value(i, 0) ?: 0f
            val ny = normal?.value(i, 1) ?: 0f
            val nz = normal?.value(i, 2) ?: 0f
            for (axis in 0..2) {
                val v = nx * normals[axis] + ny * normals[axis + 3] + nz * normals[axis + 6]
                require(v.isFinite())
                points?.put(v)
            }
            for (axis in 0..1) {
                val v = uv?.value(i, axis) ?: 0f
                points?.put(v)
            }
            for (axis in 0..3) {
                val v = if (rgb != null && axis < rgb.components) rgb.value(i, axis) else 1f
                require(v in 0f..1f)
                points?.put(v)
            }
        }
        // Test the actual indexed faces in the same world coordinates used by the viewer.
        val triangle = DoubleArray(9)
        val faces = if (stage) directBuffer(count).asIntBuffer() else null
        for (i in 0 until count) {
            val vertex = indices?.index(i) ?: i
            require(vertex in 0 until position.count) { "Triangle refers to a missing vertex." }
            val corner = i % 3
            val x = position.value(vertex, 0)
            val y = position.value(vertex, 1)
            val z = position.value(vertex, 2)
            for (axis in 0..2) {
                triangle[corner * 3 + axis] = (world[axis] * x + world[axis + 4] * y + world[axis + 8] * z + world[axis + 12]).toDouble()
            }
            if (corner == 2 && zeroArea(triangle)) degenerate++
            faces?.put(vertex)
        }
        if (points != null && faces != null) {
            points.rewind()
            faces.rewind()
            parts += GlbPart(points, faces, surface, uv != null)
        }
    }
}

/** A preview owns its staging buffers. Preserve real-world dimensions and the original file. */
internal fun GlbScene.fitPreviewGeometry(checkActive: () -> Unit = {}): GlbPreviewLayout {
    require(parts.isNotEmpty())
    val low = DoubleArray(3) { Double.POSITIVE_INFINITY }
    val high = DoubleArray(3) { Double.NEGATIVE_INFINITY }
    val centers = parts.map { part ->
        checkActive()
        val partLow = DoubleArray(3) { Double.POSITIVE_INFINITY }
        val partHigh = DoubleArray(3) { Double.NEGATIVE_INFINITY }
        val points = part.vertices
        for (base in 0 until points.limit() step GLB_VERTEX_FLOATS) {
            if (base % (GLB_VERTEX_FLOATS * 4096) == 0) checkActive()
            for (axis in 0..2) {
                val p = points[base + axis].toDouble()
                partLow[axis] = min(partLow[axis], p)
                partHigh[axis] = max(partHigh[axis], p)
            }
        }
        for (axis in 0..2) {
            low[axis] = min(low[axis], partLow[axis])
            high[axis] = max(high[axis], partHigh[axis])
        }
        DoubleArray(3) { partLow[it] + (partHigh[it] - partLow[it]) * 0.5 }
    }
    val center = DoubleArray(3) { low[it] + (high[it] - low[it]) * 0.5 }
    val radius = sqrt(
        (0..2).sumOf { axis ->
            val half = (high[axis] - low[axis]) * 0.5
            half * half
        }
    )
    require(radius.isFinite() && radius > 0.0)
    for (part in parts) {
        val points = part.vertices
        for (base in 0 until points.limit() step GLB_VERTEX_FLOATS) {
            if (base % (GLB_VERTEX_FLOATS * 4096) == 0) checkActive()
            for (axis in 0..2) {
                points.put(base + axis, ((points[base + axis].toDouble() - center[axis]) / radius).toFloat())
            }
            // Normal directions are independent of the scene's unit scale.
            val nx = points[base + 3].toDouble()
            val ny = points[base + 4].toDouble()
            val nz = points[base + 5].toDouble()
            val length = sqrt(nx * nx + ny * ny + nz * nz)
            if (length > 0.0) {
                points.put(base + 3, (nx / length).toFloat())
                points.put(base + 4, (ny / length).toFloat())
                points.put(base + 5, (nz / length).toFloat())
            }
        }
    }
    return GlbPreviewLayout(
        parts.map { it.surface.alpha },
        centers.map { point ->
            FloatArray(3) { axis -> ((point[axis] - center[axis]) / radius).toFloat() }
        }
    )
}

/** Draw opaque/masked parts first, then blended parts from far to near in view space.
 *  This is part-level transparency ordering, not order-independent triangle blending.
 */
internal class GlbPreviewLayout(alphaModes: List<String>, private val centers: List<FloatArray>) {
    private val all = alphaModes.indices.toList()
    private val solid = all.filter { alphaModes[it] != "BLEND" }
    private val blended = all.filter { alphaModes[it] == "BLEND" }
    private val defaultOrder = solid + blended

    fun drawOrder(view: FloatArray, materials: Boolean): List<Int> {
        if (!materials) return all
        if (blended.size < 2) return defaultOrder
        // Common view-space translation does not affect relative depth.
        return solid + blended.sortedBy { index ->
            val center = centers[index]
            view[2] * center[0] + view[6] * center[1] + view[10] * center[2]
        }
    }
}

internal fun directBuffer(words: Int): ByteBuffer = ByteBuffer.allocateDirect(words * 4).order(ByteOrder.nativeOrder())

// glTF matrices use column-major storage and T * R * S order.
private fun JsonObject.transform(): FloatArray {
    val t = vector("translation", 0f, 0f, 0f)
    val s = vector("scale", 1f, 1f, 1f)
    val (x, y, z, w) = vector("rotation", 0f, 0f, 0f, 1f)
    require(abs(x * x + y * y + z * z + w * w - 1f) <= 0.001f)
    val m = vector(
        "matrix",
        (1 - 2 * (y * y + z * z)) * s[0], 2 * (x * y + z * w) * s[0], 2 * (x * z - y * w) * s[0], 0f,
        2 * (x * y - z * w) * s[1], (1 - 2 * (x * x + z * z)) * s[1], 2 * (y * z + x * w) * s[1], 0f,
        2 * (x * z + y * w) * s[2], 2 * (y * z - x * w) * s[2], (1 - 2 * (x * x + y * y)) * s[2], 0f,
        t[0], t[1], t[2], 1f
    )
    require(m[3] == 0f && m[7] == 0f && m[11] == 0f && m[15] == 1f)
    return m
}

private fun multiply(a: FloatArray, b: FloatArray) = FloatArray(16) { i ->
    val row = i % 4
    val col = i - row
    a[row] * b[col] + a[row + 4] * b[col + 1] + a[row + 8] * b[col + 2] + a[row + 12] * b[col + 3]
}

// Cofactor matrix divided by the determinant handles non-uniform and reflected scales.
private fun normalMatrix(m: FloatArray): FloatArray {
    val c = FloatArray(9) { i ->
        val a = ((i / 3 + 1) % 3) * 4
        val b = ((i / 3 + 2) % 3) * 4
        val r = (i + 1) % 3
        val s = (i + 2) % 3
        m[a + r] * m[b + s] - m[b + r] * m[a + s]
    }
    val det = m[0] * c[0] + m[1] * c[1] + m[2] * c[2]
    if (det != 0f) for (i in c.indices) c[i] /= det
    return c
}
