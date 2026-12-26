package dev.chungjungsoo.gptmobile.data.memory

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import dev.chungjungsoo.gptmobile.CompanionUpdates
import dev.melo.gptmobile.plugin.MemoryProtocol
import dev.melo.gptmobile.plugin.PluginProtocol
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Access is serialized by LocalSemanticMemory's owner thread. Binder callbacks never block. */
internal class MemoryCompanion(private val context: Context) : AutoCloseable {
    private val kind = CompanionUpdates.Kind.MEMORY
    private val component = ComponentName(kind.packageName, kind.component)
    private var connection: Connection? = null
    private var sequence = 0

    private inner class Connection(val uid: Int) : ServiceConnection {
        val service = CompletableFuture<Messenger>()

        @Volatile var pending: CompletableFuture<FloatArray>? = null

        @Volatile var closed = false

        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (name == component && !closed) service.complete(Messenger(binder)) else disconnect()
        }

        fun disconnect() {
            closed = true
            val failure = IllegalStateException("Offline Memory disconnected")
            service.completeExceptionally(failure)
            pending?.completeExceptionally(failure)
        }

        override fun onServiceDisconnected(name: ComponentName) = disconnect()
        override fun onBindingDied(name: ComponentName) = disconnect()
        override fun onNullBinding(name: ComponentName) = disconnect()
    }

    fun embed(text: String): FloatArray {
        check(Looper.myLooper() != Looper.getMainLooper())
        try {
            val endpoint = checkNotNull(CompanionUpdates.endpoint(context, kind))
            val link = connection?.takeIf { it.uid == endpoint.uid && !it.closed } ?: run {
                close()
                Connection(endpoint.uid).also {
                    check(context.bindService(Intent().setComponent(component), it, Context.BIND_AUTO_CREATE))
                    connection = it
                }
            }
            val service = link.service.get(8, TimeUnit.SECONDS)
            val ticket = ++sequence
            val response = CompletableFuture<FloatArray>()
            link.pending = response
            check(!link.closed && service.binder.isBinderAlive)
            val callback = Messenger(
                Handler(Looper.getMainLooper()) { reply ->
                    if (reply.sendingUid == link.uid && reply.arg1 == ticket && !response.isDone) {
                        try {
                            check(reply.what == PluginProtocol.DONE && PluginProtocol.acceptsProtocol(reply.arg2))
                            response.complete(MemoryProtocol.validated(reply.data.getString("model"), reply.data.getFloatArray("vector")))
                        } catch (failure: Exception) {
                            response.completeExceptionally(failure)
                        }
                    }
                    true
                }
            )
            service.send(
                Message.obtain(null, PluginProtocol.RUN, ticket, PluginProtocol.VERSION).apply {
                    data = Bundle().apply { putString("text", text.take(MemoryProtocol.MAX_CHARS)) }
                    replyTo = callback
                }
            )
            return response.get(20, TimeUnit.SECONDS).also { link.pending = null }
        } catch (failure: Exception) {
            close()
            throw failure
        }
    }

    override fun close() {
        val link = connection ?: return
        connection = null
        link.disconnect()
        runCatching { context.unbindService(link) }
    }
}
