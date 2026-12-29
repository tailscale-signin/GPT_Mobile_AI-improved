package dev.chungjungsoo.gptmobile.studio.mesh

import dev.chungjungsoo.gptmobile.studio.mesh.OrbitSample.Point
import java.nio.FloatBuffer
import java.nio.IntBuffer
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The Create page's local Scout. The solids are grouped by finish, so the renderer
 * needs one draw call per material. Nothing is imported into the user's library.
 */
internal object ScoutSample {
    private fun finish(red: Float, green: Float, blue: Float, metal: Float, roughness: Float, glow: Float = 0f) = GlbSurface(
        floatArrayOf(red, green, blue, 1f),
        floatArrayOf(red * glow, green * glow, blue * glow),
        metal, roughness, 1f, 1f, IntArray(5) { -1 }, "OPAQUE", .5f, false
    )

    private val enamel = finish(.88f, .91f, .91f, .17f, .26f)
    private val orange = finish(1f, .22f, .024f, .18f, .25f)
    private val rubber = finish(.009f, .012f, .019f, .08f, .52f)
    private val steel = finish(.23f, .29f, .31f, .82f, .23f)
    private val glass = finish(.002f, .011f, .016f, .57f, .16f)
    private val mint = finish(.23f, 1f, .88f, .09f, .2f, 2.4f)

    private class Solid(val finish: GlbSurface, val origin: Point, val half: Point, val radius: Float, val angle: Float) {
        // Additional bevel segments on the helmet and ear cups keep their silhouettes smooth.
        val side = if (radius >= .43f && half.x > 1f) {
            10
        } else if (radius >= .37f) {
            8
        } else {
            6
        }
        val vertexCount = 6 * side * side
        val indexCount = 6 * (side - 1) * (side - 1) * 6
    }

    private fun solids() = buildList {
        fun box(material: GlbSurface, x: Float, y: Float, z: Float, width: Float, height: Float, depth: Float, round: Float, roll: Float = 0f) {
            add(Solid(material, Point(x, y, z), Point(width, height, depth) * .5f, round, roll))
        }

        // Head components share a slight roll. The glass, eyes and mouth move together.
        fun head(material: GlbSurface, x: Float, y: Float, z: Float, width: Float, height: Float, depth: Float, round: Float, roll: Float = 0f) {
            val tip = .105f
            box(material, x * cos(tip) - y * sin(tip), 2.83f + y * cos(tip) + x * sin(tip), z, width, height, depth, round, tip + roll)
        }
        head(enamel, 0f, 0f, -.06f, 2.32f, 1.68f, 1.52f, .55f)
        head(rubber, 0f, 0f, .255f, 2.30f, 1.655f, 1.01f, .48f)
        head(orange, 0f, 0f, .345f, 2.284f, 1.642f, 1.01f, .48f)
        head(rubber, 0f, 0f, .45f, 2.16f, 1.51f, .955f, .45f)
        head(glass, 0f, 0f, .535f, 2.073f, 1.425f, .89f, .43f)
        head(steel, .7f, 1.1f, -.25f, .056f, .57f, .056f, .028f, -.24f)
        head(rubber, .63f, .82f, -.24f, .227f, .133f, .227f, .06f)
        head(orange, .77f, 1.35f, -.26f, .235f, .235f, .235f, .12f)
        for (i in -3..3) {
            val x = i * .037f
            head(mint, x, -.16f + 3 * x * x, .981f, .054f, .034f, .03f, .017f, 6 * x)
        }
        box(rubber, 0f, 1.96f, 0f, .63f, .38f, .63f, .15f)
        box(steel, 0f, 1.16f, 0f, 1.07f, .41f, .81f, .19f)
        box(enamel, 0f, 1.46f, 0f, 1.19f, .982f, .92f, .34f)
        box(orange, 0f, 1.50f, .42f, .806f, .47f, .187f, .087f)
        box(rubber, -.147f, 1.50f, .51f, .382f, .219f, .042f, .03f)
        box(rubber, 0f, 1.47f, -.39f, .96f, .87f, .64f, .19f)
        box(orange, 0f, 1.48f, -.653f, .78f, .75f, .32f, .118f)
        repeat(4) { box(rubber, 0f, 1.52f - .071f * it, -.818f, .49f, .032f, .052f, .014f) }
        repeat(3) { box(if (it == 2) rubber else mint, .153f + .061f * it, 1.51f, .515f, .031f, .124f, .026f, .012f) }
        for (side in listOf(-1f, 1f)) {
            head(mint, .38f * side, .027f, .979f, .128f, .47f, .076f, .064f)
            repeat(3) { head(orange, side * (.454f + .069f * it), -.213f, .966f, .031f, .068f, .045f, .014f, -.26f) }
            head(rubber, side * 1.135f, -.03f, -.035f, .27f, .89f, .89f, .45f)
            head(steel, side * 1.215f, -.03f, -.035f, .26f, .82f, .82f, .41f)
            head(enamel, side * 1.287f, -.03f, -.035f, .23f, .75f, .75f, .38f)
            head(rubber, side * 1.36f, -.03f, -.035f, .16f, .55f, .55f, .28f)
            head(orange, side * 1.418f, -.03f, -.035f, .11f, .41f, .41f, .21f)
            head(mint, side * 1.45f, -.03f, -.035f, .08f, .21f, .21f, .11f)
            head(rubber, side * 1.48f, -.03f, -.035f, .05f, .14f, .14f, .07f)
            val arm = .26f * side
            box(rubber, .675f * side, 1.61f, 0f, .46f, .43f, .43f, .22f)
            box(enamel, .765f * side, 1.40f, .04f, .414f, .33f, .41f, .095f, arm)
            box(orange, .8f * side, 1.28f, .08f, .42f, .077f, .417f, .038f, arm)
            box(steel, .834f * side, 1.11f, .15f, .39f, .32f, .38f, .09f, arm)
            box(orange, .86f * side, 1.023f, .18f, .398f, .096f, .398f, .046f, arm)
            for (finger in listOf(-1f, 1f)) {
                box(rubber, .87f * side + finger * .108f, .835f, .24f, .124f, .357f, .188f, .06f, .17f * finger)
            }
            box(rubber, .36f * side, .91f, 0f, .38f, .45f, .38f, .175f)
            box(steel, .36f * side, .807f, .047f * side, .389f, .091f, .39f, .045f)
            box(enamel, .383f * side, .668f, .083f * side, .418f, .22f, .428f, .063f)
            box(orange, .407f * side, .546f, .084f + .119f * side, .489f, .32f, .678f, .135f)
            box(rubber, .414f * side, .406f, .078f + .119f * side, .482f, .14f, .66f, .067f)
        }
    }

    // Subdivide each face around its bevels. Project the rounded edges onto a
    // quarter ellipse and the corners onto an ellipsoid with smooth normals.
    private fun Solid.append(points: FloatBuffer, faces: IntBuffer) {
        val halfSize = floatArrayOf(half.x, half.y, half.z)
        val bevel = FloatArray(3) { min(radius, halfSize[it] * .97f) }
        val steps = side / 2 - 1
        val outer = FloatArray(side) { i ->
            (if (i < side / 2) i - steps else i - steps - 1).toFloat() / steps
        }
        val coordinates = IntArray(3)
        val p = FloatArray(3)
        val n = FloatArray(3)
        val c = cos(angle)
        val s = sin(angle)
        for (face in 0 until 6) {
            val start = points.position() / GLB_VERTEX_FLOATS
            val axis = face / 2
            val front = face % 2 == 0
            coordinates[axis] = if (front) side - 1 else 0
            for (j in 0 until side) {
                coordinates[(axis + 2) % 3] = j
                for (i in 0 until side) {
                    coordinates[(axis + 1) % 3] = i
                    val magnitude = kotlin.math.sqrt(1f + outer[i] * outer[i] + outer[j] * outer[j])
                    for (k in 0..2) {
                        val section = coordinates[k]
                        val direction = outer[section] / magnitude
                        val sign = if (section < side / 2) -1f else 1f
                        p[k] = sign * (halfSize[k] - bevel[k]) + bevel[k] * direction
                        n[k] = direction / bevel[k]
                    }
                    points.put(origin.x + c * p[0] - s * p[1]).put(origin.y + s * p[0] + c * p[1]).put(origin.z + p[2])
                    points.put(c * n[0] - s * n[1]).put(s * n[0] + c * n[1]).put(n[2])
                    points.put(0f).put(0f).put(1f).put(1f).put(1f).put(1f)
                    if (i == 0 || j == 0) continue
                    val d = start + j * side + i
                    val a = d - side - 1
                    val b = if (front) a + 1 else d - 1
                    val cIndex = if (front) d - 1 else a + 1
                    faces.put(a).put(b).put(d).put(a).put(d).put(cIndex)
                }
            }
        }
    }

    fun scene(): GlbScene {
        val solids = solids()
        val parts = solids.groupBy { it.finish }.map { (surface, group) ->
            val points = directBuffer(group.sumOf { it.vertexCount } * GLB_VERTEX_FLOATS).asFloatBuffer()
            val faces = directBuffer(group.sumOf { it.indexCount }).asIntBuffer()
            for (solid in group) solid.append(points, faces)
            points.rewind()
            faces.rewind()
            GlbPart(points, faces, surface, false)
        }
        val low = FloatArray(3) { Float.POSITIVE_INFINITY }
        val high = FloatArray(3) { Float.NEGATIVE_INFINITY }
        for (part in parts) {
            for (base in 0 until part.vertices.limit() step GLB_VERTEX_FLOATS) {
                for (axis in 0..2) {
                    val value = part.vertices[base + axis]
                    low[axis] = minOf(low[axis], value)
                    high[axis] = maxOf(high[axis], value)
                }
            }
        }
        val extent = FloatArray(3) { high[it] - low[it] }
        val info = GlbInfo(solids.sumOf { it.indexCount } / 3, parts.size, solids.sumOf { it.vertexCount }, extent[0], extent[1], extent[2])
        return GlbScene(info, FloatArray(3) { (low[it] + high[it]) * .5f }, parts, emptyList(), emptyList())
    }
}
