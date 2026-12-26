package dev.chungjungsoo.gptmobile

import android.content.Context
import dev.melo.gptmobile.plugin.PluginProtocol
import java.io.ByteArrayOutputStream
import java.net.URL
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray

internal object CompanionUpdates {
    private const val REPOSITORY = "tailscale-signin/GPT_Mobile_AI-improved"
    private const val MAX_INDEX_BYTES = 4 * 1024 * 1024

    enum class Kind(val title: String, val slug: String, val packageName: String, val component: String, val permission: String, val opensActivity: Boolean = false) {
        LOCAL("Local AI", "local-plugin", PluginProtocol.LOCAL_PACKAGE, PluginProtocol.LOCAL_SERVICE, PluginProtocol.LOCAL_PERMISSION),
        VOICE("Voice", "voice-plugin", PluginProtocol.VOICE_PACKAGE, PluginProtocol.VOICE_SERVICE, PluginProtocol.VOICE_PERMISSION),
        MEMORY("Offline Memory", "memory-plugin", PluginProtocol.MEMORY_PACKAGE, PluginProtocol.MEMORY_SERVICE, PluginProtocol.MEMORY_PERMISSION),
        IMAGE("Image", "image-plugin", PluginProtocol.IMAGE_PACKAGE, PluginProtocol.IMAGE_SERVICE, PluginProtocol.BIND_PERMISSION),
        DOCUMENT("Document", "document-plugin", PluginProtocol.DOCUMENT_PACKAGE, PluginProtocol.DOCUMENT_SERVICE, PluginProtocol.DOCUMENT_PERMISSION),
        MAPS("Maps", "maps-plugin", PluginProtocol.MAPS_PACKAGE, PluginProtocol.MAPS_ACTIVITY, PluginProtocol.MAPS_PERMISSION, opensActivity = true);

        val tagPrefix get() = "$slug-v"
        val assetName get() = "$slug.apk"
    }

    data class Endpoint(val uid: Int, val version: String)

    @Suppress("DEPRECATION")
    fun endpoint(context: Context, kind: Kind): Endpoint? {
        val pm = context.packageManager
        val component = android.content.ComponentName(kind.packageName, kind.component)
        val flags = android.content.pm.PackageManager.GET_META_DATA
        return try {
            if (pm.checkSignatures(context.packageName, kind.packageName) != android.content.pm.PackageManager.SIGNATURE_MATCH) return null
            val info = if (kind.opensActivity) {
                pm.getActivityInfo(component, flags).takeIf { it.permission == kind.permission }
            } else {
                pm.getServiceInfo(component, flags).takeIf { it.permission == kind.permission }
            } ?: return null
            if (!info.exported ||
                !info.enabled ||
                !info.applicationInfo.enabled ||
                !PluginProtocol.acceptsProtocol(info.metaData?.getInt(PluginProtocol.META_PROTOCOL) ?: 0)
            ) {
                return null
            }
            Endpoint(info.applicationInfo.uid, pm.getPackageInfo(kind.packageName, 0).versionName ?: return null)
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    @Suppress("DEPRECATION")
    fun apkBytes(context: Context, kind: Kind): Long = try {
        val info = context.packageManager.getApplicationInfo(kind.packageName, 0)
        (listOf(info.sourceDir) + info.splitSourceDirs.orEmpty()).sumOf { java.io.File(it).length() }
    } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
        0L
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
        val asset = PluginDownloads.Asset(release.kind.slug, release.bytes, release.sha256)
        val file = PluginDownloads.downloadVerified(context, asset, release.url, progress)
        try {
            currentCoroutineContext().ensureActive()
            return CompanionInstaller.install(context, file, release.kind, expectedVersion = release.version)
        } finally {
            file.delete()
        }
    }
}
