package dev.chungjungsoo.gptmobile

import android.content.Context
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import dev.melo.gptmobile.plugin.PluginProtocol
import java.io.File
import java.security.MessageDigest

/** Installs a separately versioned companion only when signed by the host's identity. */
internal object CompanionInstaller {
    fun install(context: Context, uri: Uri, kind: CompanionUpdates.Kind) {
        val file = File.createTempFile("runtime-companion-", ".apk", context.cacheDir)
        try {
            checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(65536)
                    var size = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        size += count
                        require(size <= 2L * 1024 * 1024 * 1024 && context.cacheDir.usableSpace > count)
                        output.write(buffer, 0, count)
                    }
                }
            }
            install(context, file, kind)
        } finally {
            file.delete()
        }
    }

    @Suppress("DEPRECATION")
    fun install(context: Context, file: File, kind: CompanionUpdates.Kind, expectedVersion: String? = null): Boolean {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val archiveFlags = flags or PackageManager.GET_SERVICES or PackageManager.GET_META_DATA
        val candidate = checkNotNull(pm.getPackageArchiveInfo(file.absolutePath, archiveFlags))
        val host = pm.getPackageInfo(context.packageName, flags)
        fun signers(info: android.content.pm.PackageInfo) = info.signingInfo?.apkContentsSigners.orEmpty().map {
            MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).toList()
        }.toSet()
        require(candidate.packageName == kind.packageName)
        require(signers(host).isNotEmpty() && signers(candidate) == signers(host)) { "Companion signature does not match" }
        val service = candidate.services.orEmpty().singleOrNull { it.name == kind.service }
        require(
            service != null &&
                service.exported &&
                service.permission == kind.permission &&
                PluginProtocol.acceptsProtocol(service.metaData?.getInt(PluginProtocol.META_PROTOCOL) ?: 0)
        ) { "Companion protocol is incompatible" }
        require(expectedVersion == null || candidate.versionName == expectedVersion) { "Companion version does not match the release" }
        val installed = try {
            pm.getPackageInfo(kind.packageName, flags)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        require(installed == null || candidate.longVersionCode >= installed.longVersionCode) { "A newer companion is installed" }
        if (expectedVersion != null && installed != null && candidate.longVersionCode == installed.longVersionCode) return false
        val installer = pm.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(kind.packageName)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, file.length()).use { output ->
                    file.inputStream().use { it.copyTo(output) }
                    session.fsync(output)
                }
                PluginInstaller.commit(context, session, id)
            }
        } catch (failure: Exception) {
            runCatching { installer.abandonSession(id) }
            throw failure
        }
        return true
    }
}
