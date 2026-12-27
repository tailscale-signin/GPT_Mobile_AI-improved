package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import java.io.StringReader
import javax.xml.parsers.SAXParserFactory
import kotlin.math.max
import kotlin.math.roundToInt
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

/**
 * A small, static subset for legacy illustration replies. Paint primitives only.
 * No browser, font loader, active elements, DTDs, references or external resources.
 */
internal object LegacySvgRaster {
    private const val MAX_EDGE = 896
    private val coordinates = Regex("""[\s,]+""")
    private val attributes = setOf(
        "xmlns", "viewBox", "width", "height", "x", "y", "cx", "cy", "rx", "ry", "r", "x1", "y1", "x2", "y2",
        "fill", "stroke", "stroke-width", "font-size", "font-weight", "font-family", "text-anchor", "points"
    )

    fun render(xml: String): Bitmap? {
        if (xml.length !in 1..24_576 || !xml.startsWith("<svg") || "<!" in xml || "<?" in xml) return null
        val handler = Raster()
        return try {
            SAXParserFactory.newInstance().newSAXParser().parse(InputSource(StringReader(xml)), handler)
            handler.bitmap?.takeIf { handler.shapes > 0 }
        } catch (_: Exception) {
            handler.bitmap?.recycle()
            null
        }
    }

    private class Raster : DefaultHandler() {
        var bitmap: Bitmap? = null
        var shapes = 0
        private lateinit var canvas: Canvas
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var current: Map<String, String>? = null
        private val label = StringBuilder()

        override fun resolveEntity(publicId: String?, systemId: String?): InputSource = error("External resources unavailable")

        override fun startElement(uri: String?, localName: String?, name: String, attrs: Attributes) {
            require(current == null && attrs.length <= 20)
            val a = (0 until attrs.length).associate {
                val key = attrs.getQName(it)
                require(key in attributes && attrs.getValue(it).length <= if (key == "points") 2048 else 128)
                key to attrs.getValue(it)
            }
            require(a["xmlns"] == null || a["xmlns"] == "http://www.w3.org/2000/svg")
            if (bitmap == null) {
                require(name == "svg")
                val box = a["viewBox"]?.let(::numbers) ?: listOf(0f, 0f, a.number("width"), a.number("height"))
                require(box.size == 4 && box[2] in 1f..16_384f && box[3] in 1f..16_384f)
                val scale = minOf(1f, MAX_EDGE / max(box[2], box[3]))
                val target = Bitmap.createBitmap((box[2] * scale).roundToInt(), (box[3] * scale).roundToInt(), Bitmap.Config.ARGB_8888)
                bitmap = target
                canvas = Canvas(target)
                canvas.scale(scale, scale)
                canvas.translate(-box[0], -box[1])
            } else {
                require(name in setOf("rect", "circle", "ellipse", "line", "polygon", "polyline", "text") && ++shapes <= 192)
                current = a
                label.setLength(0)
            }
        }

        override fun characters(chars: CharArray, start: Int, length: Int) {
            require(label.length + length <= 1024)
            label.append(chars, start, length)
        }

        override fun endElement(uri: String?, localName: String?, name: String) {
            val a = current ?: return
            current = null
            if (name != "line" && a["fill"] != "none") {
                paint.style = Paint.Style.FILL
                paint.color = colour(a["fill"] ?: "black")
                draw(name, a)
            }
            a["stroke"]?.takeUnless { it == "none" }?.let {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = a.number("stroke-width", 1f).also { require(it in 0f..128f) }
                paint.color = colour(it)
                draw(name, a)
            }
        }

        private fun draw(tag: String, a: Map<String, String>) {
            val x = a.number("x")
            val y = a.number("y")
            when (tag) {
                "rect" -> {
                    val rx = a.number("rx")
                    canvas.drawRoundRect(x, y, x + a.number("width"), y + a.number("height"), rx, a.number("ry", rx), paint)
                }
                "circle" -> canvas.drawCircle(a.number("cx"), a.number("cy"), a.number("r"), paint)
                "ellipse" -> {
                    val cx = a.number("cx")
                    val cy = a.number("cy")
                    val rx = a.number("rx")
                    val ry = a.number("ry")
                    canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, paint)
                }
                "line" -> canvas.drawLine(a.number("x1"), a.number("y1"), a.number("x2"), a.number("y2"), paint)
                "polygon", "polyline" -> {
                    val p = numbers(a.getValue("points"))
                    require(p.size in 4..256 && p.size % 2 == 0)
                    val path = Path()
                    path.moveTo(p[0], p[1])
                    for (index in 2 until p.size step 2) path.lineTo(p[index], p[index + 1])
                    if (tag == "polygon") path.close()
                    canvas.drawPath(path, paint)
                }
                "text" -> {
                    paint.textSize = a.number("font-size", 16f).also { require(it in 1f..256f) }
                    paint.typeface = if (a["font-weight"] in setOf("bold", "700")) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    paint.textAlign = when (a["text-anchor"]) {
                        "middle" -> Paint.Align.CENTER
                        "end" -> Paint.Align.RIGHT
                        else -> Paint.Align.LEFT
                    }
                    canvas.drawText(label.toString(), x, y, paint)
                }
            }
        }
    }

    private fun colour(raw: String): Int = Color.parseColor(
        if (raw.length == 4 && raw.startsWith('#')) "#${raw[1]}${raw[1]}${raw[2]}${raw[2]}${raw[3]}${raw[3]}" else raw
    )

    private fun coordinate(raw: String) = raw.removeSuffix("px").toFloat().also { require(it in -32_768f..32_768f) }
    private fun numbers(value: String) = value.trim().split(coordinates).map(::coordinate)
    private fun Map<String, String>.number(name: String, fallback: Float = 0f) = get(name)?.let(::coordinate) ?: fallback
}
