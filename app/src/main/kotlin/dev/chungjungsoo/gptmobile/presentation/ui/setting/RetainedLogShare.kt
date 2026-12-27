package dev.chungjungsoo.gptmobile.presentation.ui.setting

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Snapshot the format and public capture epoch on tap, before the export coroutine starts. */
internal class RetainedLogShare(private val structured: Boolean, private val publicEpoch: () -> Long?) {
    private val origin = publicEpoch()

    // Retained files can be explicitly shared with tracking off. Any intervening clear,
    // tracking change or private session revokes this request, including an off/on pair.
    private fun current() = origin != null && origin == publicEpoch()

    suspend fun <T : Any> share(export: suspend (Boolean) -> File?, uriFor: (File) -> T, send: (T, String) -> Unit): Boolean {
        var pending: File? = null
        try {
            val uri = withContext(Dispatchers.IO) {
                if (!current()) return@withContext null
                val file = export(structured) ?: return@withContext null
                pending = file
                if (current()) uriFor(file) else null
            } ?: return false
            currentCoroutineContext().ensureActive()
            if (!current()) return false
            send(uri, if (structured) "application/x-ndjson" else "text/plain")
            pending = null // The receiving app may still need to read this file.
            return true
        } finally {
            pending?.let { file -> withContext(NonCancellable + Dispatchers.IO) { file.delete() } }
        }
    }
}
