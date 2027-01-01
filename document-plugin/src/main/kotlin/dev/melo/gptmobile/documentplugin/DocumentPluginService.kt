package dev.melo.gptmobile.documentplugin

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import dev.chungjungsoo.gptmobile.util.DocumentTextExtractor
import dev.melo.gptmobile.plugin.PluginProtocol
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class DocumentPluginService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean()
    private val messenger = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(message: Message) {
            val data = message.data
            val reply = message.replyTo

            @Suppress("DEPRECATION")
            val descriptor = data.getParcelable<ParcelFileDescriptor>("document")
            val authorized = packageManager.getPackagesForUid(message.sendingUid).orEmpty().any { caller ->
                PluginProtocol.acceptsCaller(caller, packageManager.checkSignatures(packageName, caller) == PackageManager.SIGNATURE_MATCH)
            }
            if (!authorized || !PluginProtocol.acceptsProtocol(data.getInt("protocol")) || message.what !in setOf(PluginProtocol.RUN, PluginProtocol.CHECK_PDF_PERMISSION) || reply == null || descriptor == null) {
                descriptor?.close()
                return
            }
            if (!busy.compareAndSet(false, true)) {
                descriptor.close()
                send(reply, PluginProtocol.BUSY)
                return
            }
            val permissionOnly = message.what == PluginProtocol.CHECK_PDF_PERMISSION
            worker.execute {
                try {
                    send(reply, PluginProtocol.DONE, extract(descriptor, data, permissionOnly))
                } catch (_: DocumentTextExtractor.PdfWithoutText) {
                    send(reply, PluginProtocol.NO_TEXT)
                } catch (invalid: IllegalArgumentException) {
                    send(reply, PluginProtocol.INVALID_INPUT, Bundle().apply { putString("reason", invalid.message?.take(300)) })
                } catch (_: Exception) {
                    send(reply, PluginProtocol.FAILED)
                } finally {
                    busy.set(false)
                }
            }
        }
    })

    private fun extract(descriptor: ParcelFileDescriptor, request: Bundle, permissionOnly: Boolean): Bundle =
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
            val extension = request.getString("extension")
            require(extension in setOf("pdf", "doc", "xls", "ppt"))
            val scratch = File.createTempFile("document-", ".$extension", cacheDir)
            try {
                scratch.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= DocumentTextExtractor.MAX_DOCUMENT_BYTES) { "Documents cannot exceed 50 MB." }
                        output.write(buffer, 0, count)
                    }
                }
                if (permissionOnly) {
                    DocumentTextExtractor.requirePdfExtractionPermission(scratch)
                    return Bundle.EMPTY
                }
                val result = DocumentTextExtractor.extract(
                    this,
                    scratch,
                    request.getString("mime").orEmpty(),
                    request.getInt("firstPage"),
                    request.getInt("pageLimit")
                )
                Bundle().apply {
                    putString("text", result.text)
                    putString("note", result.note)
                    result.firstPage?.let { putInt("firstPage", it) }
                    result.lastPage?.let { putInt("lastPage", it) }
                    result.totalPages?.let { putInt("totalPages", it) }
                    result.nextPage?.let { putInt("nextPage", it) }
                    putStringArrayList("warnings", ArrayList(result.warnings))
                    putIntArray("pageEnds", result.pageEnds.toIntArray())
                }
            } finally {
                scratch.delete()
            }
        }

    private fun send(target: Messenger, status: Int, data: Bundle = Bundle.EMPTY) {
        runCatching { target.send(Message.obtain(null, status).apply { this.data = data }) }
    }

    override fun onCreate() {
        super.onCreate()
        cacheDir.listFiles()?.filter { it.name.startsWith("document-") }?.forEach(File::delete)
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }
}
