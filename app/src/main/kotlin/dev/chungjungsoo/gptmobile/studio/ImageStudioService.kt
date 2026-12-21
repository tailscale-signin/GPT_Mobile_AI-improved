package dev.chungjungsoo.gptmobile.studio

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import java.io.File
import java.util.concurrent.Executors
import org.json.JSONObject

internal fun imageJobDirectory(context: Context, id: String): File {
    require(id.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")))
    return File(context.noBackupFilesDir, "image-studio/jobs/$id")
}

/** Native failures are confined to this non-exported process. */
class ImageStudioService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private var active: String? = null
    private val messenger = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(message: Message) {
            if (message.sendingUid != Process.myUid()) return
            if (message.data.getInt("protocol") != PROTOCOL) return
            val id = message.data.getString("id") ?: return
            when (message.what) {
                RUN -> {
                    val reply = message.replyTo ?: return
                    if (active != null) {
                        runCatching { reply.send(Message.obtain(null, FAILED)) }
                        return
                    }
                    val directory = runCatching { imageJobDirectory(this@ImageStudioService, id) }.getOrNull() ?: return
                    active = id
                    worker.execute {
                        val success = runCatching { generate(directory) }.getOrDefault(false)
                        Handler(Looper.getMainLooper()).post {
                            active = null
                            runCatching { reply.send(Message.obtain(null, if (success) DONE else FAILED)) }
                        }
                    }
                }
                CANCEL -> if (active == id) Process.killProcess(Process.myPid())
            }
        }
    })

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    private fun generate(directory: File): Boolean {
        val request = JSONObject(File(directory, "request.json").readText())
        val prompt = request.getString("prompt").take(2000)
        require(prompt.isNotBlank())
        val negative = request.optString("negative").take(2000)
        val steps = request.getInt("steps").coerceIn(1, 50)
        val strength = request.getDouble("strength").toFloat().coerceIn(0.01f, 1f)
        val model = ImageStudioModels.model(this) ?: return false
        val memory = android.app.ActivityManager.MemoryInfo()
        checkNotNull(getSystemService(android.app.ActivityManager::class.java)).getMemoryInfo(memory)
        // Reserve headroom for activations and the rest of the application.
        if (memory.lowMemory || memory.availMem < model.length() * 2 + 768L * 1024 * 1024) return false
        val inputFile = File(directory, "input.png")
        val pixels = if (inputFile.isFile) {
            val image = BitmapFactory.decodeFile(inputFile.absolutePath) ?: return false
            try {
                require(image.width == 512 && image.height == 512)
                IntArray(512 * 512).also { image.getPixels(it, 0, 512, 0, 0, 512, 512) }
            } finally {
                image.recycle()
            }
        } else {
            null
        }
        ImageDiffusion.load()
        val result = ImageDiffusion.generate(
            model.absolutePath.toByteArray(), prompt.toByteArray(), negative.toByteArray(),
            pixels, 512, 512, steps, request.getLong("seed"), strength
        ) ?: return false
        require(result.size == 512 * 512)
        val bitmap = Bitmap.createBitmap(result, 512, 512, Bitmap.Config.ARGB_8888)
        return try {
            File(directory, "output.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
        if (active != null) Process.killProcess(Process.myPid())
    }

    companion object {
        internal const val PROTOCOL = 1
        internal const val RUN = 1
        internal const val CANCEL = 2
        internal const val DONE = 3
        internal const val FAILED = 4
    }
}
