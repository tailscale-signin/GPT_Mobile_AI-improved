package dev.chungjungsoo.gptmobile.data.backup

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import java.io.Closeable
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Never hold the live restore lock while waiting for an external document provider. */
internal object RestoreDocument {
    private val readers = Dispatchers.IO.limitedParallelism(3)

    private val writers = Dispatchers.IO.limitedParallelism(2)

    suspend fun <T> read(resolver: ContentResolver, uri: Uri, block: suspend (InputStream, Long) -> T): T =
        access(resolver, uri, "r", { it.createInputStream() }, block)

    suspend fun write(resolver: ContentResolver, uri: Uri, report: (Long) -> Unit, block: (OutputStream) -> Unit) {
        access(resolver, uri, "wt", { it.createOutputStream() }) { output, _ ->
            val context = currentCoroutineContext()
            val progress = BackupOutput(output, { context.ensureActive() }, report)
            block(progress)
            progress.flush()
            context.ensureActive()
        }
    }

    private suspend fun <S : Closeable, T> access(
        resolver: ContentResolver,
        uri: Uri,
        mode: String,
        stream: (android.content.res.AssetFileDescriptor) -> S,
        block: suspend (S, Long) -> T
    ): T = withContext(if (mode == "r") readers else writers) {
        coroutineScope {
            val signal = CancellationSignal()
            val active = AtomicReference<Closeable?>()
            val done = AtomicBoolean(false)
            // Cancellation must reach both a pending open and a pipe already being read.
            // A provider is allowed to ignore it, so never run cancellation on the UI thread.
            val closer = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    if (!done.get()) {
                        runCatching { signal.cancel() }
                        runCatching { active.getAndSet(null)?.close() }
                    }
                }
            }
            try {
                val descriptor = resolver.openAssetFileDescriptor(uri, mode, signal)
                    ?: throw IOException("Could not open the backup file.")
                descriptor.use {
                    currentCoroutineContext().ensureActive()
                    stream(it).use { opened ->
                        active.set(opened)
                        currentCoroutineContext().ensureActive()
                        block(opened, if (mode == "r") it.length.coerceAtLeast(0L) else 0L)
                    }
                }
            } finally {
                done.set(true)
                active.set(null)
                closer.cancel()
            }
        }
    }
}

/** Check cancellation even when an output provider ignores close, and only report completed writes. */
internal class BackupOutput(
    private val output: OutputStream,
    private val checkActive: () -> Unit,
    private val report: (Long) -> Unit
) : OutputStream() {
    private var written = 0L
    private var lastReport = 0L

    override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        checkActive()
        output.write(buffer, offset, length)
        written += length
        val now = System.nanoTime()
        if (lastReport == 0L || now - lastReport >= 150_000_000L) {
            report(written)
            lastReport = now
        }
    }

    override fun flush() {
        checkActive()
        output.flush()
        report(written)
    }
}

/** Count real bytes before buffering so mark/reset cannot report or hash a byte twice. */
internal class RestoreInput(
    input: InputStream,
    private val checkActive: () -> Unit,
    private val report: (Long) -> Unit
) : FilterInputStream(input) {
    var bytesRead: Long = 0L
        private set
    private var lastReport = 0L

    override fun read(): Int {
        checkActive()
        return super.read().also { if (it >= 0) advance(1) }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        checkActive()
        var count = super.read(buffer, offset, length)
        if (length > 0 && count == 0) {
            // Avoid spinning in readFully on a broken pipe. Retry one transient empty read.
            checkActive()
            count = super.read(buffer, offset, length)
            if (count == 0) throw IOException("The file provider stopped sending backup data.")
        }
        if (count > 0) advance(count)
        return count
    }

    private fun advance(count: Int) {
        bytesRead += count
        val now = System.nanoTime()
        if (lastReport == 0L || now - lastReport >= 150_000_000L) {
            report(bytesRead)
            lastReport = now
        }
    }
}

internal const val UNVERIFIED_BACKUP = "The backup could not be verified. Check the file and try again."

/** Kotlin's own text for a check without a message explains nothing. */
private val UNNAMED_CHECKS = setOf("Failed requirement.", "Check failed.", "Required value was null.")

/** Provider paths, SQL and fragments of malformed JSON can contain private data. */
internal fun backupFailureMessage(error: Exception): String = when (error) {
    is SecurityException, is java.io.FileNotFoundException -> "Access to this file was lost. Choose it again or save a copy on this device."
    is java.io.EOFException, is java.util.zip.ZipException -> "The backup is incomplete or damaged. Download it again or choose another copy."
    is android.database.sqlite.SQLiteFullException -> "There is not enough free space. Free up storage and try again."
    is android.database.sqlite.SQLiteException -> "The saved database could not be opened or upgraded. Try another copy or update Nexus AI."
    is kotlinx.serialization.SerializationException -> "Some saved records are damaged or use an unsupported format. Update Nexus AI or try another copy."
    is IOException -> "The file could not be read or written. Check free space and try a local copy."
    is IllegalStateException, is IllegalArgumentException -> error.message?.takeIf {
        it.isNotBlank() && it.length <= 400 && !it.contains('/') && !it.contains('\n') && !it.contains('{') && it !in UNNAMED_CHECKS
    } ?: UNVERIFIED_BACKUP
    else -> "The backup could not be processed. Try another copy or update Nexus AI."
}
