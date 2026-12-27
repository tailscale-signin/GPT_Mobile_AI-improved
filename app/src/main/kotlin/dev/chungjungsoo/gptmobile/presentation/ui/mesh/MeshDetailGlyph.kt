package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Canvas as BitmapCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import dev.chungjungsoo.gptmobile.studio.mesh.OrbitSample.Point
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// All four thumbnails together use 784 KiB. Reopening the popup needs no new subdivision work.
private val detailImages = List(4) { level -> lazy { detailSphere(level) } }

@Composable
internal fun MeshDetailGlyph(level: Int, modifier: Modifier = Modifier) {
    val image by produceState<ImageBitmap?>(null, level) {
        value = withContext(Dispatchers.Default) { detailImages[level].value }
    }
    Canvas(modifier) {
        val side = size.minDimension.toInt()
        image?.let {
            drawImage(
                it,
                dstOffset = IntOffset((size.width.toInt() - side) / 2, (size.height.toInt() - side) / 2),
                dstSize = IntSize(side, side)
            )
        }
    }
}

/** Recursively subdivide an icosahedron and light each visible face using its actual normal. */
private fun detailSphere(level: Int): ImageBitmap {
    val image = ImageBitmap(224, 224)
    val canvas = BitmapCanvas(image)
    val path = Path()
    val fill = Paint().apply { isAntiAlias = false }
    val edge = Paint().apply {
        style = PaintingStyle.Stroke
        strokeWidth = 1.6f - .3f * level
        color = Color(0x44C8FFFF)
    }
    fun Point.dot(p: Point) = x * p.x + y * p.y + z * p.z
    val light = Point(-.54f, .77f, .45f).unit()
    val highlight = Point(-.36f, .51f, .79f).unit()
    fun face(a: Point, b: Point, c: Point, depth: Int) {
        if (depth > 0) {
            val ab = (a + b).unit()
            val bc = (b + c).unit()
            val ca = (c + a).unit()
            face(a, ab, ca, depth - 1)
            face(b, bc, ab, depth - 1)
            face(c, ca, bc, depth - 1)
            face(ab, bc, ca, depth - 1)
            return
        }
        val normal = (b - a).cross(c - a).unit()
        val n = if (normal.dot(a) < 0f) normal * -1f else normal
        if (n.z <= 0f) return
        val diffuse = (.19f + .81f * n.dot(light)).coerceAtLeast(0f)
        val glint = n.dot(highlight).coerceAtLeast(0f).pow(24)
        val rim = (1f - n.z).pow(3)
        fill.color = Color(
            red = (.025f + .14f * diffuse + .85f * glint + .20f * rim).coerceAtMost(1f),
            green = (.14f + .81f * diffuse + .33f * glint + .48f * rim).coerceAtMost(1f),
            blue = (.37f + .43f * diffuse + .36f * glint + .51f * rim + level * .03f).coerceAtMost(1f)
        )
        path.reset()
        path.moveTo(112 + 94 * a.x, 112 - 94 * a.y)
        path.lineTo(112 + 94 * b.x, 112 - 94 * b.y)
        path.lineTo(112 + 94 * c.x, 112 - 94 * c.y)
        path.close()
        canvas.drawPath(path, fill)
        canvas.drawPath(path, edge)
    }
    val pole = Point(0f, .96f, .28f)
    val ring = List(10) { i ->
        val angle = i * PI / 5 + .18
        val y = if (i % 2 == 0) 1f else -1f
        val z = 2 * sin(angle).toFloat()
        (pole * y + Point(2 * cos(angle).toFloat(), -.28f * z, .96f * z)).unit()
    }
    ring.forEachIndexed { i, a ->
        val b = ring[(i + 2) % 10]
        face(a, b, ring[(i + 1) % 10], level)
        face(a, b, if (i % 2 == 0) pole else pole * -1f, level)
    }
    return image
}
