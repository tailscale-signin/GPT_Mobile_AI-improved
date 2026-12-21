package dev.chungjungsoo.gptmobile

import android.content.Context
import dev.melo.gptmobile.plugin.PluginProtocol
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray

internal object CompanionUpdates {
    private const val REPOSITORY = "tailscale-signin/GPT_Mobile_AI-improved"
    private const val MAX_INDEX_BYTES = 4 * 1024 * 1024

    enum class Kind(val title: String, val slug: String, val packageName: String, val component: String, val permission: String, val opensActivity: Boolean = false) {
        IMAGE("Image", "image-plugin", PluginProtocol.IMAGE_PACKAGE, PluginProtocol.IMAGE_SERVICE, PluginProtocol.BIND_PERMISSION),
        DOCUMENT("Document", "document-plugin", PluginProtocol.DOCUMENT_PACKAGE, PluginProtocol.DOCUMENT_SERVICE, PluginProtocol.DOCUMENT_PERMISSION),
        MAPS("Maps", "maps-plugin", PluginProtocol.MAPS_PACKAGE, PluginProtocol.MAPS_ACTIVITY, PluginProtocol.MAPS_PERMISSION, opensActivity = true);

        val tagPrefix get() = "$slug-v"
        val assetName get() = "$slug.apk"
    }

    data class Release(val kind: Kind, val version: String, val bytes: Long, val sha256: String) {
        val url: URL get() = URL("https://github.com/$REPOSITORY/releases/download/${kind.tagPrefix}$version/${kind.assetName}")
    }

    private fun versionParts(version: String): List<Int>? {
        if (!version.matches(Regex("(0|[1-9][0-9]{0,8})(\\.(0|[1-9][0-9]{0,8})){2}"))) return null
        return version.split('.').map(String::toInt)
    }

    private val versionOrder = compareBy<List<Int>>({ it[0] }, { it[1] }, { it[2] })

    internal fun select(releases: JSONArray, kind: Kind, installedVersion: String?): Release? {
        val installed = installedVersion?.let { versionParts(it) ?: return null }
        var best: Release? = null
        var bestVersion = installed
        for (index in 0 until releases.length()) {
            val entry = releases.optJSONObject(index) ?: continue
            if (entry.optBoolean("draft", true) || entry.optBoolean("prerelease", true)) continue
            val tag = entry.optString("tag_name")
            if (!tag.startsWith(kind.tagPrefix)) continue
            val version = tag.removePrefix(kind.tagPrefix)
            val parts = versionParts(version) ?: continue
            if (bestVersion != null && versionOrder.compare(parts, bestVersion) <= 0) continue
            val assets = entry.optJSONArray("assets") ?: continue
            for (assetIndex in 0 until assets.length()) {
                val asset = assets.optJSONObject(assetIndex) ?: continue
                if (asset.optString("name") != kind.assetName || asset.optString("state") != "uploaded") continue
                val digest = asset.optString("digest")
                val bytes = asset.optLong("size")
                if (!digest.matches(Regex("sha256:[0-9a-f]{64}")) || bytes !in 1..PluginDownloads.MAX_BYTES) continue
                best = Release(kind, version, bytes, digest.removePrefix("sha256:"))
                bestVersion = parts
                break
            }
        }
        return best
    }

    suspend fun latest(installedVersions: Map<Kind, String?>): Map<Kind, Release> {
        val connection = PluginDownloads.connection(URL("https://api.github.com/repos/$REPOSITORY/releases?per_page=100"))
        try {
            check(connection.responseCode == 200) { "Companion release list unavailable" }
            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= MAX_INDEX_BYTES) { "Companion release list is too large" }
                    output.write(buffer, 0, count)
                }
            }
            val releases = JSONArray(output.toString(Charsets.UTF_8.name()))
            return installedVersions.mapNotNull { (kind, version) ->
                select(releases, kind, version)?.let { kind to it }
            }.toMap()
        } finally {
            connection.disconnect()
        }
    }

    suspend fun install(context: Context, release: Release, progress: (Long, Long) -> Unit): Boolean {
        require(context.cacheDir.usableSpace > release.bytes) { "Free storage to download the companion" }
        val file = File.createTempFile("runtime-companion-release-", ".apk", context.cacheDir)
        try {
            val connection = PluginDownloads.connection(release.url)
            try {
                check(connection.responseCode == 200) { "Companion download failed (${connection.responseCode})" }
                connection.inputStream.use { input ->
                    file.outputStream().use { output ->
                        var received = 0L
                        val buffer = ByteArray(65536)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            received += count
                            require(received <= release.bytes) { "Companion download exceeds the release size" }
                            output.write(buffer, 0, count)
                            progress(received, release.bytes)
                        }
                        check(received == release.bytes) { "Companion download incomplete" }
                    }
                }
            } finally {
                connection.disconnect()
            }
            check(PluginDownloads.digest(file) == release.sha256) { "Companion download checksum mismatch" }
            currentCoroutineContext().ensureActive()
            return CompanionInstaller.install(context, file, release.kind, expectedVersion = release.version)
        } finally {
            file.delete()
        }
    }
}
