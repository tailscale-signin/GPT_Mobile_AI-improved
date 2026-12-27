package dev.chungjungsoo.gptmobile.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Runs the MediaPipe graphs with the existing LiteRT CPU runtime. No telemetry or network SDK. */
internal object StudioDeviceVision {
    private val slot = Mutex()
    val model = StudioModel(
        StudioRoute.DEVICE,
        "device-subject",
        "Center subject · Magic Touch",
        operations = listOf(StudioOperation.REMOVE_BACKGROUND),
        minReferences = 1,
        maxReferences = 1,
        price = "Offline",
        authority = StudioVisionPack.touch.sha256
    )

    fun installed(context: Context) = StudioVisionPack.installed(context)

    private fun samples(bitmap: Bitmap, edge: Int): IntArray {
        val scaled = Bitmap.createScaledBitmap(bitmap, edge, edge, true)
        try {
            return IntArray(edge * edge).also { scaled.getPixels(it, 0, edge, 0, 0, edge, edge) }
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    private suspend fun predict(context: Context, graph: StudioVisionPack.Graph, prepare: () -> FloatArray): FloatArray =
        withContext(Dispatchers.Default) {
            slot.withLock {
                val file = graph.file(context)
                check(graph.valid(file)) { "Install subject tools in Edit image to use this model." }
                check(StudioPreferences.read(context).imageEnabled) { "Enable Image Studio in Plugins & Tools." }
                val data = prepare()
                try {
                    ensureActive()
                    Environment.create(context.applicationContext, emptyMap()).use { env ->
                        val options = CompiledModel.Options(Accelerator.CPU).apply {
                            cpuOptions = CompiledModel.CpuOptions(numThreads = 2)
                        }
                        CompiledModel.create(file.absolutePath, options, env).use { compiled ->
                            // These v1 graphs have one unnamed signature, with one input and one output.
                            compiled.createInputBuffers(0).single().use { input ->
                                compiled.createOutputBuffers(0).single().use { output ->
                                    input.writeFloat(data)
                                    ensureActive()
                                    compiled.run(listOf(input), listOf(output), 0)
                                    ensureActive()
                                    output.readFloat()
                                }
                            }
                        }
                    }
                } catch (failure: LinkageError) {
                    throw IllegalStateException("Subject tools are unavailable on this device.", failure)
                } finally {
                    data.fill(0f)
                }
            }
        }

    suspend fun objects(context: Context, bitmap: Bitmap): List<String> = withContext(Dispatchers.Default) {
        val result = predict(context, StudioVisionPack.scene) {
            StudioSubjectMask.scene(samples(bitmap, StudioSubjectMask.SCENE_EDGE))
        }
        StudioSubjectMask.labels(result)
    }

    suspend fun selection(context: Context, bitmap: Bitmap, x: Float, y: Float): Bitmap = withContext(Dispatchers.Default) {
        val edge = StudioSubjectMask.TOUCH_EDGE
        val result = predict(context, StudioVisionPack.touch) { StudioSubjectMask.touch(samples(bitmap, edge), x, y) }
        Bitmap.createBitmap(StudioSubjectMask.matte(result), edge, edge, Bitmap.Config.ARGB_8888)
    }

    internal fun applyMask(photo: Bitmap, mask: Bitmap) {
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
        photo.setHasAlpha(true)
        Canvas(photo).drawBitmap(mask, null, Rect(0, 0, photo.width, photo.height), paint)
    }

    suspend fun render(context: Context, request: StudioRequest): StudioOutput = withContext(Dispatchers.IO) {
        require(request.model == model && request.operation == StudioOperation.REMOVE_BACKGROUND && request.mask == null && request.count == 1)
        val path = request.references.single()
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, options)
        require(options.outWidth in 1..2048 && options.outHeight in 1..2048 && options.outMimeType == "image/png")
        val photo = checkNotNull(
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inMutable = true })
        ) { "Choose the photo again." }
        try {
            val mask = selection(context, photo, 0.5f, 0.5f)
            try {
                applyMask(photo, mask)
            } finally {
                mask.recycle()
            }
            currentCoroutineContext().ensureActive()
            val out = ByteArrayOutputStream()
            check(photo.compress(Bitmap.CompressFormat.PNG, 100, out))
            StudioOutput(out.toByteArray(), StudioReceipt("Magic Touch", "MediaPipe · On device", "CPU", costUsd = 0.0))
        } finally {
            photo.recycle()
        }
    }
}
