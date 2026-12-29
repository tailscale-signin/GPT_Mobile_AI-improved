package dev.chungjungsoo.gptmobile.studio

import android.content.Context
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Optional, app-private weights. Neither discovery nor inference ever starts a download. */
internal object StudioVisionPack {
    private val installLock = Mutex()

    data class Graph(val path: String, val bytes: Long, val sha256: String) {
        fun file(context: Context) = File(context.noBackupFilesDir, "image-studio/vision/${path.substringAfterLast('/')}")

        fun valid(file: File): Boolean = file.isFile &&
            !Files.isSymbolicLink(file.toPath()) &&
            file.length() == bytes &&
            file.inputStream().buffered().use { verify(it) }

        fun verify(input: InputStream, output: OutputStream? = null, checkActive: () -> Unit = {}): Boolean {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                checkActive()
                val n = input.read(buffer)
                if (n == -1) break
                total += n
                if (n <= 0 || total > bytes) return false
                digest.update(buffer, 0, n)
                output?.write(buffer, 0, n)
            }
            return total == bytes && digest.digest().joinToString("") { "%02x".format(it) } == sha256
        }
    }

    val touch = Graph(
        "interactive_segmenter/magic_touch/float32/1/magic_touch.tflite",
        6_227_884,
        "e24338a717c1b7ad8d159666677ef400babb7f33b8ad60c4d96db4ecf694cd25"
    )
    val scene = Graph(
        "image_segmenter/deeplab_v3/float32/1/deeplab_v3.tflite",
        2_780_176,
        "ff36e24d40547fe9e645e2f4e8745d1876d6e38b332d39a82f0bf0f5d1d561b3"
    )
    private val graphs = listOf(touch, scene)

    fun installed(context: Context): Boolean = try {
        graphs.all { it.valid(it.file(context)) }
    } catch (_: java.io.IOException) {
        false
    }

    private fun pending(file: File) = File(file.parentFile, "${file.name}.part")

    suspend fun remove(context: Context) = withContext(Dispatchers.IO) {
        installLock.withLock {
            for (graph in graphs) {
                val dest = graph.file(context)
                Files.deleteIfExists(dest.toPath())
                Files.deleteIfExists(pending(dest).toPath())
            }
        }
    }

    private fun download(graph: Graph, file: File, allowed: () -> Unit) {
        val uri = URI("https://storage.googleapis.com/mediapipe-models/${graph.path}")
        val connection = uri.toURL().openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 20_000
            connection.setRequestProperty("Accept-Encoding", "identity")
            allowed()
            check(connection.responseCode == 200)
            connection.inputStream.use { input ->
                file.outputStream().use { output -> check(graph.verify(input, output, allowed)) }
            }
        } finally {
            connection.disconnect()
        }
    }

    suspend fun install(context: Context, privateMode: Boolean) = withContext(Dispatchers.IO) {
        installLock.withLock {
            val job = currentCoroutineContext()
            fun allowed() {
                job.ensureActive()
                check(!privateMode && PrivacyModeStore.auditPolicySnapshot()?.enabled == false)
                PrivacyModeStore.requireUnprotectedTransport()
                check(StudioPreferences.read(context).imageEnabled)
            }
            allowed()
            val directory = checkNotNull(touch.file(context).parentFile)
            check(directory.isDirectory || directory.mkdirs())
            val missing = graphs.filterNot { it.valid(it.file(context)) }
            try {
                // No new graph becomes visible until both downloads have passed verification.
                for (graph in missing) {
                    allowed()
                    val file = pending(graph.file(context))
                    Files.deleteIfExists(file.toPath())
                    download(graph, file, ::allowed)
                }
                allowed()
                for (graph in missing) {
                    val dest = graph.file(context)
                    Files.move(pending(dest).toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                }
            } finally {
                for (graph in missing) pending(graph.file(context)).delete()
            }
        }
    }
}
