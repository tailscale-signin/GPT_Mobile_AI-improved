package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import dev.chungjungsoo.gptmobile.presentation.ui.studio.decodeStudioPhoto
import dev.chungjungsoo.gptmobile.studio.mesh.GLB_VERTEX_FLOATS
import dev.chungjungsoo.gptmobile.studio.mesh.GlbScene
import dev.chungjungsoo.gptmobile.studio.mesh.MeshFrames
import dev.chungjungsoo.gptmobile.studio.mesh.MeshLibrary
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.readGlbScene
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val EDGE = 240
private val thumbnailWorker = Dispatchers.IO.limitedParallelism(1)

internal data class GalleryThumbnail(val image: ImageBitmap, val triangles: Int? = null)

/** One decode at a time. Retain only small bitmaps in the open dialog, never paths, staged inputs or scenes. */
@Composable
internal fun galleryThumbnail(
    library: MeshLibrary?,
    row: MeshRecord,
    cache: LruCache<String, GalleryThumbnail>
): GalleryThumbnail? {
    if (library == null || row.phase != "done") return null
    val context = LocalContext.current.applicationContext
    val id = "${row.id}/${row.created}/${row.file}"
    return key(library, id) {
        val preview by produceState(cache.get(id)) {
            if (value != null) return@produceState
            value = try {
                withContext(thumbnailWorker) {
                    cache.get(id)?.let { return@withContext it }
                    val file = library.artifact(row)
                    when {
                        row.extension == "glb" -> {
                            val scene = readGlbScene(file)
                            val pixels = scene.galleryPixels { ensureActive() }
                            val bitmap = Bitmap.createBitmap(pixels, EDGE, EDGE, Bitmap.Config.ARGB_8888)
                            GalleryThumbnail(bitmap.asImageBitmap(), scene.info.triangles)
                        }
                        row.extension == "png" -> GalleryThumbnail(decodeStudioPhoto(context, file.path, EDGE).asImageBitmap())
                        row.extension == "zip" && row.operation == "turntable" -> {
                            val frames = MeshFrames(file, row.options.frames, minOf(row.options.texture, 1024))
                            val data = frames.read(0)
                            val options = BitmapFactory.Options().apply {
                                inSampleSize = 1
                                while (frames.edge / inSampleSize > EDGE) inSampleSize *= 2
                            }
                            val bitmap = requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size, options))
                            GalleryThumbnail(bitmap.asImageBitmap())
                        }
                        else -> null
                    }?.also {
                        ensureActive()
                        cache.put(id, it)
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // A missing or unsupported preview never prevents opening the record for recovery.
                null
            }
        }
        preview
    }
}

/**
 * Orthographic, depth-tested geometry with the mesh's base and vertex colours. This consumes its
 * own validated staging buffers and avoids creating an EGL context or decoding texture maps per tile.
 */
internal fun GlbScene.galleryPixels(checkActive: () -> Unit): IntArray {
    val pixels = IntArray(EDGE * EDGE)
    val depth = FloatArray(pixels.size) { Float.NEGATIVE_INFINITY }
    val extent = maxOf(info.width, info.height, info.depth).toDouble()
    var left = Float.POSITIVE_INFINITY
    var top = Float.POSITIVE_INFINITY
    var right = Float.NEGATIVE_INFINITY
    var bottom = Float.NEGATIVE_INFINITY
    for (part in parts) {
        val v = part.vertices
        for (p in 0 until v.limit() step GLB_VERTEX_FLOATS) {
            if (p % (4096 * GLB_VERTEX_FLOATS) == 0) checkActive()
            val x = ((v[p] - center[0]) / extent).toFloat()
            val y = ((v[p + 1] - center[1]) / extent).toFloat()
            val z = ((v[p + 2] - center[2]) / extent).toFloat()
            val u = .94f * x - .342f * z
            val w = .342f * x + .94f * z
            val h = -.978f * y + .208f * w
            v.put(p, u).put(p + 1, h).put(p + 2, .208f * y + .978f * w)
            left = minOf(left, u)
            right = maxOf(right, u)
            top = minOf(top, h)
            bottom = maxOf(bottom, h)
        }
    }
    val scale = EDGE * .92f / maxOf(right - left, bottom - top)
    require(scale.isFinite())
    val offsetX = (EDGE - (right + left) * scale) * .5f
    val offsetY = (EDGE - (bottom + top) * scale) * .5f
    // Bound pathological overdraw even for legal files with many overlapping full-size triangles.
    var budget = 8_000_000
    for (part in parts) {
        val v = part.vertices
        val faces = part.indices
        val colour = part.surface.color
        for (index in 0 until faces.limit() step 3) {
            if (index % 768 == 0) checkActive()
            val a = faces[index] * GLB_VERTEX_FLOATS
            val b = faces[index + 1] * GLB_VERTEX_FLOATS
            val c = faces[index + 2] * GLB_VERTEX_FLOATS
            val x = offsetX + v[a] * scale
            val y = offsetY + v[a + 1] * scale
            val bx = (v[b] - v[a]) * scale
            val by = (v[b + 1] - v[a + 1]) * scale
            val bz = (v[b + 2] - v[a + 2]) * scale
            val cx = (v[c] - v[a]) * scale
            val cy = (v[c + 1] - v[a + 1]) * scale
            val cz = (v[c + 2] - v[a + 2]) * scale
            val area = bx * cy - by * cx
            if (abs(area) < .0001f) continue
            val x0 = (x + minOf(0f, bx, cx)).toInt().coerceAtLeast(0)
            val y0 = (y + minOf(0f, by, cy)).toInt().coerceAtLeast(0)
            val x1 = (x + maxOf(0f, bx, cx)).toInt().coerceAtMost(EDGE - 1)
            val y1 = (y + maxOf(0f, by, cy)).toInt().coerceAtMost(EDGE - 1)
            budget -= (x1 - x0 + 1) * (y1 - y0 + 1)
            require(budget >= 0)
            val dx = (cy * bz - by * cz) / area
            val dy = (bx * cz - cx * bz) / area
            val facing = 1f / sqrt(1f + dx * dx + dy * dy)
            val light = (.45f * dx + .62f * dy + .64f) * facing
            val diffuse = .3f + .7f * light.coerceIn(0f, 1f)
            val rim = 27f * (1f - facing)
            fun channel(i: Int): Int {
                val tint = (v[a + 8 + i] + v[b + 8 + i] + v[c + 8 + i]) / 3f
                return (245f * diffuse * sqrt(colour[i] * tint) + rim + 7f).toInt().coerceAtMost(255)
            }
            val rgb = (255 shl 24) or (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
            for (py in y0..y1) {
                for (px in x0..x1) {
                    val u = ((px + .5f - x) * cy - (py + .5f - y) * cx) / area
                    val w = ((py + .5f - y) * bx - (px + .5f - x) * by) / area
                    if (u < 0 || w < 0 || u + w > 1f) continue
                    val k = py * EDGE + px
                    val z = v[a + 2] * scale + u * bz + w * cz
                    if (z > depth[k]) {
                        depth[k] = z
                        pixels[k] = rgb
                    }
                }
            }
        }
    }
    require(pixels.any { it != 0 })
    return pixels
}
