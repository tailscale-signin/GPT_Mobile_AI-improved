package dev.chungjungsoo.gptmobile.studio

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import dev.melo.gptmobile.plugin.PluginProtocol
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

internal object ImageStudioClient {
    suspend fun generate(
        context: Context,
        prompt: String,
        negative: String,
        steps: Int,
        seed: Long,
        strength: Float,
        source: Uri?
    ): Bitmap = withContext(Dispatchers.IO) {
        check(StudioPreferences.read(context).imageEnabled) { "Enable Image Studio in Plugins & Tools." }
        require(prompt.isNotBlank() && prompt.length <= 2000 && negative.length <= 2000)
        require(steps in 1..50 && strength in 0.01f..1f)
        check(ImageStudioModels.model(context) != null) { "Import a compatible Stable Diffusion model first" }
        val id = UUID.randomUUID().toString()
        val directory = imageJobDirectory(context, id)
        check(directory.mkdirs())
        try {
            FileRequest.write(directory, prompt, negative, steps, seed, strength)
            if (source != null) {
                val image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, source)) { decoder, info, _ ->
                    val scale = minOf(1.0, 1024.0 / maxOf(info.size.width, info.size.height))
                    decoder.setTargetSize(maxOf(1, (info.size.width * scale).toInt()), maxOf(1, (info.size.height * scale).toInt()))
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
                val side = minOf(image.width, image.height)
                val crop = Bitmap.createBitmap(image, (image.width - side) / 2, (image.height - side) / 2, side, side)
                val scaled = Bitmap.createScaledBitmap(crop, 512, 512, true)
                try {
                    java.io.File(directory, "input.png").outputStream().use {
                        check(scaled.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                } finally {
                    if (scaled !== crop && scaled !== image) scaled.recycle()
                    if (crop !== image) crop.recycle()
                    image.recycle()
                }
            }
            val endpoint = if (dev.chungjungsoo.gptmobile.BuildConfig.PLAY_FEATURE_DELIVERY) null else ImageCompanion.endpoint(context)
            withTimeout(20 * 60 * 1000L) {
                runWorker(context.applicationContext, id, directory, checkNotNull(ImageStudioModels.model(context)), prompt, negative, steps, seed, strength, endpoint)
            }
            checkNotNull(BitmapFactory.decodeFile(java.io.File(directory, "output.png").absolutePath)) { "No image returned" }
        } finally {
            directory.deleteRecursively()
        }
    }

    private suspend fun runWorker(
        context: Context,
        id: String,
        directory: java.io.File,
        model: java.io.File,
        prompt: String,
        negative: String,
        steps: Int,
        seed: Long,
        strength: Float,
        endpoint: ImageCompanion.Endpoint?
    ) = withContext(Dispatchers.Main.immediate) {
        var connection: ServiceConnection? = null
        var bound = false
        try {
            suspendCancellableCoroutine<Unit> { continuation ->
                var remote: Messenger? = null
                val replies = Messenger(object : Handler(Looper.getMainLooper()) {
                    override fun handleMessage(message: Message) {
                        if (!continuation.isActive || message.sendingUid != (endpoint?.uid ?: android.os.Process.myUid())) return
                        if (message.what == ImageStudioService.DONE) {
                            continuation.resume(Unit)
                        } else {
                            continuation.resumeWithException(IOException("Image generation failed. Check model compatibility and available memory."))
                        }
                    }
                })
                val listener = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName, service: IBinder) {
                        if (!continuation.isActive) return
                        remote = Messenger(service)
                        try {
                            val request = if (endpoint != null) {
                                ImageCompanion.request(id, directory, model, prompt, negative, steps, seed, strength, replies)
                            } else {
                                Message.obtain(null, ImageStudioService.RUN).apply {
                                    data = Bundle().apply {
                                        putString("id", id)
                                        putInt("protocol", ImageStudioService.PROTOCOL)
                                    }
                                    replyTo = replies
                                }
                            }
                            try {
                                remote.send(request)
                            } finally {
                                if (endpoint != null) {
                                    // Binder has duplicated the sender's descriptors.
                                    listOf("model", "input", "output").forEach { key ->
                                        @Suppress("DEPRECATION")
                                        runCatching { request.data.getParcelable<android.os.ParcelFileDescriptor>(key)?.close() }
                                    }
                                }
                            }
                        } catch (failure: Exception) {
                            if (continuation.isActive) continuation.resumeWithException(failure)
                        }
                    }

                    override fun onServiceDisconnected(name: ComponentName) {
                        if (continuation.isActive) continuation.resumeWithException(IOException("Image worker stopped"))
                    }

                    override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)

                    override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
                }
                connection = listener
                bound = context.bindService(
                    endpoint?.let { Intent().setComponent(it.component) } ?: Intent(context, ImageStudioService::class.java),
                    listener,
                    Context.BIND_AUTO_CREATE
                )
                if (!bound && continuation.isActive) continuation.resumeWithException(IOException("Unable to start image worker"))
                continuation.invokeOnCancellation {
                    val cancel = Message.obtain(null, if (endpoint != null) PluginProtocol.CANCEL else ImageStudioService.CANCEL).apply {
                        data = Bundle().apply {
                            putString("id", id)
                            putInt("protocol", ImageStudioService.PROTOCOL)
                        }
                    }
                    runCatching { remote?.send(cancel) }
                }
            }
        } finally {
            if (bound) connection?.let { context.unbindService(it) }
        }
    }

    private object FileRequest {
        fun write(directory: java.io.File, prompt: String, negative: String, steps: Int, seed: Long, strength: Float) {
            val request = JSONObject().put("prompt", prompt).put("negative", negative)
                .put("steps", steps).put("seed", seed).put("strength", strength.toDouble())
            java.io.File(directory, "request.json").writeText(request.toString())
        }
    }
}
