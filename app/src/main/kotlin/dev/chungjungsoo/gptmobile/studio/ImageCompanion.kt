package dev.chungjungsoo.gptmobile.studio

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Message
import android.os.ParcelFileDescriptor
import dev.melo.gptmobile.plugin.PluginProtocol
import java.io.File

internal object ImageCompanion {
    data class Endpoint(val component: ComponentName, val uid: Int, val version: String)

    @Suppress("DEPRECATION")
    fun endpoint(context: Context): Endpoint? {
        val pm = context.packageManager
        val component = ComponentName(PluginProtocol.IMAGE_PACKAGE, PluginProtocol.IMAGE_SERVICE)
        val service = try {
            pm.getServiceInfo(component, PackageManager.GET_META_DATA)
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }
        check(pm.checkSignatures(context.packageName, component.packageName) == PackageManager.SIGNATURE_MATCH) {
            "Image companion signing identity does not match this app"
        }
        check(service.exported && service.permission == PluginProtocol.BIND_PERMISSION)
        check(PluginProtocol.acceptsProtocol(service.metaData?.getInt(PluginProtocol.META_PROTOCOL) ?: 0)) {
            "Image companion protocol is incompatible"
        }
        val version = pm.getPackageInfo(component.packageName, 0).versionName.orEmpty()
        return Endpoint(component, service.applicationInfo.uid, version)
    }

    fun request(
        id: String,
        directory: File,
        model: File,
        prompt: String,
        negative: String,
        steps: Int,
        seed: Long,
        strength: Float,
        replies: android.os.Messenger
    ): Message {
        val message = Message.obtain(null, PluginProtocol.RUN)
        val descriptors = mutableListOf<ParcelFileDescriptor>()
        fun open(file: File, mode: Int): ParcelFileDescriptor =
            ParcelFileDescriptor.open(file, mode).also { descriptors.add(it) }
        try {
            val data = Bundle().apply {
                putInt("protocol", PluginProtocol.VERSION)
                putString("id", id)
                putString("extension", model.extension)
                putString("prompt", prompt)
                putString("negative", negative)
                putInt("steps", steps)
                putLong("seed", seed)
                putFloat("strength", strength)
                putParcelable("model", open(model, ParcelFileDescriptor.MODE_READ_ONLY))
                val input = File(directory, "input.png")
                if (input.isFile) putParcelable("input", open(input, ParcelFileDescriptor.MODE_READ_ONLY))
                putParcelable("output", open(File(directory, "output.png"), ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_WRITE_ONLY))
            }
            // Binder duplicates descriptors during send. The caller closes its copies after sending.
            message.data = data
            message.replyTo = replies
            return message
        } catch (failure: Exception) {
            descriptors.forEach { runCatching { it.close() } }
            throw failure
        }
    }
}
