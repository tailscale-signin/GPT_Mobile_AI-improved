package dev.chungjungsoo.gptmobile.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import dev.chungjungsoo.gptmobile.RuntimePlugin
import dev.melo.gptmobile.plugin.PluginProtocol
import java.io.File
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal object DocumentExtraction {
    private val component = ComponentName(PluginProtocol.DOCUMENT_PACKAGE, PluginProtocol.DOCUMENT_SERVICE)
    private val legacyExtensions = setOf("pdf", "doc", "xls", "ppt")

    @Suppress("DEPRECATION")
    private fun compatibleService(context: Context): android.content.pm.ServiceInfo? {
        val manager = context.packageManager
        val service = try {
            manager.getServiceInfo(component, PackageManager.GET_META_DATA)
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }
        return service.takeIf {
            manager.checkSignatures(context.packageName, component.packageName) == PackageManager.SIGNATURE_MATCH &&
                it.exported &&
                it.permission == PluginProtocol.DOCUMENT_PERMISSION &&
                PluginProtocol.acceptsProtocol(it.metaData?.getInt(PluginProtocol.META_PROTOCOL) ?: 0)
        }
    }

    @Suppress("DEPRECATION")
    fun companionVersion(context: Context): String? =
        compatibleService(context)?.let {
            runCatching { context.packageManager.getPackageInfo(component.packageName, 0).versionName }.getOrNull()
        }

    fun extract(context: Context?, file: File, mime: String, firstPage: Int = 1, pageLimit: Int = 100): DocumentTextExtractor.Result {
        val extension = if (mime == "application/pdf") "pdf" else file.extension.lowercase()
        if (extension !in legacyExtensions) return DocumentTextExtractor.extract(context, file, mime, firstPage, pageLimit)
        require(file.isFile) { "The document is no longer available. Attach it again." }
        require(file.length() <= DocumentTextExtractor.MAX_DOCUMENT_BYTES) { "Documents cannot exceed 50 MB." }
        if (context != null && RuntimePlugin.modular) {
            val service = compatibleService(context)
            if (service != null) {
                val data = request(context.applicationContext, service.applicationInfo.uid, file, extension, mime, firstPage, pageLimit, PluginProtocol.RUN)
                return DocumentTextExtractor.Result(
                    text = checkNotNull(data.getString("text")),
                    note = data.getString("note"),
                    firstPage = data.getInt("firstPage").takeIf { it > 0 },
                    lastPage = data.getInt("lastPage").takeIf { it > 0 },
                    totalPages = data.getInt("totalPages").takeIf { it > 0 },
                    nextPage = data.getInt("nextPage").takeIf { it > 0 },
                    warnings = data.getStringArrayList("warnings").orEmpty(),
                    pageEnds = data.getIntArray("pageEnds")?.toList().orEmpty()
                )
            }
        }
        RuntimePlugin.DOCUMENTS.requireInstalled()
        return DocumentTextExtractor.extract(context, file, mime, firstPage, pageLimit)
    }

    fun forChatAttachment(context: Context, file: File, mime: String, acceptsOriginalPdf: Boolean): DocumentTextExtractor.Result? =
        try {
            extract(context, file, mime)
        } catch (missing: DocumentTextExtractor.PdfWithoutText) {
            if (!acceptsOriginalPdf || mime != "application/pdf") throw missing
            null
        }

    fun requirePdfExtractionPermission(context: Context, file: File) {
        val service = if (RuntimePlugin.modular) compatibleService(context) else null
        if (service != null) {
            request(context.applicationContext, service.applicationInfo.uid, file, "pdf", "application/pdf", 1, 1, PluginProtocol.CHECK_PDF_PERMISSION)
        } else {
            RuntimePlugin.DOCUMENTS.requireInstalled()
            DocumentTextExtractor.requirePdfExtractionPermission(file)
        }
    }

    private fun request(
        context: Context,
        uid: Int,
        file: File,
        extension: String,
        mime: String,
        firstPage: Int,
        pageLimit: Int,
        operation: Int
    ): Bundle {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Document extraction requires a background thread." }
        val response = CompletableFuture<Pair<Int, Bundle>>()
        val thread = HandlerThread("document-companion-reply").apply { start() }
        val reply = Messenger(object : Handler(thread.looper) {
            override fun handleMessage(message: Message) {
                if (message.sendingUid == uid) response.complete(message.what to message.data)
            }
        })
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                if (response.isDone) return
                try {
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                        Messenger(service).send(
                            Message.obtain(null, operation).apply {
                                replyTo = reply
                                data = Bundle().apply {
                                    putInt("protocol", PluginProtocol.VERSION)
                                    putParcelable("document", descriptor)
                                    putString("extension", extension)
                                    putString("mime", mime)
                                    putInt("firstPage", firstPage)
                                    putInt("pageLimit", pageLimit)
                                }
                            }
                        )
                    }
                } catch (failure: Exception) {
                    response.completeExceptionally(failure)
                }
            }

            override fun onServiceDisconnected(name: ComponentName) {
                response.completeExceptionally(IOException("Document companion stopped."))
            }

            override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)

            override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
        }
        var bound = false
        try {
            bound = context.bindService(Intent().setComponent(component), Context.BIND_AUTO_CREATE, { it.run() }, connection)
            check(bound) { "Unable to start Document Studio." }
            val (status, data) = try {
                response.get(90, TimeUnit.SECONDS)
            } catch (timeout: TimeoutException) {
                throw IOException("Document Studio timed out.", timeout)
            }
            return when (status) {
                PluginProtocol.DONE -> data
                PluginProtocol.NO_TEXT -> throw DocumentTextExtractor.PdfWithoutText()
                PluginProtocol.BUSY -> throw IOException("Document Studio is busy. Try again.")
                PluginProtocol.INVALID_INPUT -> throw IllegalArgumentException(data.getString("reason") ?: "Invalid document.")
                else -> throw IOException("Document Studio could not read this document.")
            }
        } finally {
            response.cancel(false)
            if (bound) context.unbindService(connection)
            thread.quitSafely()
        }
    }
}
