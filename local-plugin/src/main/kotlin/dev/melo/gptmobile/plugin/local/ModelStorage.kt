package dev.melo.gptmobile.plugin.local

import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import dev.chungjungsoo.gptmobile.data.localruntime.QualcommSocSupport
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import org.json.JSONObject

internal fun InputStream.digestTo(destination: File?, checkActive: () -> Unit): String {
    val hash = MessageDigest.getInstance("SHA-256")
    destination?.outputStream().use { output ->
        val bytes = ByteArray(256 * 1024)
        while (true) {
            checkActive()
            val count = read(bytes)
            if (count < 0) break
            hash.update(bytes, 0, count)
            output?.write(bytes, 0, count)
        }
    }
    return hash.digest().joinToString("") { "%02x".format(it) }
}

/** Keep at most one verified, replaceable model copy on devices that forbid reopening a passed FD. */
internal class ModelStorage(private val directory: File) {
    private var lastIdentity: String? = null

    fun open(descriptor: ParcelFileDescriptor, format: String, hash: String, checkActive: () -> Unit): Weights {
        require(format in setOf("gguf", "litertlm") && hash.matches(Regex("[a-f0-9]{64}")))
        val stat = Os.fstat(descriptor.fileDescriptor)
        require(OsConstants.S_ISREG(stat.st_mode) && stat.st_size > 0)
        require(Os.fcntlInt(descriptor.fileDescriptor, OsConstants.F_GETFL, 0) and OsConstants.O_ACCMODE == OsConstants.O_RDONLY)
        check(directory.mkdirs() || directory.isDirectory)
        val owned = descriptor.dup()
        val path = File("/proc/self/fd/${owned.fd}")
        val identity = "$hash|${stat.st_dev}|${stat.st_ino}|${stat.st_size}|${stat.st_ctim}|${stat.st_mtim}"
        val direct = runCatching { path.inputStream() }.getOrNull()
        if (direct != null) {
            try {
                direct.use {
                    if (identity != lastIdentity) {
                        require(it.digestTo(null, checkActive) == hash) { "Model changed during transfer" }
                        lastIdentity = identity
                    }
                }
                return Weights(path, owned)
            } catch (failure: Throwable) {
                owned.close()
                throw failure
            }
        }
        val cached = File(directory, "$hash.$format")
        ParcelFileDescriptor.AutoCloseInputStream(owned).use { input ->
            directory.listFiles().orEmpty().filter { it != cached }.forEach { it.delete() }
            if (cached.isFile && cached.length() == stat.st_size) {
                val cachedStat = Os.stat(cached.path)
                val previous = "cache|$hash|${cachedStat.st_ino}|${cachedStat.st_ctim}|${cachedStat.st_mtim}"
                if (previous == lastIdentity || cached.inputStream().use { it.digestTo(null, checkActive) } == hash) {
                    lastIdentity = previous
                    return Weights(cached, null)
                }
            }
            cached.delete()
            check(directory.usableSpace >= stat.st_size) { "Free space is required for the Local AI model cache" }
            val part = File.createTempFile("weights", ".part", directory)
            try {
                require(input.digestTo(part, checkActive) == hash && part.length() == stat.st_size) { "Model changed during transfer" }
                check(part.setReadOnly() && part.renameTo(cached)) { "Could not store the verified model" }
                val current = Os.stat(cached.path)
                lastIdentity = "cache|$hash|${current.st_ino}|${current.st_ctim}|${current.st_mtim}"
            } finally {
                part.delete()
            }
        }
        return Weights(cached, null)
    }
}

internal class Weights(val file: File, private val descriptor: ParcelFileDescriptor?) : Closeable {
    override fun close() {
        descriptor?.close()
    }
}

/** Only the plugin's packaged and audited QAIRT binaries may be loaded. No client paths. */
internal fun verifiedDispatch(context: Context): String {
    val required = QualcommSocSupport.requiredLibraries(Build.SOC_MODEL)
    require(required.isNotEmpty()) { "No matching Qualcomm backend for this device" }
    val directory = File(context.applicationInfo.nativeLibraryDir)
    val expected = JSONObject(context.assets.open("local-runtime-native-libraries.json").bufferedReader().use { it.readText() })
        .getJSONObject("libraries")
    required.forEach { name ->
        val file = File(directory, name)
        val pin = expected.getJSONObject("lib/arm64-v8a/$name")
        check(file.length() == pin.getLong("bytes") && file.inputStream().use { it.digestTo(null) {} } == pin.getString("sha256")) {
            "Local AI Engine Qualcomm library verification failed"
        }
    }
    Os.setenv("ADSP_LIBRARY_PATH", "${directory.path};/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp;/vendor/dsp/cdsp;/dsp", true)
    Os.setenv("LD_LIBRARY_PATH", listOfNotNull(directory.path, Os.getenv("LD_LIBRARY_PATH")).joinToString(":"), true)
    return directory.path
}
