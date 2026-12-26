package dev.melo.gptmobile.plugin.memory

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Message
import android.os.Messenger
import android.os.Process
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.text.textembedder.TextEmbedder
import dev.melo.gptmobile.plugin.MemoryProtocol
import dev.melo.gptmobile.plugin.PluginProtocol

/** Bound only while the app needs semantic recall. The service owns no persistent data. */
class MemoryPluginService : Service() {
    private val worker = HandlerThread("embedding-owner")
    private lateinit var handler: Handler
    private lateinit var endpoint: Messenger
    private var engine: TextEmbedder? = null
    private val releaseIdle = Runnable { release() }

    override fun onCreate() {
        super.onCreate()
        worker.start()
        handler = Handler(worker.looper) { request ->
            val uid = request.sendingUid
            if (request.what == PluginProtocol.RUN &&
                uid >= 0 &&
                packageManager.getPackagesForUid(uid).orEmpty().any {
                    PluginProtocol.acceptsCaller(it, packageManager.checkSignatures(uid, Process.myUid()) == PackageManager.SIGNATURE_MATCH)
                }
            ) {
                respond(request)
            }
            true
        }
        endpoint = Messenger(handler)
    }

    private fun respond(request: Message) {
        val reply = request.replyTo ?: return
        val result = Message.obtain(null, PluginProtocol.FAILED, request.arg1, PluginProtocol.VERSION)
        try {
            require(PluginProtocol.acceptsProtocol(request.arg2))
            val text = requireNotNull(request.data.getString("text"))
            require(text.length in 1..MemoryProtocol.MAX_CHARS && text.isNotBlank() && !text.last().isHighSurrogate())
            // An idle bound service must not retain native weights for the whole voice session.
            handler.removeCallbacks(releaseIdle)
            val encoder = engine ?: TextEmbedder.createFromOptions(
                this,
                TextEmbedder.TextEmbedderOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath("memory/universal_sentence_encoder.tflite").build())
                    .build()
            ).also { engine = it }
            val vector = encoder.embed(text).embeddingResult().embeddings().first().floatEmbedding()
            result.data = Bundle().apply {
                putString("model", MemoryProtocol.MODEL)
                putFloatArray("vector", MemoryProtocol.validated(MemoryProtocol.MODEL, vector))
            }
            result.what = PluginProtocol.DONE
            handler.postDelayed(releaseIdle, 180_000L)
        } catch (_: Exception) {
            release()
        } catch (_: LinkageError) {
            release()
        }
        runCatching { reply.send(result) }
    }

    override fun onBind(intent: Intent) = endpoint.binder

    private fun release() {
        runCatching { engine?.close() }
        engine = null
    }

    override fun onDestroy() {
        handler.removeCallbacks(releaseIdle)
        handler.post { release() }
        worker.quitSafely()
        super.onDestroy()
    }
}
