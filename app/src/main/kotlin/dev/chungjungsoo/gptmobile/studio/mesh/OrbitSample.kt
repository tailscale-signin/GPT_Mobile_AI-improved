package dev.chungjungsoo.gptmobile.studio.mesh

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** The library illustration and the downloadable sample share the same closed, faceted mesh. */
internal object OrbitSample {
    private const val RINGS = 84
    private const val SIDES = 12

    class Point(val x: Float, val y: Float, val z: Float) {
        operator fun plus(p: Point) = Point(x + p.x, y + p.y, z + p.z)
        operator fun minus(p: Point) = Point(x - p.x, y - p.y, z - p.z)
        operator fun times(k: Float) = Point(x * k, y * k, z * k)
        fun cross(p: Point) = Point(y * p.z - z * p.y, z * p.x - x * p.z, x * p.y - y * p.x)
        fun unit() = this * (1f / sqrt(x * x + y * y + z * z))
    }

    class Face(val a: Point, val b: Point, val c: Point) {
        val normal = (b - a).cross(c - a).unit()
    }

    private fun curve(t: Double) = Point(
        (sin(t) + 2 * sin(2 * t)).toFloat(),
        (cos(t) - 2 * cos(2 * t)).toFloat(),
        -sin(3 * t).toFloat()
    ) * .27f

    private fun build(): List<Face> {
        val ring = Array(RINGS) { index ->
            val t = 2 * PI * index / RINGS
            val tangent = (curve(t + .001) - curve(t - .001)).unit()
            val side = tangent.cross(Point(0f, 0f, 1f)).unit()
            val up = tangent.cross(side)
            Array(SIDES) { i ->
                val angle = 2 * PI * i / SIDES
                curve(t) + (side * cos(angle).toFloat() + up * sin(angle).toFloat()) * .155f
            }
        }
        return buildList {
            ring.forEachIndexed { index, here ->
                val next = ring[(index + 1) % RINGS]
                for (i in here.indices) {
                    val j = (i + 1) % SIDES
                    add(Face(here[i], here[j], next[i]))
                    add(Face(next[i], here[j], next[j]))
                }
            }
        }
    }

    val faces by lazy { build() }

    fun glb(): ByteArray {
        val points = faces.flatMap { listOf(it.a, it.b, it.c) }
        val size = points.size * 12
        val lo = listOf(points.minOf { it.x }, points.minOf { it.y }, points.minOf { it.z })
        val hi = listOf(points.maxOf { it.x }, points.maxOf { it.y }, points.maxOf { it.z })
        val doc = """
            {"asset":{"version":"2.0","generator":"Nexus AI 3D Studio"},"scene":0,"scenes":[{"nodes":[0]}],
             "nodes":[{"mesh":0,"name":"Orbit knot"}],"meshes":[{"primitives":[{"attributes":{"POSITION":0,"NORMAL":1},"material":0}]}],
             "materials":[{"name":"Lagoon","pbrMetallicRoughness":{"baseColorFactor":[0.064,0.69,0.64,1],"metallicFactor":0.32,"roughnessFactor":0.33}}],
             "buffers":[{"byteLength":${size * 2}}],"bufferViews":[{"buffer":0,"byteLength":$size},{"buffer":0,"byteOffset":$size,"byteLength":$size}],
             "accessors":[{"bufferView":0,"componentType":5126,"count":${points.size},"type":"VEC3","min":$lo,"max":$hi},
             {"bufferView":1,"componentType":5126,"count":${points.size},"type":"VEC3"}]}
        """.trimIndent()
        val json = doc.padEnd((doc.length + 3) / 4 * 4).encodeToByteArray()
        return ByteBuffer.allocate(28 + json.size + size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x46546C67).putInt(2).putInt(capacity())
            putInt(json.size).putInt(0x4E4F534A).put(json)
            putInt(size * 2).putInt(0x004E4942)
            points.forEach { putFloat(it.x).putFloat(it.y).putFloat(it.z) }
            faces.forEach { face ->
                with(face.normal) { repeat(3) { putFloat(x).putFloat(y).putFloat(z) } }
            }
        }.array()
    }
}
