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
    @Suppress("DEPRECATION")
    fun install(context: Context, uri: Uri, packageName: String) {
        require(packageName in setOf(PluginProtocol.IMAGE_PACKAGE, PluginProtocol.DOCUMENT_PACKAGE))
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
            val pm = context.packageManager
            val flags = PackageManager.GET_SIGNING_CERTIFICATES
            val candidate = checkNotNull(pm.getPackageArchiveInfo(file.absolutePath, flags))
            val host = pm.getPackageInfo(context.packageName, flags)
            fun signers(info: android.content.pm.PackageInfo) = info.signingInfo?.apkContentsSigners.orEmpty().map {
                MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).toList()
            }.toSet()
            require(candidate.packageName == packageName)
            require(signers(host).isNotEmpty() && signers(candidate) == signers(host)) { "Companion signature does not match" }
            val installed = try {
                pm.getPackageInfo(packageName, flags)
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
            require(installed == null || candidate.longVersionCode >= installed.longVersionCode) { "A newer companion is installed" }
            val installer = pm.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(packageName)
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
        } finally {
            file.delete()
        }
    }
}
