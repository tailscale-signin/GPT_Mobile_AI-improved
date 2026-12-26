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
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object StudioPixels {
    /** Only flood colours connected to a border, preserving isolated matching areas. */
    fun cutout(pixels: IntArray, width: Int) {
        require(width > 0 && pixels.size >= width && pixels.size % width == 0)
        val queue = IntArray(pixels.size)
        var head = 0
        var tail = 0
        val corners = intArrayOf(pixels.first(), pixels[width - 1], pixels[pixels.size - width], pixels.last())
        fun visit(index: Int) {
            val pixel = pixels[index]
            if (pixel ushr 24 == 0) return
            if (corners.none { bg ->
                    abs((pixel shr 16 and 255) - (bg shr 16 and 255)) +
                        abs((pixel shr 8 and 255) - (bg shr 8 and 255)) + abs((pixel and 255) - (bg and 255)) < 52
                }
            ) {
                return
            }
            pixels[index] = 0
            queue[tail++] = index
        }
        for (x in 0 until width) {
            visit(x)
            visit(pixels.size - width + x)
        }
        for (row in pixels.indices step width) {
            visit(row)
            visit(row + width - 1)
        }
        while (head < tail) {
            val index = queue[head++]
            if (index >= width) visit(index - width)
            if (index + width < pixels.size) visit(index + width)
            if (index % width != 0) visit(index - 1)
            if (index % width != width - 1) visit(index + 1)
        }
        require(tail in 1 until pixels.size) { "Try a photo with a distinct, solid background." }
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

    private fun decode(context: Context, value: String): Bitmap {
        val source = if (value.startsWith("content://")) {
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
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
            val (w, h) = info.size.width to info.size.height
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
            val bitmap = decode(context, source)
            try {
                bitmap.png(file)
                total += file.length()
                require(total <= 40L * 1024 * 1024) { "Choose fewer or smaller references." }
            } finally {
                bitmap.recycle()
            }
            return file.absolutePath
        }
        val refs = request.references.mapIndexed { index, source -> copy(source, "reference-$index.png") }
        return request.copy(references = refs, mask = request.mask?.let { copy(it, "selection.png") })
    }

    fun prepare(dir: File, request: StudioRequest): StudioRequest {
        if (request.operation != StudioOperation.EXPAND) return StudioPolicy.prepare(request)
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
        val factor = if (request.operation == StudioOperation.UPSCALE) 2 else 1
        val w = input.width * factor
        val h = input.height * factor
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
                val pixels = IntArray(w * h)
                output.getPixels(pixels, 0, w, 0, 0, w, h)
                StudioPixels.cutout(pixels, w)
                output.setPixels(pixels, 0, w, 0, 0, w, h)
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
            val data = ByteArrayOutputStream()
            check(output.compress(Bitmap.CompressFormat.PNG, 100, data))
            return StudioOutput(data.toByteArray(), StudioReceipt(tools.id, "Android photo tools", "CPU", costUsd = 0.0))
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

    suspend fun materialize(dir: File, job: StudioJob, working: StudioRequest, output: StudioOutput, millis: Long): StudioImage {
        val data = output.bytes
        require(data.size in 1..48 * 1024 * 1024)
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, opts)
        require(opts.outWidth > 0 && opts.outHeight > 0 && opts.outWidth.toLong() * opts.outHeight <= 16_777_216L) { "Invalid image or unsupported dimensions." }
        val ext = when (opts.outMimeType) {
            "image/png" -> "png"
            "image/jpeg" -> "jpg"
            "image/webp" -> "webp"
            else -> error("Unsupported image type")
        }
        val id = UUID.randomUUID().toString()
        val dest = File(dir, id + if (working.mask != null) ".png" else ".$ext")
        if (working.mask != null) {
            composite(working, data, dest)
            BitmapFactory.decodeFile(dest.path, opts)
        } else {
            val check = BitmapFactory.Options().apply { inSampleSize = 16 }
            requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size, check)).recycle()
            dest.writeBytes(data)
        }
        return StudioImage(id, job.roomId, dest.path, job.request, output.receipt.copy(durationMs = output.receipt.durationMs ?: millis), opts.outWidth, opts.outHeight, dest.length(), System.currentTimeMillis(), jobId = job.id)
    }
}
