package dev.melo.gptmobile.plugin.local

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.Process
import dev.chungjungsoo.gptmobile.data.localruntime.ipc.RuntimeWireEnvelope
import dev.melo.gptmobile.plugin.PluginProtocol
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject

/** The Binder thread accepts control messages while the native owner's thread runs inference. */
class LocalPluginService : Service() {
    private val thread = HandlerThread("local-ai-control")
    private val owner = Executors.newSingleThreadExecutor()
    private val generation = UUID.randomUUID().toString()
    private val engine by lazy { InferenceEngine(this) }
    private val active = AtomicReference<Exchange?>()
    private lateinit var messenger: Messenger
    private var clientUid: Int? = null

    override fun onCreate() {
        super.onCreate()
        thread.start()
        messenger = Messenger(object : Handler(thread.looper) {
            override fun handleMessage(message: Message) {
                val uid = message.sendingUid
                val signed = packageManager.checkSignatures(uid, Process.myUid()) == PackageManager.SIGNATURE_MATCH
                if (packageManager.getPackagesForUid(uid).orEmpty().none { PluginProtocol.acceptsCaller(it, signed) }) return
                if (clientUid != null && clientUid != uid) return
                val client = message.replyTo ?: return
                if (message.what != PluginProtocol.RUN) return
                runCatching { accept(message.data, client, uid) }
            }
        })
    }

    @Suppress("DEPRECATION")
    private fun accept(data: Bundle, client: Messenger, uid: Int) {
        val weights = data.getParcelable<ParcelFileDescriptor>("weights")
        var transferred = false
        try {
            val packet = readPacket(data)
            val request = Exchange(packet, generation, client)
            val operation = packet.getString("operation")
            val current = active.get()
            if (packet.optString("generation").let { it.isNotEmpty() && it != generation }) {
                request.reply("ERROR", "The Local AI worker restarted. Retry the request.")
                return
            }
            if (clientUid == null) {
                client.binder.linkToDeath({ terminate() }, 0)
                clientUid = uid
            }
            when (operation) {
                "SHUTDOWN" -> terminate()
                "ACK", "CANCEL", "TOOL_RESULT" -> {
                    if (current == null || !current.matches(packet, client)) return
                    when (operation) {
                        "ACK" -> current.acknowledge(packet.getLong("sequence"))
                        "CANCEL" -> current.cancel()
                        else -> current.toolResult(packet)
                    }
                }
                else -> {
                    if (!active.compareAndSet(null, request)) {
                        request.reply("ERROR", "Another Local AI operation is still running.")
                        return
                    }
                    owner.execute {
                        val result = runCatching {
                            weights.use {
                                engine.execute(request, it, data.getString("format"), data.getString("sha256"), data.getBoolean("allowFallback"))
                            }
                        }
                        active.compareAndSet(request, null)
                        runCatching {
                            when {
                                request.cancelled -> request.reply("CANCELLED", "Local inference stopped")
                                result.isFailure -> request.reply("ERROR", result.exceptionOrNull()?.message?.take(512) ?: "Local inference failed")
                                else -> request.reply(if (operation == "GENERATE") "DONE" else "RESULT", fields = result.getOrThrow())
                            }
                        }.onFailure { terminate() }
                    }
                    transferred = true
                }
            }
        } finally {
            if (!transferred) weights?.close()
        }
    }

    @Suppress("DEPRECATION")
    private fun readPacket(data: Bundle): JSONObject {
        val descriptor = data.getParcelable<ParcelFileDescriptor>("fd")
        val text = if (descriptor == null) {
            requireNotNull(data.getString("json")).also { require(it.toByteArray().size < 16 * 1024) }
        } else {
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { stream ->
                val output = ByteArrayOutputStream()
                val bytes = ByteArray(8192)
                while (true) {
                    val count = stream.read(bytes)
                    if (count < 0) break
                    require(output.size() + count <= 32 * 1024 * 1024)
                    output.write(bytes, 0, count)
                }
                output.toString("UTF-8")
            }
        }
        return JSONObject(text).also {
            RuntimeWireEnvelope.validate(
                it.optInt("version", 1),
                it.getString("requestId"),
                it.optString("sessionId"),
                it.optString("generation"),
                it.optString("callId"),
                it.optLong("sequence", 0)
            )
            require(!it.has("settings"))
        }
    }

    override fun onBind(intent: Intent): IBinder = messenger.binder

    private fun terminate() = Process.killProcess(Process.myPid())

    override fun onDestroy() {
        super.onDestroy()
        // The worker owns all native pointers. Never leave them resident with no client.
        terminate()
    }
}

internal class Exchange(
    val packet: JSONObject,
    private val generation: String,
    private val client: Messenger
) {
    private var sequence = 0L
    private val credits = Semaphore(8)
    private val sent = ConcurrentHashMap.newKeySet<Long>()
    private val calls = ConcurrentHashMap<String, CompletableFuture<JSONObject>>()
    private val cancellation = AtomicReference<(() -> Unit)?>(null)

    @Volatile var cancelled = false
        private set

    fun matches(response: JSONObject, target: Messenger) =
        client.binder == target.binder &&
            packet.getString("requestId") == response.getString("requestId") &&
            packet.optString("sessionId") == response.optString("sessionId")

    fun cancel() {
        cancelled = true
        calls.values.forEach { it.cancel(false) }
        cancellation.getAndSet(null)?.invoke()
    }

    fun onCancel(action: (() -> Unit)?) {
        cancellation.set(action)
        if (cancelled) cancellation.getAndSet(null)?.invoke()
    }

    fun acknowledge(id: Long) {
        if (sent.remove(id)) credits.release()
    }

    fun toolResult(result: JSONObject) {
        calls[result.getString("callId")]?.complete(result)
    }

    fun tool(name: String, arguments: String): String {
        require(!cancelled && arguments.toByteArray().size <= 16 * 1024)
        val key = UUID.randomUUID().toString()
        val response = CompletableFuture<JSONObject>()
        calls[key] = response
        try {
            check(!cancelled)
            reply("TOOL", arguments, JSONObject().put("callId", key).put("toolName", name))
            val value = response.get(120, TimeUnit.SECONDS)
            check(!value.has("errorCode")) { "Local tool execution stopped" }
            reply("TOOL_RECEIVED", fields = JSONObject().put("callId", key))
            return value.optString("text")
        } finally {
            calls.remove(key)
        }
    }

    fun chunk(text: String, thought: Boolean = false) {
        var start = 0
        while (start < text.length) {
            check(!cancelled && credits.tryAcquire(15, TimeUnit.SECONDS)) { "Local output was interrupted" }
            var end = minOf(start + 2048, text.length)
            if (end < text.length && text[end - 1].isHighSurrogate()) end--
            reply(if (thought) "THINKING" else "TEXT", text.substring(start, end))
            start = end
        }
    }

    @Synchronized
    fun reply(operation: String, text: String = "", fields: JSONObject = JSONObject()) {
        val id = ++sequence
        if (operation == "TEXT" || operation == "THINKING") sent.add(id)
        val body = fields.put("operation", operation)
            .put("version", 1)
            .put("requestId", packet.getString("requestId"))
            .put("sessionId", packet.optString("sessionId"))
            .put("generation", generation)
            .put("text", text)
            .put("sequence", id)
        client.send(
            Message.obtain().apply {
                what = PluginProtocol.RUN
                data = Bundle().apply { putString("json", body.toString()) }
            }
        )
    }
}
