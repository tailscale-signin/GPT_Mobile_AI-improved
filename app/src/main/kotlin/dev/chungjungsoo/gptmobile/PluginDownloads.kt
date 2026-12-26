package dev.chungjungsoo.gptmobile

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/** Downloads only release assets for the installed app version. APK signatures are checked at install. */
internal object PluginDownloads {
    internal const val MAX_BYTES = 2L * 1024 * 1024 * 1024
    private val modules = setOf("compute", "speech", "local", "images", "voice", "memory", "documents", "maps")
    private val hosts = setOf("github.com", "api.github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com", "github-releases.githubusercontent.com")

    data class Asset(val module: String, val bytes: Long, val sha256: String)

    fun directory(context: Context, module: String): File {
        require(module in modules || CompanionUpdates.Kind.entries.any { it.slug == module })
        return File(context.noBackupFilesDir, "plugin-downloads/$module")
    }

    internal fun connection(url: URL, offset: Long = 0): HttpURLConnection {
        var next = url
        repeat(6) {
            require(next.protocol == "https" && next.host in hosts && next.userInfo == null && next.port in setOf(-1, 443))
            val conn = (next.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 30_000
                setRequestProperty("Accept-Encoding", "identity")
                if (offset > 0) setRequestProperty("Range", "bytes=$offset-")
            }
            when (conn.responseCode) {
                301, 302, 303, 307, 308 -> {
                    val location = checkNotNull(conn.getHeaderField("Location"))
                    conn.disconnect()
                    next = URL(next, location)
                }
                else -> return conn
            }
        }
        error("Too many release redirects")
    }

    private fun releaseUrl(context: Context, name: String): URL {
        @Suppress("DEPRECATION")
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        require(version != null && version.matches(Regex("[0-9]+(?:\\.[0-9]+){2,5}")))
        return URL("https://github.com/tailscale-signin/GPT_Mobile_AI-improved/releases/download/v$version-modular/$name")
    }

    fun catalog(context: Context): Map<String, Asset> {
        val conn = connection(releaseUrl(context, "catalog.json"))
        try {
            check(conn.responseCode == 200) { "Modular release catalog unavailable (${conn.responseCode})" }
            val bytes = conn.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= 64 * 1024)
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            val root = JSONObject(String(bytes, Charsets.UTF_8))

            @Suppress("DEPRECATION")
            val code = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
            require(root.getInt("schema") == 1 && root.getString("package") == context.packageName && root.getLong("version") == code)
            val entries = root.getJSONObject("modules")
            return modules.associateWith { module ->
                val entry = entries.getJSONObject(module)
                val size = entry.getLong("bytes")
                val hash = entry.getString("sha256")
                require(size in 1..MAX_BYTES && hash.matches(Regex("[0-9a-f]{64}")))
                Asset(module, size, hash)
            }
        } finally {
            conn.disconnect()
        }
    }

    internal fun digest(file: File): String {
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                hash.update(buffer, 0, count)
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it) }
    }

    suspend fun download(context: Context, asset: Asset, progress: (Long, Long) -> Unit): File {
        require(asset.module in modules)
        return downloadVerified(context, asset, releaseUrl(context, "${asset.module}.apk"), progress)
    }

    internal suspend fun downloadVerified(context: Context, asset: Asset, url: URL, progress: (Long, Long) -> Unit): File {
        require(asset.bytes in 1..MAX_BYTES && asset.sha256.matches(Regex("[0-9a-f]{64}")))
        val dir = directory(context, asset.module).apply { mkdirs() }
        val complete = File(dir, "${asset.sha256}.apk")
        val partial = File(dir, "${asset.sha256}.part")
        if (complete.isFile && complete.length() == asset.bytes && digest(complete) == asset.sha256) return complete
        complete.delete()
        if (partial.length() >= asset.bytes) partial.delete()
        val offset = partial.length()
        require(dir.usableSpace > asset.bytes - offset) { "Free storage to finish the download" }
        var conn = connection(url, offset)
        if (offset > 0 && conn.responseCode == 416) {
            conn.disconnect()
            partial.delete()
            conn = connection(url)
        }
        try {
            val append = offset > 0 && conn.responseCode == 206
            check(conn.responseCode == 200 || append) { "Download failed (${conn.responseCode})" }
            if (append) {
                require(conn.getHeaderField("Content-Range")?.startsWith("bytes $offset-") == true)
            }
            var received = if (append) offset else 0L
            conn.inputStream.use { input ->
                java.io.FileOutputStream(partial, append).use { output ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        received += count
                        require(received <= asset.bytes)
                        output.write(buffer, 0, count)
                        progress(received, asset.bytes)
                    }
                }
            }
            check(received == asset.bytes) { "Download incomplete" }
            if (digest(partial) != asset.sha256) {
                partial.delete()
                error("Download checksum mismatch")
            }
            check(partial.renameTo(complete))
            return complete
        } finally {
            conn.disconnect()
        }
    }

    fun cachedBytes(context: Context, module: String): Long =
        directory(context, module).listFiles().orEmpty().filter { it.isFile }.sumOf { it.length() }

    fun clear(context: Context, module: String) {
        directory(context, module).listFiles().orEmpty().filter { it.isFile && (it.extension == "apk" || it.extension == "part") }.forEach { it.delete() }
    }

    fun required(plugin: RuntimePlugin): List<String> = (plugin.dependencies.toList() + plugin.id).distinct()
}
