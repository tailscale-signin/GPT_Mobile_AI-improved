package dev.chungjungsoo.gptmobile

import android.content.Context
import java.io.File
import org.json.JSONObject

/** Exports aggregate sizes only. Symlinks are skipped to avoid counting linked model sources. */
internal object PluginStorageReport {
    private fun bytes(root: File): Long {
        if (!root.exists()) return 0
        val base = root.canonicalFile
        val pending = ArrayDeque<File>()
        pending.add(base)
        var total = 0L
        var count = 0
        while (pending.isNotEmpty()) {
            check(++count <= 1_000_000) { "Storage inventory exceeds the scan limit" }
            val file = pending.removeLast()
            val canonical = file.canonicalFile
            if (canonical != file.absoluteFile || (canonical != base && !canonical.path.startsWith(base.path + File.separator))) continue
            if (file.isDirectory) {
                file.listFiles()?.forEach(pending::add)
            } else if (file.isFile) {
                total = Math.addExact(total, file.length())
            }
        }
        return total
    }

    @Suppress("DEPRECATION")
    fun report(context: Context): String {
        val info = context.applicationInfo
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        val apk = (listOf(info.sourceDir) + info.splitSourceDirs.orEmpty()).sumOf { File(it).length() }
        val native = info.nativeLibraryDir?.let { bytes(File(it)) } ?: 0L
        val external = (context.getExternalFilesDirs(null).filterNotNull() + context.externalCacheDirs.filterNotNull())
            .map { it.canonicalFile }.distinct().sumOf(::bytes)
        return JSONObject().put("schema", 1).put("package", context.packageName)
            .put("versionCode", packageInfo.longVersionCode).put("device", android.os.Build.FINGERPRINT)
            .put("apkBytes", apk).put("privateBytes", bytes(File(info.dataDir)))
            .put(
                "companions",
                JSONObject().apply {
                    for (kind in CompanionUpdates.Kind.entries) {
                        val endpoint = CompanionUpdates.endpoint(context, kind)
                        put(
                            kind.slug,
                            JSONObject().put("installed", endpoint != null)
                                .put("version", endpoint?.version)
                                .put("apkBytes", if (endpoint != null) CompanionUpdates.apkBytes(context, kind) else 0L)
                                .put("downloadBytes", PluginDownloads.cachedBytes(context, kind.slug))
                        )
                    }
                }
            )
            .put("externalBytes", external).put("nativeBytes", native).toString(2)
    }
}
