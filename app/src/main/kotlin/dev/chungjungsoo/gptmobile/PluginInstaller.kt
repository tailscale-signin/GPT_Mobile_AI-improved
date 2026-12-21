package dev.chungjungsoo.gptmobile

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import java.security.MessageDigest

/** Android verifies split signatures again when committing the session. */
internal object PluginInstaller {
    private val allowed = setOf("compute", "speech", "local", "images", "voice", "memory", "documents", "maps")

    @Suppress("DEPRECATION")
    private fun certificates(info: PackageInfo): Set<String> =
        info.signingInfo?.apkContentsSigners.orEmpty().map {
            MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) }
        }.toSet()

    fun permissionIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))

    @Suppress("DEPRECATION")
    fun install(context: Context, files: List<Uri>) {
        require(files.isNotEmpty())
        val pm = context.packageManager
        val own = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val installer = pm.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_INHERIT_EXISTING)
        params.setAppPackageName(context.packageName)
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                val names = mutableSetOf<String>()
                files.forEach { uri ->
                    val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    } ?: error("File name unavailable")
                    val module = name.removeSuffix(".apk")
                    require(name.endsWith(".apk") && module in allowed && names.add(module))
                    val temp = java.io.File.createTempFile("plugin-", ".apk", context.cacheDir)
                    try {
                        checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                            temp.outputStream().use { output ->
                                val buffer = ByteArray(65536)
                                var total = 0L
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    total += count
                                    require(total <= 2L * 1024 * 1024 * 1024)
                                    output.write(buffer, 0, count)
                                }
                            }
                        }
                        val info = checkNotNull(pm.getPackageArchiveInfo(temp.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES))
                        require(info.packageName == context.packageName && info.longVersionCode == own.longVersionCode)
                        require(certificates(own).isNotEmpty() && certificates(info) == certificates(own))
                        session.openWrite(name, 0, temp.length()).use { output ->
                            temp.inputStream().use { it.copyTo(output) }
                            session.fsync(output)
                        }
                    } finally {
                        temp.delete()
                    }
                }
                commit(context, session, sessionId)
            }
        } catch (failure: Exception) {
            runCatching { installer.abandonSession(sessionId) }
            throw failure
        }
    }

    fun remove(context: Context, module: String) {
        require(module in setOf("local", "images", "voice", "memory", "documents", "maps"))
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_INHERIT_EXISTING)
        params.setAppPackageName(context.packageName)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use {
                it.removeSplit(module)
                commit(context, it, id)
            }
        } catch (failure: Exception) {
            runCatching { installer.abandonSession(id) }
            throw failure
        }
    }

    private fun commit(context: Context, session: PackageInstaller.Session, id: Int) {
        val intent = Intent(context, PluginInstallResultActivity::class.java)
        val callback = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
        session.commit(callback.intentSender)
    }
}

class PluginInstallResultActivity : Activity() {
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirmation != null) startActivity(confirmation)
            }
            PackageInstaller.STATUS_SUCCESS -> Toast.makeText(this, "Plugin changes installed", Toast.LENGTH_LONG).show()
            else -> Toast.makeText(this, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Plugin installation failed", Toast.LENGTH_LONG).show()
        }
        finish()
    }
}
