package dev.chungjungsoo.gptmobile.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import java.io.File
import java.util.BitSet
import java.util.UUID
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Preserve the original grid. Never quietly downsample in order to advertise an upscale. */
internal fun photoOutputSize(width: Int, height: Int, operation: StudioOperation): Pair<Int, Int>? {
    val pixels = width.toLong() * height
    if (width !in 1..8192 || height !in 1..8192 || pixels > 16_777_216L) return null
    if (operation != StudioOperation.UPSCALE) return width to height
    val factor = minOf(2.0, sqrt(16_777_216.0 / pixels), 8192.0 / maxOf(width, height))
    val w = (width * factor).toInt()
    val h = (height * factor).toInt()
    return if (w > width && h > height) w to h else null
}

internal object StudioPixels {
    /** Flood across tile boundaries with two bit masks. Never allocate full-image pixel or queue arrays. */
    fun background(width: Int, height: Int, corners: IntArray, read: (Int, IntArray) -> Unit): BitSet {
        val count = width * height
        val candidates = BitSet(count)
        val connected = BitSet(count)
        val row = IntArray(width)
        for (y in 0 until height) {
            read(y, row)
            for (x in 0 until width) {
                val pixel = row[x]
                if (pixel ushr 24 != 0 &&
                    corners.any { bg ->
                        abs((pixel shr 16 and 255) - (bg shr 16 and 255)) +
                            abs((pixel shr 8 and 255) - (bg shr 8 and 255)) + abs((pixel and 255) - (bg and 255)) < 52
                    }
                ) {
                    candidates.set(y * width + x)
                }
            }
        }
        var queue = IntArray(maxOf(4, 2 * width + 2 * height))
        var head = 0
        var tail = 0
        fun visit(index: Int) {
            if (!candidates[index]) return
            candidates.clear(index)
            connected.set(index)
            if (tail == queue.size) {
                if (head < tail / 2) {
                    queue = queue.copyOf(queue.size * 2)
                } else {
                    queue.copyInto(queue, 0, head, tail)
                    tail -= head
                    head = 0
                }
            }
            queue[tail++] = index
        }
        for (x in 0 until width) {
            visit(x)
            visit(count - width + x)
        }
        for (y in 0 until count step width) {
            visit(y)
            visit(y + width - 1)
        }
        while (head < tail) {
            val index = queue[head++]
            if (index >= width) visit(index - width)
            if (index + width < count) visit(index + width)
            if (index % width != 0) visit(index - 1)
            if (index % width != width - 1) visit(index + 1)
        }
        require(connected.cardinality() in 1 until count) { "Try a photo with a distinct, solid background." }
        return connected
    }

    fun cutout(pixels: IntArray, width: Int) {
        require(width > 0 && pixels.size >= width && pixels.size % width == 0)
        val corners = intArrayOf(pixels.first(), pixels[width - 1], pixels[pixels.size - width], pixels.last())
        val background = background(width, pixels.size / width, corners) { y, row ->
            pixels.copyInto(row, 0, y * width, (y + 1) * width)
        }
        for (i in pixels.indices) if (background[i]) pixels[i] = 0
    }

    fun blend(source: Int, generated: Int, weight: Int): Int {
        if (weight <= 0) return source
        if (weight >= 255) return generated
        var output = 0
        for (shift in 0..24 step 8) {
            val value = ((source ushr shift and 255) * (255 - weight) + (generated ushr shift and 255) * weight + 127) / 255
            output = output or (value shl shift)
        }
        return output
    }

    fun sharpen(previous: IntArray, row: IntArray, next: IntArray, out: IntArray) {
        for (x in row.indices) {
            val center = row[x]
            if (x == 0 || x == row.lastIndex) {
                out[x] = center
                continue
            }
            var value = center and -0x1000000
            for (shift in 0..16 step 8) {
                val c = center ushr shift and 255
                val sum = (row[x - 1] ushr shift and 255) + (row[x + 1] ushr shift and 255) +
                    (previous[x] ushr shift and 255) + (next[x] ushr shift and 255)
                value = value or ((c + (4 * c - sum) / 6).coerceIn(0, 255) shl shift)
            }
            out[x] = value
        }
    }
}

internal object StudioFiles {
    val tools = StudioModel(
        StudioRoute.DEVICE,
        "device-tools",
        "Photo tools · CPU",
        operations = listOf(StudioOperation.UPSCALE, StudioOperation.REMOVE_BACKGROUND, StudioOperation.ENHANCE),
        minReferences = 1,
        maxReferences = 1
    )

    private fun Bitmap.png(file: File) {
        file.outputStream().buffered().use { check(compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun source(context: Context, value: String): ImageDecoder.Source = if (value.startsWith("content://")) {
        ImageDecoder.createSource(context.contentResolver, Uri.parse(value))
    } else {
        val file = File(if (value.startsWith("file://")) requireNotNull(Uri.parse(value).path) else value).canonicalFile
        require(
            listOf(context.filesDir, context.cacheDir, context.noBackupFilesDir).any {
                file.path.startsWith(it.canonicalPath + File.separator)
            }
        ) { "Choose this image again with the photo picker." }
        ImageDecoder.createSource(file)
    }

    fun photoSize(context: Context, value: String, operation: StudioOperation): Pair<Int, Int>? {
        var size: Pair<Int, Int>? = null
        ImageDecoder.decodeBitmap(source(context, value)) { decoder, info, _ ->
            size = photoOutputSize(info.size.width, info.size.height, operation)
            decoder.setTargetSize(1, 1)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }.recycle()
        return size
    }

    private fun decode(context: Context, value: String, localTool: StudioOperation?): Bitmap {
        return ImageDecoder.decodeBitmap(source(context, value)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
            val (w, h) = info.size.width to info.size.height
            if (localTool != null) {
                require(photoOutputSize(w, h, localTool) != null) { "Photo too large for this tool. Choose a smaller image." }
                return@decodeBitmap
            }
            val scale = minOf(1.0, 2048.0 / maxOf(w, h))
            decoder.setTargetSize(maxOf(1, (w * scale).toInt()), maxOf(1, (h * scale).toInt()))
        }
    }

    /** Decoding applies EXIF orientation and strips camera and location metadata. */
    suspend fun stage(context: Context, dir: File, request: StudioRequest): StudioRequest {
        check(dir.mkdirs() || dir.isDirectory)
        var total = 0L
        suspend fun copy(source: String, name: String): String {
            currentCoroutineContext().ensureActive()
            val file = File(dir, name)
            val tool = request.operation.takeIf { request.model == tools }
            val bitmap = decode(context, source, tool)
            try {
                bitmap.png(file)
                total += file.length()
                require(total <= (if (tool != null) 72 else 40) * STUDIO_MIB) { "Choose fewer or smaller references." }
            } finally {
                bitmap.recycle()
            }
            return file.absolutePath
        }
        val refs = request.references.mapIndexed { index, source -> copy(source, "reference-$index.png") }
        return request.copy(references = refs, mask = request.mask?.let { copy(it, "selection.png") })
    }

    fun prepare(dir: File, request: StudioRequest): StudioRequest {
        if (request.operation != StudioOperation.EXPAND || request.model.route == StudioRoute.FREE && request.model.provider == "imagekit") return StudioPolicy.prepare(request)
        val original = requireNotNull(BitmapFactory.decodeFile(request.references.first()))
        val canvas = Bitmap.createBitmap(original.width * 5 / 4, original.height * 5 / 4, Bitmap.Config.ARGB_8888)
        val rect = Rect(0, 0, original.width, original.height).apply { offset((canvas.width - width()) / 2, (canvas.height - height()) / 2) }
        val input = File(dir, "canvas.png")
        val mask = File(dir, "border.png")
        try {
            Canvas(canvas).apply {
                drawBitmap(original, null, rect, null)
                canvas.png(input)
                drawColor(Color.WHITE)
                drawRect(rect, Paint().apply { color = Color.BLACK })
                canvas.png(mask)
            }
        } finally {
            canvas.recycle()
            original.recycle()
        }
        return StudioPolicy.prepare(request.copy(references = listOf(input.path) + request.references.drop(1), mask = mask.path))
    }

    suspend fun photoTools(request: StudioRequest): StudioOutput {
        val input = requireNotNull(BitmapFactory.decodeFile(request.references.single()))
        val (w, h) = checkNotNull(photoOutputSize(input.width, input.height, request.operation)) {
            input.recycle()
            "Photo too large for this tool. Choose a smaller image."
        }
        val output = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            if (request.operation == StudioOperation.ENHANCE) {
                val matrix = ColorMatrix().apply {
                    setSaturation(1.09f)
                    postConcat(ColorMatrix(floatArrayOf(1.06f, 0f, 0f, 0f, -4f, 0f, 1.06f, 0f, 0f, -4f, 0f, 0f, 1.06f, 0f, -4f, 0f, 0f, 0f, 1f, 0f)))
                }
                paint.colorFilter = ColorMatrixColorFilter(matrix)
            }
            Canvas(output).drawBitmap(input, null, Rect(0, 0, w, h), paint)
            input.recycle()
            if (request.operation == StudioOperation.REMOVE_BACKGROUND) {
                val corners = intArrayOf(output.getPixel(0, 0), output.getPixel(w - 1, 0), output.getPixel(0, h - 1), output.getPixel(w - 1, h - 1))
                val context = currentCoroutineContext()
                val background = StudioPixels.background(w, h, corners) { y, row ->
                    context.ensureActive()
                    output.getPixels(row, 0, w, 0, y, w, 1)
                }
                val tile = IntArray(w * 32)
                for (y in 0 until h step 32) {
                    context.ensureActive()
                    val rows = minOf(32, h - y)
                    output.getPixels(tile, 0, w, 0, y, w, rows)
                    for (i in 0 until w * rows) if (background[y * w + i]) tile[i] = 0
                    output.setPixels(tile, 0, w, 0, y, w, rows)
                }
            } else {
                val rows = Array(3) { IntArray(w) }
                val result = IntArray(w)
                for (y in 0 until h) {
                    currentCoroutineContext().ensureActive()
                    output.getPixels(rows[y % 3], 0, w, 0, y, w, 1)
                    if (y >= 2) {
                        StudioPixels.sharpen(rows[(y - 2) % 3], rows[(y - 1) % 3], rows[y % 3], result)
                        output.setPixels(result, 0, w, 0, y - 1, w, 1)
                    }
                }
            }
            // Stream the PNG into this job's staging directory instead of retaining two large byte arrays.
            val file = File(File(request.references.single()).parentFile, "photo-output.part")
            output.png(file)
            return StudioOutput(ByteArray(0), StudioReceipt(tools.id, "Android photo tools", "CPU", costUsd = 0.0), file)
        } finally {
            input.recycle()
            output.recycle()
        }
    }

    private suspend fun composite(working: StudioRequest, bytes: ByteArray, dest: File) {
        val original = requireNotNull(BitmapFactory.decodeFile(working.references.first()))
        val w = original.width
        val h = original.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val region = Rect(0, 0, w, h)
        val rows = Array(3) { IntArray(w) }
        val edit = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        Canvas(out).drawBitmap(edit, null, region, Paint(Paint.FILTER_BITMAP_FLAG))
        edit.recycle()
        val matte = requireNotNull(BitmapFactory.decodeFile(working.mask))
        val mask = Bitmap.createScaledBitmap(matte, w, h, true)
        if (mask !== matte) matte.recycle()
        try {
            for (y in 0 until h) {
                currentCoroutineContext().ensureActive()
                original.getPixels(rows[0], 0, w, 0, y, w, 1)
                out.getPixels(rows[1], 0, w, 0, y, w, 1)
                mask.getPixels(rows[2], 0, w, 0, y, w, 1)
                for (x in 0 until w) rows[1][x] = StudioPixels.blend(rows[0][x], rows[1][x], rows[2][x] and 255)
                out.setPixels(rows[1], 0, w, 0, y, w, 1)
            }
            out.png(dest)
        } finally {
            mask.recycle()
            out.recycle()
            original.recycle()
        }
    }

    suspend fun materialize(
        dir: File,
        job: StudioJob,
        working: StudioRequest,
        output: StudioOutput,
        millis: Long,
        renderElapsedMs: Long? = null
    ): StudioImage {
        val data = output.bytes
        val photo = output.stagedPhoto
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        if (photo != null) {
            require(working.model == tools && working.mask == null && photo == File(dir, "photo-output.part") && photo.length() in 1..72 * STUDIO_MIB)
            BitmapFactory.decodeFile(photo.path, opts)
        } else {
            require(data.size in 1..48 * 1024 * 1024)
            BitmapFactory.decodeByteArray(data, 0, data.size, opts)
        }
        require(opts.outWidth > 0 && opts.outHeight > 0 && opts.outWidth.toLong() * opts.outHeight <= 16_777_216L) { "Invalid image or unsupported dimensions." }
        val ext = when (opts.outMimeType) {
            "image/png" -> "png"
            "image/jpeg" -> "jpg"
            "image/webp" -> "webp"
            else -> error("Unsupported image type")
        }
        val id = UUID.randomUUID().toString()
        val caption = job.request.localCaption
        require(caption.length <= 240)
        val dest = File(dir, id + if (working.mask != null) ".png" else ".$ext")
        if (photo != null) {
            check(photo.renameTo(dest))
        } else if (working.mask != null) {
            composite(working, data, dest)
            BitmapFactory.decodeFile(dest.path, opts)
        } else {
            val check = BitmapFactory.Options().apply { inSampleSize = 16 }
            requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size, check)).recycle()
            dest.outputStream().use { stream ->
                stream.write(data)
                stream.fd.sync()
            }
        }
        check(dest.isFile && dest.length() > 0 && (photo != null || working.mask != null || dest.length() == data.size.toLong())) {
            "Image could not be saved."
        }
        val saved = BitmapFactory.Options().apply { inSampleSize = 16 }
        checkNotNull(BitmapFactory.decodeFile(dest.path, saved)) { "Saved image could not be decoded." }.recycle()
        val captioned = if (caption.isBlank()) null else captionStudioImage(dest, caption, opts.outWidth, opts.outHeight)
        val result = captioned ?: dest
        return StudioImage(
            id, job.roomId, result.path, job.request, output.receipt.copy(durationMs = output.receipt.durationMs ?: millis.takeIf { it > 0 }, renderElapsedMs = renderElapsedMs),
            opts.outWidth, opts.outHeight, result.length(), System.currentTimeMillis(), jobId = job.id,
            captionSkipped = caption.isNotBlank() && captioned == null
        )
    }
}
