package dev.melo.gptmobile.imageplugin

import android.app.ActivityManager
import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.Process
import dev.chungjungsoo.gptmobile.studio.ImageDiffusion
import dev.melo.gptmobile.plugin.PluginProtocol
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

/** The companion owns native allocations in a process separate from the chat application. */
class ImagePluginService : Service() {
    private val executor = Executors.newSingleThreadExecutor()
    private var active: String? = null
    private val handler = Handler(Looper.getMainLooper())
    private val messenger = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(message: Message) {
            if (!authorized(message.sendingUid) || !PluginProtocol.acceptsProtocol(message.data.getInt("protocol"))) return
            val id = message.data.getString("id") ?: return
            if (runCatching { UUID.fromString(id).toString() }.getOrNull() != id) return
            when (message.what) {
                PluginProtocol.RUN -> {
                    val reply = message.replyTo ?: return
                    if (active != null) {
                        runCatching { reply.send(Message.obtain(null, PluginProtocol.BUSY)) }
                        closeDescriptors(message)
                        return
                    }
                    val request = Message.obtain(message)
                    active = id
                    executor.execute {
                        val success = try {
                            runCatching { generate(request) }.getOrDefault(false)
                        } finally {
                            closeDescriptors(request)
                            request.recycle()
                        }
                        handler.post {
                            active = null
                            runCatching { reply.send(Message.obtain(null, if (success) PluginProtocol.DONE else PluginProtocol.FAILED)) }
                        }
                    }
                }
                PluginProtocol.CANCEL -> if (active == id) Process.killProcess(Process.myPid())
            }
        }
    })

    private fun authorized(uid: Int): Boolean {
        val packages = packageManager.getPackagesForUid(uid).orEmpty()
        return packages.any {
            PluginProtocol.acceptsCaller(
                it,
                packageManager.checkSignatures(packageName, it) == android.content.pm.PackageManager.SIGNATURE_MATCH
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun descriptor(message: Message, key: String): ParcelFileDescriptor? =
        message.data.getParcelable(key)

    private fun closeDescriptors(message: Message) {
        listOf("model", "input", "output").forEach { runCatching { descriptor(message, it)?.close() } }
    }

    @Suppress("DEPRECATION")
    private fun generate(message: Message): Boolean {
        val data = message.data
        val extension = data.getString("extension") ?: return false
        if (extension !in setOf("gguf", "safetensors")) return false
        val prompt = data.getString("prompt") ?: return false
        val negative = data.getString("negative").orEmpty()
        val steps = data.getInt("steps")
        val strength = data.getFloat("strength")
        if (prompt.isBlank() || prompt.length > 2000 || negative.length > 2000 || steps !in 1..50 || strength !in 0.01f..1f) return false
        val directory = File(cacheDir, "job-${data.getString("id")}")
        check(directory.mkdirs())
        try {
            val model = File(directory, "model.$extension")
            val source = checkNotNull(descriptor(message, "model"))
            ParcelFileDescriptor.AutoCloseInputStream(source).use { input ->
                model.outputStream().use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    var bytes = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        bytes += count
                        require(bytes <= 16L * 1024 * 1024 * 1024 && directory.usableSpace > count)
                        output.write(buffer, 0, count)
                    }
                }
            }
            val memory = ActivityManager.MemoryInfo()
            checkNotNull(getSystemService(ActivityManager::class.java)).getMemoryInfo(memory)
            if (memory.lowMemory || memory.availMem < model.length() * 2 + 768L * 1024 * 1024) return false
            val pixels = descriptor(message, "input")?.use { fd ->
                val image = BitmapFactory.decodeFileDescriptor(fd.fileDescriptor) ?: return false
                try {
                    require(image.width == 512 && image.height == 512)
                    IntArray(512 * 512).also { image.getPixels(it, 0, 512, 0, 0, 512, 512) }
                } finally {
                    image.recycle()
                }
            }
            ImageDiffusion.load()
            val result = ImageDiffusion.generate(
                model.absolutePath.toByteArray(), prompt.toByteArray(), negative.toByteArray(),
                pixels, 512, 512, steps, data.getLong("seed"), strength
            ) ?: return false
            require(result.size == 512 * 512)
            val bitmap = Bitmap.createBitmap(result, 512, 512, Bitmap.Config.ARGB_8888)
            return try {
                ParcelFileDescriptor.AutoCloseOutputStream(checkNotNull(descriptor(message, "output"))).use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            } finally {
                bitmap.recycle()
            }
        } finally {
            closeDescriptors(message)
            directory.deleteRecursively()
        }
    }

    override fun onCreate() {
        super.onCreate()
        cacheDir.listFiles()?.filter { it.isDirectory && it.name.startsWith("job-") }?.forEach { it.deleteRecursively() }
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
        if (active != null) Process.killProcess(Process.myPid())
    }
}
